#!/usr/bin/env bash
# Tests for scripts/bump-version.sh and scripts/github-release.sh in a throwaway git repository with a bare "origin".
# claude and gh are stubs (CLAUDE, GH); no network.
# Run: bash scripts/tests/version-release-scripts-test.sh [name-filter]
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REAL_REPO="$(cd "$HERE/../.." && pwd)"
T="$(mktemp -d)"
FILTER="${1:-}"
trap 'rm -rf "$T"' EXIT
pass=0; failn=0; cur=
fail() { echo "FAIL [$cur]: $*" >&2; : > "$T/failflag"; echo 1; }

cat > "$T/claude" <<'EOS'
#!/usr/bin/env bash
cat > "$STUB_DIR/claude-stdin"
echo "- Stub item (#1)"
EOS
chmod +x "$T/claude"
export STUB_DIR="$T"

# A fresh repository R at version 6.0.100-beta with a changelog, the metainfo file and a bare origin.
setup() {
    R="$T/repo"; rm -rf "$R" "$T/origin.git" "$T/claude-stdin"
    git init -q --bare "$T/origin.git"
    git init -q -b main "$R"
    mkdir -p "$R/scripts" "$R/fastlane/metadata/android/en-US/changelogs" "$R/desktopApp/packaging/linux"
    cp "$REAL_REPO/scripts/bump-version.sh" "$REAL_REPO/scripts/github-release.sh" "$REAL_REPO/scripts/lib-version.sh" "$R/scripts/"
    printf 'versionMajorMinor=6.0\nversionCode=100\nversionNameSuffix=-beta\n' > "$R/version.properties"
    printf -- '- Old item\n\nAndBible 6.0 public beta!\n\nFooter line\n' > "$R/fastlane/metadata/android/en-US/changelogs/100.txt"
    printf '<releases>\n  <release version="6.0.100" date="2026-01-01"/>\n</releases>\n' \
        > "$R/desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml"
    (cd "$R" && git add -A && git -c user.name=t -c user.email=t@t commit -qm "Increment version to 6.0.100-beta" \
        && git remote add origin "$T/origin.git" && git push -q -u origin main 2>/dev/null)
    commit_change "feature.txt" "Fixes #42 (a user-visible fix)"
}
commit_change() { (cd "$R" && echo "$RANDOM" >> "$1" && git add "$1" && git -c user.name=t -c user.email=t@t commit -qm "$2"); }
bump() { (cd "$R" && GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t \
    CLAUDE="${CLAUDE_STUB-$T/claude}" scripts/bump-version.sh "$@" < /dev/null); }
ghr() { (cd "$R" && GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t \
    GH="$T/no-gh" scripts/github-release.sh "$@"); }
CL() { echo "$R/fastlane/metadata/android/en-US/changelogs/$1.txt"; }

test_bump_increments_commits_and_does_not_tag() {
    setup; bump > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q '^versionCode=101$' "$R/version.properties" || return "$(fail "version: $(cat "$R/version.properties")")"
    grep -q '^versionNameSuffix=-beta$' "$R/version.properties" || return "$(fail "suffix lost")"
    grep -q 'release version="6.0.101" date="'"$(date +%F)"'"' "$R/desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml" \
        || return "$(fail "metainfo not updated")"
    [ "$(cd "$R" && git log -1 --format=%s)" = "Increment version to 6.0.101-beta" ] || return "$(fail "commit subject")"
    [ -z "$(cd "$R" && git status --porcelain)" ] || return "$(fail "tree not clean")"
    [ -z "$(cd "$R" && git tag)" ] || return "$(fail "tagged: $(cd "$R" && git tag)")"
    [ "$(cd "$R" && git rev-list --count origin/main..HEAD)" = 2 ] || return "$(fail "pushed or extra commits")"
}
test_bump_metainfo_release_type_follows_the_suffix() {
    local m="desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml"
    setup; bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    grep -q 'release version="6.0.101" date="[0-9-]*" type="development"' "$R/$m" || return "$(fail "beta cycle: $(cat "$R/$m")")"
    setup; set_suffix ""; bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    grep -q 'release version="6.0.101" date="[0-9-]*" type="stable"' "$R/$m" || return "$(fail "stable: $(cat "$R/$m")")"
    setup; (cd "$R" && sed -i 's|<release version="6.0.100" date="2026-01-01"/>|<release version="6.0.100" date="2026-01-01" type="stable" />|' "$m" && git -c user.name=t -c user.email=t@t commit -qam meta)
    bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    grep -c 'type=' "$R/$m" | grep -qx 1 || return "$(fail "type duplicated: $(cat "$R/$m")")"
    grep -q 'type="development"' "$R/$m" || return "$(fail "existing type not rewritten: $(cat "$R/$m")")"
}
test_bump_changelog_summary_above_footer_from_previous_bump() {
    setup; bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    [ "$(head -n 1 "$(CL 101)")" = "- Stub item (#1)" ] || return "$(fail "summary: $(cat "$(CL 101)")")"
    grep -q '^AndBible 6.0 public beta!$' "$(CL 101)" && grep -q '^Footer line$' "$(CL 101)" || return "$(fail "footer lost")"
    grep -q 'Old item' "$(CL 101)" && return "$(fail "previous summary carried over")"
    grep -q 'Fixes #42' "$T/claude-stdin" || return "$(fail "claude did not get the commit since the bump")"
    grep -q 'Increment version to 6.0.100' "$T/claude-stdin" && return "$(fail "range includes the previous bump commit")"
    return 0
}
test_bump_range_starts_at_previous_bump_not_root() {
    setup; bump > /dev/null 2>&1; commit_change other.txt "Fixes #43 (second)"
    bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    grep -q 'Fixes #43' "$T/claude-stdin" || return "$(fail "missing new commit")"
    grep -q 'Fixes #42' "$T/claude-stdin" && return "$(fail "range reaches before the previous bump")"
    return 0
}
test_bump_without_claude_copies_previous_changelog() {
    setup; CLAUDE_STUB="$T/none" bump > "$T/out" 2>&1 || return "$(fail "rc $?")"
    cmp -s "$(CL 100)" "$(CL 101)" || return "$(fail "not copied")"
}
test_bump_step() {
    setup; bump --step 10 > /dev/null 2>&1 || return "$(fail "rc $?")"
    grep -q '^versionCode=110$' "$R/version.properties" && [ -f "$(CL 110)" ] || return "$(fail "step not applied")"
}
test_bump_refuses_dirty_tree() {
    setup; echo x >> "$R/feature.txt"
    bump > "$T/out" 2>&1 && return "$(fail "accepted a dirty tree")"
    grep -q '^versionCode=100$' "$R/version.properties" || return "$(fail "changed version")"
}
test_bump_refuses_bad_step() {
    setup; bump --step 0 > /dev/null 2>&1 && return "$(fail "accepted step 0")"; return 0
}

# github-release: bump, then commits after the internal release.
# F-Droid's metadata (fdroiddata net.bible.android.activity.yml) reads the versionCode with
# `UpdateCheckData: version.properties|versionCode=(\d+)||^v([\d.]+)-fdroid$`. If the line changes shape, F-Droid
# skips new tags silently (#4325: 6.0 stalled on 5.1.1117 when versionCode left AndroidManifest.xml).
test_fdroid_update_check_reads_version_properties() {
    local real="$REAL_REPO/version.properties"
    [ "$(grep -cE '^versionCode=[0-9]+$' "$real")" = 1 ] || return "$(fail "real version.properties: no single versionCode=<digits> line")"
    [ "$(grep -oE 'versionCode=[0-9]+' "$real" | wc -l)" = 1 ] || return "$(fail "F-Droid's regex matches more than once")"
    setup; bump > /dev/null 2>&1 || return "$(fail "bump failed")"
    [ "$(grep -oE 'versionCode=[0-9]+' "$R/version.properties")" = "versionCode=101" ] \
        || return "$(fail "after bump: $(cat "$R/version.properties")")"
}
released_setup() {
    setup; bump > /dev/null 2>&1; commit_change fix.txt "Fix after bump"
    TESTED=$(cd "$R" && git rev-parse HEAD)
    commit_change later.txt "Untested later work"
}
test_ghr_tags_given_commit_and_pushes() {
    released_setup
    echo y | ghr --beta --commit "$TESTED" > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [ "$(cd "$R" && git rev-parse 'beta-101^{commit}')" = "$TESTED" ] || return "$(fail "tag not at the tested commit")"
    [ "$(git -C "$T/origin.git" rev-parse 'beta-101^{commit}' 2>/dev/null)" = "$TESTED" ] || return "$(fail "tag not pushed")"
    [ "$(git -C "$T/origin.git" rev-parse main)" = "$(cd "$R" && git rev-parse HEAD)" ] || return "$(fail "branch not pushed")"
    grep -q 'Stub item' "$T/out" || return "$(fail "changelog not shown")"
    grep -q '1 commit(s) ahead' "$T/out" || return "$(fail "no ahead note")"
}
test_ghr_default_commit_from_internal_tag() {
    released_setup; (cd "$R" && git tag internal-101 "$TESTED")
    echo y | ghr --beta > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [ "$(cd "$R" && git rev-parse 'beta-101^{commit}')" = "$TESTED" ] || return "$(fail "tag not at internal-101")"
}
test_ghr_without_commit_or_internal_tag_refuses() {
    released_setup
    echo y | ghr --beta > "$T/out" 2>&1 && return "$(fail "tagged without a commit")"
    grep -q 'COMMIT=' "$T/out" || return "$(fail "no hint: $(cat "$T/out")")"
}
test_ghr_reads_version_at_commit_not_worktree() {
    released_setup
    (cd "$R" && sed -i 's/^versionCode=.*/versionCode=200/' version.properties && git -c user.name=t -c user.email=t@t commit -qam "later bump")
    echo y | ghr --beta --commit "$TESTED" > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    (cd "$R" && git rev-parse -q --verify beta-101 >/dev/null) || return "$(fail "wrong tag: $(cd "$R" && git tag)")"
}
test_ghr_refuses_non_ancestor() {
    released_setup
    (cd "$R" && git checkout -q -b side HEAD~2 && echo s > s.txt && git add s.txt && git -c user.name=t -c user.email=t@t commit -qm side)
    SIDE=$(cd "$R" && git rev-parse HEAD); (cd "$R" && git checkout -q main)
    echo y | ghr --beta --commit "$SIDE" > "$T/out" 2>&1 && return "$(fail "tagged a non-ancestor")"
    grep -q 'not an ancestor' "$T/out" || return "$(fail "$(cat "$T/out")")"
}
test_ghr_suffix_rules() {
    released_setup
    echo y | ghr --commit "$TESTED" > "$T/out" 2>&1 && return "$(fail "production with -beta suffix")"
    grep -q 'empty versionNameSuffix' "$T/out" || return "$(fail "$(cat "$T/out")")"
    echo y | ghr --test --commit "$TESTED" > "$T/out" 2>&1 || return "$(fail "test build refused: $(cat "$T/out")")"
    (cd "$R" && git rev-parse -q --verify test-101 >/dev/null) || return "$(fail "no test tag")"
    grep -q 'Test release 6.0.101-test' <(cd "$R" && git tag -n1 test-101) || return "$(fail "test tag message")"
}
test_ghr_refuses_existing_tag_on_remote() {
    released_setup
    (cd "$R" && git tag beta-101 HEAD~2 && git push -q origin beta-101 2>/dev/null && git tag -d beta-101 >/dev/null)
    echo y | ghr --beta --commit "$TESTED" > "$T/out" 2>&1 && return "$(fail "re-tagged")"
    grep -q 'already exists on origin' "$T/out" || return "$(fail "$(cat "$T/out")")"
}
test_ghr_answer_no_tags_nothing() {
    released_setup
    echo n | ghr --beta --commit "$TESTED" > "$T/out" 2>&1 && return "$(fail "rc 0 on no")"
    [ -z "$(cd "$R" && git tag)" ] || return "$(fail "tagged")"
}
test_ghr_dry_run_tags_nothing() {
    released_setup
    ghr --beta --commit "$TESTED" --dry-run < /dev/null > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [ -z "$(cd "$R" && git tag)" ] || return "$(fail "tagged")"
    grep -q 'dry-run' "$T/out" || return "$(fail "no plan")"
}
test_ghr_missing_changelog_refuses() {
    released_setup
    (cd "$R" && git rm -q fastlane/metadata/android/en-US/changelogs/101.txt && git -c user.name=t -c user.email=t@t commit -qm rm)
    NOCL=$(cd "$R" && git rev-parse HEAD)
    echo y | ghr --beta --commit "$NOCL" > "$T/out" 2>&1 && return "$(fail "accepted")"
    grep -q 'no changelog' "$T/out" || return "$(fail "$(cat "$T/out")")"
}
test_make_targets_map_to_scripts() {
    local out
    out=$(make -n -C "$REAL_REPO" github-release-beta COMMIT=abc DRY_RUN=1 2>&1)
    [[ "$out" == *"scripts/github-release.sh --beta --commit abc --dry-run"* ]] || return "$(fail "beta: $out")"
    out=$(make -n -C "$REAL_REPO" github-release-test 2>&1)
    [[ "$out" == *"scripts/github-release.sh --test"* ]] || return "$(fail "test: $out")"
    out=$(make -n -C "$REAL_REPO" github-release 2>&1)
    [[ "$out" == *"scripts/github-release.sh"* && "$out" != *"--beta"* && "$out" != *"--test"* ]] || return "$(fail "prod: $out")"
    out=$(make -n -C "$REAL_REPO" bump-version STEP=5 2>&1)
    [[ "$out" == *"scripts/bump-version.sh --step 5"* && "$out" != *"--suffix"* ]] || return "$(fail "bump: $out")"
    out=$(make -n -C "$REAL_REPO" bump-version SUFFIX= 2>&1)
    [[ "$out" == *'--suffix ""'* ]] || return "$(fail "bump empty suffix: $out")"
    out=$(make -n -C "$REAL_REPO" bump-version SUFFIX=-beta 2>&1)
    [[ "$out" == *'--suffix "-beta"'* ]] || return "$(fail "bump beta suffix: $out")"
}

# Stable-cycle suffix rules.
set_suffix() { (cd "$R" && sed -i "s/^versionNameSuffix=.*/versionNameSuffix=$1/" version.properties && git -c user.name=t -c user.email=t@t commit -qam "suffix '$1'"); }
test_bump_suffix_empty() {
    setup; bump --suffix "" > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q '^versionNameSuffix=$' "$R/version.properties" || return "$(fail "suffix: $(cat "$R/version.properties")")"
    [ "$(cd "$R" && git log -1 --format=%s)" = "Increment version to 6.0.101" ] || return "$(fail "subject: $(cd "$R" && git log -1 --format=%s)")"
}
test_bump_suffix_keep() {
    setup; bump > /dev/null 2>&1 || return "$(fail "rc $?")"
    grep -q '^versionNameSuffix=-beta$' "$R/version.properties" || return "$(fail "suffix changed")"
}
test_bump_suffix_set_beta() {
    setup; set_suffix ""; bump --suffix -beta > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q '^versionNameSuffix=-beta$' "$R/version.properties" || return "$(fail "suffix: $(cat "$R/version.properties")")"
    [ "$(cd "$R" && git log -1 --format=%s)" = "Increment version to 6.0.101-beta" ] || return "$(fail "subject")"
}
test_bump_suffix_needs_value() {
    setup; bump --suffix > /dev/null 2>&1 && return "$(fail "accepted --suffix without value")"; return 0
}
test_beta_release_empty_suffix() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    echo y | ghr --beta --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [ "$(git -C "$T/origin.git" rev-parse 'beta-101^{commit}' 2>/dev/null)" = "$SHA" ] || return "$(fail "beta tag not pushed")"
    grep -q 'GitHub beta release 6.0.101$' <(sed 's/\x1b\[[0-9;]*m//g' "$T/out") || return "$(fail "release name: $(cat "$T/out")")"
}
test_beta_refuses_other_suffix() {
    setup; set_suffix "-rc"; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    echo y | ghr --beta --commit "$SHA" > "$T/out" 2>&1 && return "$(fail "accepted -rc")"; return 0
}
test_production_after_beta_same_commit() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    echo y | ghr --beta --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "beta rc $? $(cat "$T/out")")"
    echo y | ghr --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "prod rc $? $(cat "$T/out")")"
    [ "$(git -C "$T/origin.git" rev-parse 'production-101^{commit}' 2>/dev/null)" = "$SHA" ] || return "$(fail "production tag")"
    [ "$(git -C "$T/origin.git" rev-parse 'v6.0.101-fdroid^{commit}' 2>/dev/null)" = "$SHA" ] || return "$(fail "fdroid tag: $(cat "$T/out")")"
    [ "$(cd "$R" && git cat-file -t v6.0.101-fdroid)" = tag ] || return "$(fail "fdroid tag not annotated")"
}
test_production_skips_existing_fdroid_tag() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    (cd "$R" && git tag -a v6.0.101-fdroid -m old "$SHA" && git push -q origin v6.0.101-fdroid 2>/dev/null)
    echo y | ghr --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q 'fdroid.*already exists' "$T/out" || return "$(fail "no note: $(cat "$T/out")")"
    git -C "$T/origin.git" rev-parse -q --verify production-101 > /dev/null || return "$(fail "no production tag")"
}
test_beta_does_not_push_fdroid_tag() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    echo y | ghr --beta --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "beta rc $? $(cat "$T/out")")"
    git -C "$T/origin.git" rev-parse -q --verify beta-101 > /dev/null || return "$(fail "beta tag missing on origin")"
    [ -z "$(git -C "$T/origin.git" tag -l '*fdroid*')" ] || return "$(fail "fdroid tag on beta")"
}
test_bump_suffix_validation() {
    local bad
    for bad in "beta" "-be ta" "-a/b" "-a&b" "-a|b" "-"; do
        setup; bump --suffix "$bad" > "$T/out" 2>&1 && return "$(fail "accepted '$bad'")"
        grep -q '^versionNameSuffix=-beta$' "$R/version.properties" || return "$(fail "file changed for '$bad'")"
    done
    setup; bump --suffix -rc.1 > /dev/null 2>&1 || return "$(fail "refused -rc.1")"
    grep -q '^versionNameSuffix=-rc.1$' "$R/version.properties" || return "$(fail "-rc.1 not written")"
}
test_make_ignores_environment_suffix() {
    local out
    out=$(SUFFIX=-evil make -n -C "$REAL_REPO" bump-version 2>&1)
    [[ "$out" != *"--suffix"* ]] || return "$(fail "env SUFFIX used: $out")"
    out=$(SUFFIX=-evil make -n -C "$REAL_REPO" bump-version SUFFIX=-beta 2>&1)
    [[ "$out" == *'--suffix "-beta"'* ]] || return "$(fail "command line SUFFIX ignored: $out")"
}
test_production_fdroid_push_failure_is_not_fatal() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    printf '#!/bin/sh\nwhile read o n r; do case "$r" in refs/tags/v*-fdroid) echo "no fdroid" >&2; exit 1;; esac; done\n' > "$T/origin.git/hooks/pre-receive"
    chmod +x "$T/origin.git/hooks/pre-receive"
    echo y | ghr --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "release aborted rc $? $(cat "$T/out")")"
    grep -q 'git push origin v6.0.101-fdroid' "$T/out" || return "$(fail "no hand-push hint: $(cat "$T/out")")"
    grep -q 'make fdroid-release' "$T/out" && return "$(fail "make fdroid-release is no re-push: it tags HEAD and fails on the existing tag")"
    grep -q 'GitHub release 6.0.101 (production-101) started' "$T/out" || return "$(fail "did not finish")"
}
test_production_fdroid_tag_creation_failure_is_not_fatal() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    mkdir -p "$T/shim"; local realgit; realgit=$(command -v git)
    printf '#!/bin/sh\ncase "$*" in *"tag -a v"*-fdroid*) echo "fatal: cannot tag" >&2; exit 1;; esac\nexec %s "$@"\n' "$realgit" > "$T/shim/git"
    chmod +x "$T/shim/git"
    echo y | PATH="$T/shim:$PATH" ghr --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "release aborted by the F-Droid tag: rc $? $(cat "$T/out")")"
    grep -q 'git tag -a v6.0.101-fdroid' "$T/out" || return "$(fail "no hand-tag hint: $(cat "$T/out")")"
    grep -q 'GitHub release 6.0.101 (production-101) started' "$T/out" || return "$(fail "did not finish")"
}
test_production_existing_fdroid_tag_hint_is_not_make() {
    setup; set_suffix ""; bump > /dev/null 2>&1; SHA=$(cd "$R" && git rev-parse HEAD)
    (cd "$R" && git tag -a v6.0.101-fdroid -m old "$SHA" && git push -q origin v6.0.101-fdroid 2>/dev/null)
    echo y | ghr --commit "$SHA" > "$T/out" 2>&1 || return "$(fail "rc $?")"
    grep -q 'make fdroid-release' "$T/out" && return "$(fail "wrong re-tag hint: $(cat "$T/out")")"
    true
}
test_store_line_already_published_by_beta() {
    grep -q 'Store: production version already public (published by' "$REAL_REPO/scripts/github-release.sh" || return "$(fail "Store line missing")"
}

# report_flathub_result run with a stub gh: $1 = job state ("completed success"), $2 = the JSON `gh pr list --json` would
# return; the stub runs the caller's --jq filter over it with the real jq, as gh does (an empty list is `[]`).
flathub_report() {
    cat > "$T/gh-flathub" <<EOS
#!/usr/bin/env bash
case "\$1" in
    api) case "\$*" in *"/logs"*) printf '%s\\n' "\${FH_JOB_LOG:-}" ;; *"/jobs"*"| .id"*) echo 99 ;; *"/jobs"*) echo "$1" ;; *) echo 4242 ;; esac ;;
    pr) while [ \$# -gt 0 ]; do [ "\$1" = --jq ] && { echo '$2' | jq -r "\$2"; break; }; shift; done ;;
esac
EOS
    chmod +x "$T/gh-flathub"
    ( eval "$(sed -n '/^report_flathub_result() (/,/^)$/p' "$REAL_REPO/scripts/github-release.sh")"
      gh() { "$T/gh-flathub" "$@"; }
      report_flathub_result "$3" abc 2026-01-01T00:00:00Z 5 1 )
}
test_flathub_line_prints_pr_and_channel() {
    flathub_report "completed success" '[{"url":"https://github.com/flathub/org.andbible.AndBible/pull/7","state":"OPEN","autoMergeRequest":{"mergeMethod":"SQUASH"}}]' production-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] || return "$(fail "rc $rc")"
    grep -qx 'Flathub: https://github.com/flathub/org.andbible.AndBible/pull/7 (stable)' "$T/out" || return "$(fail "line: $(cat "$T/out")")"
    grep -q 'auto-merge is not enabled' "$T/out" && return "$(fail "merge hint with auto-merge on")"
    flathub_report "completed success" '[{"url":"https://x/pull/8","state":"OPEN","autoMergeRequest":null}]' beta-101 > "$T/out" 2>&1
    grep -qx 'Flathub: https://x/pull/8 (beta)' "$T/out" && grep -q 'merge the pull request by hand' "$T/out" || return "$(fail "beta/manual: $(cat "$T/out")")"
}
test_flathub_job_failure_is_a_warning_with_rc_0() {
    flathub_report "completed failure" '[]' production-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] || return "$(fail "rc $rc")"
    grep -q "WARNING: Flathub: the flathub-update job ended 'failure'" "$T/out" || return "$(fail "no warning: $(cat "$T/out")")"
    # An empty pull request list is `[]`: the warning branch must be reachable (no "null null false" line).
    flathub_report "completed success" '[]' production-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && grep -q 'no pull request update-production-101' "$T/out" || return "$(fail "missing PR: $(cat "$T/out")")"
    grep -q '^Flathub: ' "$T/out" && return "$(fail "printed a Flathub line for no PR: $(cat "$T/out")")"
    flathub_report "completed success" '[]' test-5 > "$T/out" 2>&1
    [ ! -s "$T/out" ] || return "$(fail "test tag printed: $(cat "$T/out")")"
}

test_flathub_no_change_is_not_a_missing_pr_warning() {
    FH_JOB_LOG="2026-12-05 The Flathub repository is already up to date for production-101; nothing to do." \
        flathub_report "completed success" '[]' production-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && grep -qx 'Flathub: no change (stable): the Flathub repository is already up to date' "$T/out" || return "$(fail "no change: $(cat "$T/out")")"
    grep -q 'WARNING' "$T/out" && return "$(fail "warned on no change: $(cat "$T/out")")"
    return 0
}
test_flathub_approval_skipped_job_is_not_approved() {
    FH_RUN_STATUS=completed flathub_approve "completed skipped" "77 true" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 1 ] || return "$(fail "rc $rc: $(cat "$T/out")")"
    grep -q 'Flathub deployment approved' "$T/out" && return "$(fail "claimed approval: $(cat "$T/out")")"
    grep -q 'ended without a flathub-update approval' "$T/out" || return "$(fail "no message: $(cat "$T/out")")"
    flathub_approve "completed success" "77 true" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && grep -q 'Flathub deployment approved' "$T/out" || return "$(fail "success case: rc $rc $(cat "$T/out")")"
}

# approve_flathub_deployment with a stub gh. $1 = job states returned by successive polls (newline separated, the last
# one repeats), $2 = pending_deployments line. POSTs are logged to $T/fh-posts.
flathub_approve() {
    printf '%b\n' "$1" > "$T/fh-states"; : > "$T/fh-posts"
    cat > "$T/gh-fh" <<EOS
#!/usr/bin/env bash
case "\$*" in
    *"--method POST"*) echo "\$*" >> "$T/fh-posts" ;;
    *"/pending_deployments"*) echo "$2" ;;
    *"/jobs"*) n=\$(wc -l < "$T/fh-states"); line=\$(head -n 1 "$T/fh-states"); [ "\$n" -gt 1 ] && sed -i 1d "$T/fh-states"; echo "\$line" ;;
    *"/actions/runs/4242"*) echo "\${FH_RUN_STATUS:-in_progress}" ;;
    *) echo 4242 ;;
esac
EOS
    chmod +x "$T/gh-fh"
    ( eval "$(sed -n '/^approve_flathub_deployment() (/,/^)$/p' "$REAL_REPO/scripts/github-release.sh")"
      gh() { "$T/gh-fh" "$@"; }
      approve_flathub_deployment "${3:-production-101}" abc 2026-01-01T00:00:00Z 5 1 )
}
test_flathub_approval_after_the_job_starts_waiting() {
    # The job asks for approval only after flatpak: not waiting yet, then waiting, then running.
    flathub_approve "\nwaiting null\nwaiting null\nin_progress null" "77 true" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] || return "$(fail "rc $rc: $(cat "$T/out")")"
    [ "$(grep -c 'environment_ids\[\]=77' "$T/fh-posts")" -ge 1 ] || return "$(fail "no approval POST: $(cat "$T/fh-posts") out: $(cat "$T/out")")"
    grep -q 'state=approved' "$T/fh-posts" || return "$(fail "not approved: $(cat "$T/fh-posts")")"
    grep -q 'Flathub deployment approved' "$T/out" || return "$(fail "no line: $(cat "$T/out")")"
}
test_flathub_approval_not_needed_and_other_tags() {
    flathub_approve "in_progress null" "77 true" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && [ ! -s "$T/fh-posts" ] || return "$(fail "posted for a running job: $(cat "$T/fh-posts")")"
    flathub_approve "waiting null" "77 true" test-5 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && [ ! -s "$T/fh-posts" ] && [ ! -s "$T/out" ] || return "$(fail "test tag acted")"
}
test_flathub_approval_warns_when_run_ends_or_user_cannot_approve() {
    FH_RUN_STATUS=completed flathub_approve "" "77 true" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 1 ] && grep -q 'ended without a flathub-update approval' "$T/out" || return "$(fail "run ended: rc $rc $(cat "$T/out")")"
    flathub_approve "waiting null" "77 false" > "$T/out" 2>&1; rc=$?
    [ $rc -eq 1 ] && [ ! -s "$T/fh-posts" ] && grep -q 'cannot give' "$T/out" && grep -q 'not approved within' "$T/out" || return "$(fail "cannot approve: rc $rc $(cat "$T/out")")"
}
test_flathub_waiter_is_started_for_release_tags_only() {
    grep -q 'approve_flathub_deployment "\$TAG_NAME"' "$REAL_REPO/scripts/github-release.sh" || return "$(fail "waiter not started")"
    sed -n '/^FLATHUB_WAITER_PID=""/,/^fi$/p;/FLATHUB_WAITER_PID=\$!/p' "$REAL_REPO/scripts/github-release.sh" | grep -q 'true:beta-\*|true:production-\*' || return "$(fail "tag filter")"
}
test_flathub_parked_unless_variable_true() {
    local f="$REAL_REPO/scripts/github-release.sh"
    grep -q 'variable get FLATHUB_ENABLED' "$f" || return "$(fail "variable not read")"
    grep -q 'case "\$FLATHUB_ON:\$TAG_NAME" in' "$f" || return "$(fail "waiter not gated")"
    grep -qx '        echo "Flathub: disabled (FLATHUB_ENABLED not true)"' "$f" || return "$(fail "no disabled line")"
}

# report_snap_result with a stub gh: $1 = job state, $2 = the job log text, $3 = tag.
snap_report() {
    cat > "$T/gh-snap" <<EOS
#!/usr/bin/env bash
case "\$*" in
    *"/logs"*) printf '%s\\n' "$2" ;;
    *"| .id"*) echo 99 ;;
    *"/jobs"*) echo "$1" ;;
    *) echo 4242 ;;
esac
EOS
    chmod +x "$T/gh-snap"
    ( eval "$(sed -n '/^report_snap_result() (/,/^)$/p' "$REAL_REPO/scripts/github-release.sh")"
      gh() { "$T/gh-snap" "$@"; }
      report_snap_result "$3" abc 2026-01-01T00:00:00Z 5 1 )
}
test_snap_line_prints_channel_and_revision() {
    snap_report "completed success" "x
Snap published: beta revision 12 (version 6.0)" beta-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && grep -qx 'Snap: beta revision 12' "$T/out" || return "$(fail "line: rc $rc $(cat "$T/out")")"
}
test_snap_failure_is_a_warning_with_rc_0() {
    snap_report "completed failure" "" production-101 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && grep -q "WARNING: Snap: the snap-publish job ended 'failure'" "$T/out" || return "$(fail "no warning: $(cat "$T/out")")"
    snap_report "completed success" "" test-5 > "$T/out" 2>&1; rc=$?
    [ $rc -eq 0 ] && [ ! -s "$T/out" ] || return "$(fail "test tag acted: $(cat "$T/out")")"
}
test_snap_approval_reuses_the_waiter_with_its_job_name() {
    flathub_approve "\nwaiting null\nin_progress null" "77 true" > /dev/null 2>&1
    ( eval "$(sed -n '/^approve_flathub_deployment() (/,/^)$/p' "$REAL_REPO/scripts/github-release.sh")"
      gh() { "$T/gh-fh" "$@"; }
      approve_flathub_deployment production-101 abc 2026-01-01T00:00:00Z 5 1 snap-publish Snap ) > "$T/out" 2>&1
    grep -q 'Snap deployment approved (snap-publish:' "$T/out" || return "$(fail "label: $(cat "$T/out")")"
}
test_snap_parked_unless_variable_true() {
    local f="$REAL_REPO/scripts/github-release.sh"
    grep -q 'variable get SNAP_ENABLED' "$f" || return "$(fail "variable not read")"
    grep -q 'case "\$SNAP_ON:\$TAG_NAME" in' "$f" || return "$(fail "waiter not gated")"
    grep -qx '        echo "Snap: disabled (SNAP_ENABLED not true)"' "$f" || return "$(fail "no disabled line")"
}

# Stub only GitHub; apply the script's actual jq filters to release and workflow responses.
flatpak_stub() {
    : > "$T/flatpak-calls"
    : > "$T/flatpak-sleeps"
    cat > "$T/gh-flatpak" <<'EOS'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$*" >> "$STUB_DIR/flatpak-calls"
case "$*" in
    'variable list --json name,value --jq '*)
        flag="${FLATPAK_FLAG-unset}"
        [[ "$*" != *APT_REPO_ENABLED* ]] || flag="${APT_FLAG-unset}"
        case "$flag" in
            unreadable) printf 'failed to list variables: dial tcp: i/o timeout\n' >&2; exit 1 ;;
            timed-out) exit 124 ;;
        esac
        # As on GitHub: an unset variable is absent from the list, and the list always holds the other ones.
        jq -n --arg flatpak "${FLATPAK_FLAG-unset}" --arg apt "${APT_FLAG-unset}" '[
            {name: "OTHER_SWITCH", value: "true"},
            {name: "FLATPAK_REPO_ENABLED", value: $flatpak}, {name: "APT_REPO_ENABLED", value: $apt}
        ] | map(select(.value != "unset"))' | jq -r "${@: -1}" ;;
    'variable get FLATHUB_ENABLED') printf '%s\n' "${FLATHUB_FLAG-}" ;;
    'workflow run publish.yml -R AndBible/deb -f tag=production-101')
        printf '%s\n' "${APT_DISPATCH_URL:-https://github.com/AndBible/deb/actions/runs/77}" ;;
    'workflow run publish.yml -R AndBible/flatpak -f tag=production-101')
        [[ -z "${DISPATCH_URL:-}" ]] || printf '%s\n' "$DISPATCH_URL"
        exit "${DISPATCH_RC:-0}" ;;
    'api --method GET repos/{owner}/{repo}/releases/tags/production-101 --jq '*)
        if [[ -n "${RELEASE_DELAY:-}" ]]; then
            exec perl -e '$SIG{ALRM} = "IGNORE"; sleep shift; print "true\n"; open my $log, ">>", shift or die $!; print {$log} "release API finished late\n"' \
                "$RELEASE_DELAY" "$STUB_DIR/flatpak-calls"
        fi
        [[ "${RELEASE_ERROR:-0}" == 0 ]] || { printf "gh: server error (HTTP 500)\n" >&2; exit 1; }
        n=$(grep -cF 'repos/{owner}/{repo}/releases/tags/production-101' "$STUB_DIR/flatpak-calls")
        name=andbible-desktop-production-101-linux-x64.tar.gz
        draft=false prerelease=false state=uploaded
        if (( n < ${READY_ON:-1} )); then
            case "${WAIT_FOR:-missing}" in
                draft) draft=true ;;
                prerelease) prerelease=true ;;
                uploading) state=new ;;
                not-found) printf 'gh: Not Found (HTTP 404)\n' >&2; exit 1 ;;
                missing) name=andbible-desktop-production-100-linux-x64.tar.gz ;;
            esac
        fi
        printf '{"tag_name":"production-101","draft":%s,"prerelease":%s,"assets":[{"name":"%s","state":"%s"},{"name":"%s","state":"uploaded"}]}\n' \
            "$draft" "$prerelease" "$name" "$state" "${DEB_NAME:-andbible-desktop-production-101-amd64.deb}" | jq -r "${@: -1}" ;;
    'api --method GET repos/AndBible/flatpak/actions/workflows/publish.yml/runs?'*)
        if ! grep -q '^workflow run ' "$STUB_DIR/flatpak-calls"; then
            if [[ "${LOOKUP_BEFORE_RC:-0}" != 0 ]]; then exit "$LOOKUP_BEFORE_RC"; fi
            baseline='{"workflow_runs":[]}'
            printf '%s\n' "${LOOKUP_BEFORE_JSON:-$baseline}" | jq -r "${@: -1}"
            exit
        fi
        printf 'post-dispatch run lookup\n' >> "$STUB_DIR/flatpak-calls"
        n=$(grep -cFx 'post-dispatch run lookup' "$STUB_DIR/flatpak-calls")
        if [[ "$n" == 1 && -n "${LOOKUP_FIRST_JSON:-}" ]]; then printf '%s\n' "$LOOKUP_FIRST_JSON" | jq -r "${@: -1}"; exit; fi
        if [[ -n "${LOOKUP_JSON:-}" ]]; then printf '%s\n' "$LOOKUP_JSON" | jq -r "${@: -1}"; exit; fi
        if [[ "${LOOKUP_RC:-0}" != 0 ]]; then exit "$LOOKUP_RC"; fi
        jq -r "${@: -1}" <<'JSON'
{"workflow_runs":[
  {"display_title":"Publish production-101","created_at":"2026-01-01T00:00:00Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/10"},
  {"display_title":"Publish production-101","created_at":"2026-01-02T00:00:01Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/11"},
  {"display_title":"Publish production-102","created_at":"2026-01-02T00:00:02Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/12"}
]}
JSON
        ;;
    *'/actions/workflows/'*'/runs?branch='*) echo 4242 ;;
    *'/actions/runs/4242 --jq '*) echo 'completed success' ;;
    *'/actions/runs/4242/jobs'*'windows-sign'*) printf '%s\n' "${SIGNING_STATE:-completed success}" ;;
    *'/actions/runs/4242/jobs'*'windows-store'*) echo 'completed success' ;;
    *'/actions/runs/4242/jobs'*'flathub-update'*) echo 'completed skipped' ;;
    *'/actions/runs/4242/jobs'*'"build"'*) echo 'completed success' ;;
    *) exit 1 ;;
esac
EOS
    chmod +x "$T/gh-flatpak"
}

# package_publish <publish_package_repository arguments>: run the script's helper alone, with a fake clock.
package_publish() (
    flatpak_stub
    eval "$(sed -n -e '/^bounded_gh() (/,/^)$/p' -e '/^publish_package_repository() (/,/^)$/p' "$REAL_REPO/scripts/github-release.sh")"
    declare -F publish_package_repository >/dev/null || { printf 'Missing package publish helper\n' >&2; return 1; }
    set -e
    export GH="$T/gh-flatpak"
    date() { printf '2026-01-02T00:00:00Z\n'; }
    unset SECONDS; SECONDS=0
    sleep() {
        printf '%s\n' "$1" >> "$STUB_DIR/flatpak-sleeps"
        SECONDS=$((SECONDS + $1))
    }
    publish_package_repository "$@"
)
flatpak_publish() {
    local tag="$1"; shift
    package_publish Flatpak AndBible/flatpak "andbible-desktop-$tag-linux-x64.tar.gz" 'Linux tarball' "$tag" "$@"
}
apt_publish() {
    local tag="$1"; shift
    package_publish Apt AndBible/deb "andbible-desktop-$tag-amd64.deb" 'Debian package' "$tag" "$@"
}

flatpak_release() (
    setup; set_suffix ""; bump > /dev/null 2>&1 || return 1
    flatpak_stub
    date() { printf '2026-01-02T00:00:00Z\n'; }
    sleep() {
        printf 'sleep %s\n' "$1" >> "$STUB_DIR/flatpak-calls"
        if [[ "${TERMINATE_FLATPAK_WAIT:-false}" == true ]]; then kill -TERM "$BASHPID"; fi
        [[ "${ALLOW_FLATPAK_SLEEP:-false}" == true ]]
    }
    export -f date sleep
    cd "$R" && GIT_AUTHOR_NAME=t GIT_AUTHOR_EMAIL=t@t GIT_COMMITTER_NAME=t GIT_COMMITTER_EMAIL=t@t \
        GH="$T/gh-flatpak" scripts/github-release.sh --commit HEAD "$@" <<< y
)

test_flatpak_starts_the_publish_and_prints_the_run() {
    flatpak_publish production-101 0 1 > "$T/out" 2>&1
    [ $? -eq 0 ] || return "$(fail "publish failed: $(cat "$T/out")")"
    grep -Fxq 'workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/flatpak-calls" || return "$(fail 'no dispatch')"
    grep -Fxq 'Flatpak: started; possible run: https://github.com/AndBible/flatpak/actions/runs/11' "$T/out" || return "$(fail "wrong run: $(cat "$T/out")")"
}

test_flatpak_receipt_is_preferred() {
    DISPATCH_URL=https://github.com/AndBible/flatpak/actions/runs/99 flatpak_publish production-101 0 1 > "$T/out" 2>&1
    grep -Fxq 'Flatpak: https://github.com/AndBible/flatpak/actions/runs/99' "$T/out" || return "$(fail 'receipt ignored')"
}

test_flatpak_fallback_allows_up_to_five_minutes_of_clock_skew() {
    LOOKUP_JSON='{"workflow_runs":[
      {"display_title":"Publish production-101","created_at":"2026-01-01T23:55:00Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/10"},
      {"display_title":"Publish production-101","created_at":"2026-01-01T23:54:59Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/11"}
    ]}' flatpak_publish production-101 0 30 > "$T/out" 2>&1
    grep -Fxq 'Flatpak: started; possible run: https://github.com/AndBible/flatpak/actions/runs/10' "$T/out" || return "$(fail 'wrong run at the clock-skew boundary')"
}

test_flatpak_multiple_matches_are_ambiguous() {
    LOOKUP_JSON='{"workflow_runs":[{"display_title":"Publish production-101","created_at":"2026-01-01T23:56:00Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/10"},{"display_title":"Publish production-101","created_at":"2026-01-02T00:00:02Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/11"}]}' flatpak_publish production-101 0 30 > "$T/out" 2>&1
    grep -Fxq 'Flatpak: started; see https://github.com/AndBible/flatpak/actions' "$T/out" || return "$(fail 'multiple runs accepted')"
}

test_flatpak_fallback_ignores_runs_already_visible_before_dispatch() {
    local previous='{"display_title":"Publish production-101","created_at":"2026-01-01T23:59:00Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/10"}'
    local new='{"display_title":"Publish production-101","created_at":"2026-01-01T23:59:01Z","html_url":"https://github.com/AndBible/flatpak/actions/runs/11"}'
    LOOKUP_BEFORE_JSON="{\"workflow_runs\":[$previous]}" LOOKUP_FIRST_JSON="{\"workflow_runs\":[$previous]}" \
        LOOKUP_JSON="{\"workflow_runs\":[$previous,$new]}" flatpak_publish production-101 0 30 > "$T/out" 2>&1
    grep -Fxq 'Flatpak: started; possible run: https://github.com/AndBible/flatpak/actions/runs/11' "$T/out" || return "$(fail 'did not wait for the new run instead of reporting the old one')"
}

test_flatpak_fallback_does_not_guess_when_the_pre_dispatch_lookup_fails() {
    LOOKUP_BEFORE_RC=1 flatpak_publish production-101 0 30 > "$T/out" 2>&1
    [[ $(grep -c '^workflow run ' "$T/flatpak-calls") == 1 ]] || return "$(fail 'expected dispatch even with an unreadable baseline')"
    grep -Fxq 'Flatpak: started; see https://github.com/AndBible/flatpak/actions' "$T/out" || return "$(fail 'reported an unverified run URL')"
}

test_flatpak_rejects_foreign_receipt() {
    DISPATCH_URL=https://github.com/other/flatpak/actions/runs/99 LOOKUP_RC=1 flatpak_publish production-101 0 30 > "$T/out" 2>&1
    grep -Fxq 'Flatpak: started; see https://github.com/AndBible/flatpak/actions' "$T/out" || return "$(fail 'foreign receipt accepted')"
}

test_flatpak_release_timeout_does_not_dispatch() {
    RELEASE_DELAY=3 flatpak_publish production-101 1 1 > "$T/out" 2>&1
    [ $? -eq 0 ] || return "$(fail "nonzero exit: $(cat "$T/out")")"
    if grep -Eq '^workflow run |^release API finished late' "$T/flatpak-calls"; then return "$(fail 'release API was not stopped at the deadline')"; fi
    grep -q '^WARNING: Flatpak:' "$T/out" || return "$(fail 'missing timeout warning')"
}

test_flatpak_tarball_polling_stops_at_its_deadline() {
    READY_ON=3 flatpak_publish production-101 5 3 > "$T/out" 2>&1 || return "$(fail 'publish failed')"
    [[ $(< "$T/flatpak-sleeps") == $'3\n2' ]] || return "$(fail 'expected a 3s sleep and a final 2s sleep to the deadline')"
    [[ $(grep -cF '/releases/tags/production-101' "$T/flatpak-calls") == 2 ]] || return "$(fail 'expected only two release checks before the deadline')"
    if grep -q '^workflow run ' "$T/flatpak-calls"; then return "$(fail 'dispatched after the tarball deadline')"; fi
}

test_flatpak_release_error_is_not_missing_asset() {
    RELEASE_ERROR=1 flatpak_publish production-101 0 1 > "$T/out" 2>&1
    grep -qi 'could not.*check\|could not.*read' "$T/out" || return "$(fail 'release read error reported as missing asset')"
}

test_flatpak_waits_for_the_tarball() {
    READY_ON=3 flatpak_publish production-101 5 1 > "$T/out" 2>&1
    [ $? -eq 0 ] || return "$(fail "publish failed: $(cat "$T/out")")"
    [[ $(grep -E '/releases/tags/|^workflow run ' "$T/flatpak-calls" | grep -n '^workflow run ' | cut -d: -f1) == 4 ]] || return "$(fail 'expected exactly one dispatch after the third poll')"
}

test_flatpak_waits_for_publication() {
    local state
    for state in draft not-found prerelease uploading; do
        READY_ON=2 WAIT_FOR="$state" flatpak_publish production-101 5 1 > "$T/out" 2>&1
        [ $? -eq 0 ] || return "$(fail "publish failed for $state: $(cat "$T/out")")"
        [[ $(grep -E '/releases/tags/|^workflow run ' "$T/flatpak-calls" | grep -n '^workflow run ' | cut -d: -f1) == 3 ]] || return "$(fail "did not wait for $state release")"
    done
}

test_flatpak_missing_tarball_is_a_warning_with_rc_0() {
    READY_ON=2 flatpak_publish production-101 0 1 > "$T/out" 2> "$T/err"
    [ $? -eq 0 ] || return "$(fail "nonzero exit: $(cat "$T/err")")"
    [[ $(wc -l < "$T/flatpak-calls") == 1 && ! -s "$T/out" ]] || return "$(fail 'timeout zero did not check exactly once')"
    grep -q '^WARNING: Flatpak:.*gh workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/err" || return "$(fail 'missing manual command')"
}

test_flatpak_dispatch_failure_is_a_warning_with_rc_0() {
    DISPATCH_RC=1 flatpak_publish production-101 0 1 > "$T/out" 2> "$T/err"
    [ $? -eq 0 ] || return "$(fail "nonzero exit: $(cat "$T/err")")"
    grep -Fxq 'workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/flatpak-calls" || return "$(fail 'no dispatch attempt')"
    [[ ! -s "$T/out" ]] && grep -q '^WARNING: Flatpak:.*gh workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/err" \
        || return "$(fail 'missing warning or unexpected success line')"
}

test_flatpak_reports_dispatch_even_if_the_run_lookup_fails() {
    LOOKUP_RC=1 flatpak_publish production-101 0 30 > "$T/out" 2> "$T/err"
    [ $? -eq 0 ] || return "$(fail "nonzero exit: $(cat "$T/err")")"
    [[ ! -s "$T/err" ]] && grep -Fxq 'Flatpak: started; see https://github.com/AndBible/flatpak/actions' "$T/out" || return "$(fail 'missing fallback link')"
    [[ $(grep -c '^workflow run ' "$T/flatpak-calls") == 1 ]] || return "$(fail 'retried the dispatch')"
}

test_flatpak_run_lookup_stops_after_one_minute() {
    LOOKUP_RC=1 flatpak_publish production-101 0 25 > "$T/out" 2>&1 || return "$(fail 'publish failed')"
    [[ $(< "$T/flatpak-sleeps") == $'25\n25\n10' ]] || return "$(fail 'expected sleeps of 25s, 25s and 10s to the run lookup deadline')"
    [[ $(grep -cFx 'post-dispatch run lookup' "$T/flatpak-calls") == 3 ]] || return "$(fail 'expected three run lookups before the deadline')"
    grep -Fxq 'Flatpak: started; see https://github.com/AndBible/flatpak/actions' "$T/out" || return "$(fail 'missing fallback link')"
}

test_flatpak_other_tags_do_nothing() {
    local tag
    for tag in beta-101 test-5 production- production-1x; do
        flatpak_publish "$tag" 0 1 > "$T/out" 2>&1
        [ $? -eq 0 ] || return "$(fail "nonzero exit: $(cat "$T/out")")"
        [[ ! -s "$T/out" && ! -s "$T/flatpak-calls" ]] || return "$(fail "$tag acted")"
    done
}

test_flatpak_disabled_unless_variable_true() {
    local flag
    for flag in TRUE unset; do
        FLATPAK_FLAG="$flag" flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
        grep -q '^variable list .*FLATPAK_REPO_ENABLED' "$T/flatpak-calls" || return "$(fail 'variable not read')"
        grep -Fxq 'Flatpak: disabled (FLATPAK_REPO_ENABLED not true)' "$T/out" || return "$(fail "missing disabled line for $flag")"
        if grep -Eq 'WARNING: Flatpak:' "$T/out" || grep -Eq '/releases/tags/|^workflow run ' "$T/flatpak-calls"; then
            return "$(fail "warned, polled or dispatched for $flag")"
        fi
    done
}

test_flatpak_warns_if_the_switch_cannot_be_read() {
    local flag
    for flag in unreadable timed-out; do
        FLATPAK_FLAG="$flag" flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
        grep -Eq '^WARNING: Flatpak:.*FLATPAK_REPO_ENABLED.*gh workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/out" \
            || return "$(fail "missing switch warning and manual command for $flag")"
        if grep -q '^Flatpak: disabled' "$T/out" || grep -Eq '/releases/tags/|^workflow run ' "$T/flatpak-calls"; then
            return "$(fail "reported disabled, polled or dispatched for $flag")"
        fi
    done
}

test_flatpak_beta_release_does_not_read_the_switch_or_dispatch() {
    FLATPAK_FLAG=true flatpak_release --beta > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q 'GitHub release .* (beta-101) started' "$T/out" || return "$(fail 'beta release did not start')"
    if grep -Eq 'FLATPAK_REPO_ENABLED|/releases/tags/|^workflow run ' "$T/flatpak-calls" || grep -q 'Flatpak:' "$T/out"; then
        return "$(fail 'beta entered the Flatpak release step')"
    fi
}

test_flatpak_and_flathub_gates_are_separate() {
    FLATPAK_FLAG=true FLATHUB_FLAG=false flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -Fxq 'variable get FLATHUB_ENABLED' "$T/flatpak-calls" || return "$(fail 'Flathub variable not read')"
    grep -Fxq 'Flathub: disabled (FLATHUB_ENABLED not true)' "$T/out" || return "$(fail 'Flathub not disabled')"
    grep -Fxq 'workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/flatpak-calls" || return "$(fail 'Flathub switch blocked Flatpak')"
    FLATPAK_FLAG=false FLATHUB_FLAG=true flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -q 'Flathub deployment approval runs in the background too' "$T/out" || return "$(fail 'Flatpak switch blocked Flathub')"
    grep -Fxq 'Flatpak: disabled (FLATPAK_REPO_ENABLED not true)' "$T/out" || return "$(fail 'Flatpak not disabled')"
}

test_flatpak_checks_once_when_windows_signing_fails() {
    FLATPAK_FLAG=true SIGNING_STATE='completed failure' READY_ON=2 flatpak_release > "$T/out" 2>&1 \
        || return "$(fail "rc $? $(cat "$T/out")")"
    [[ $(grep -cF 'repos/{owner}/{repo}/releases/tags/production-101' "$T/flatpak-calls") == 1 ]] || return "$(fail 'expected one release check')"
    if grep -Eq '^workflow run |^sleep ' "$T/flatpak-calls"; then return "$(fail 'waited or dispatched after signing failed')"; fi
    grep -q '^WARNING: Flatpak:' "$T/out" || return "$(fail 'missing warning')"
}

test_flatpak_retries_after_signing_and_dispatches_once() {
    FLATPAK_FLAG=true READY_ON=2 ALLOW_FLATPAK_SLEEP=true DISPATCH_URL=https://github.com/AndBible/flatpak/actions/runs/99 \
        flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    local calls
    calls=$(grep -E 'windows-sign|/releases/tags/|^sleep |^workflow run ' "$T/flatpak-calls" | cut -d' ' -f1-5)
    [[ "$calls" == "$(printf '%s\n' \
        'api --method GET repos/{owner}/{repo}/actions/runs/4242/jobs --jq' \
        'api --method GET repos/{owner}/{repo}/releases/tags/production-101 --jq' 'sleep 30' \
        'api --method GET repos/{owner}/{repo}/releases/tags/production-101 --jq' \
        'workflow run publish.yml -R AndBible/flatpak')" ]] || return "$(fail "expected signing, poll, one sleep, poll, and exactly one dispatch: $calls")"
    grep -Fxq 'workflow run publish.yml -R AndBible/flatpak -f tag=production-101' "$T/flatpak-calls" || return "$(fail 'dispatch had the wrong tag')"
    grep -Fxq 'Flatpak: https://github.com/AndBible/flatpak/actions/runs/99' "$T/out" || return "$(fail 'missing run receipt')"
}

test_flatpak_interrupted_helper_does_not_fail_the_release() {
    FLATPAK_FLAG=true READY_ON=2 TERMINATE_FLATPAK_WAIT=true flatpak_release > "$T/out" 2>&1 \
        || return "$(fail "Flatpak failure changed the exit code: $(cat "$T/out")")"
    grep -q '^sleep 30$' "$T/flatpak-calls" || return "$(fail 'did not reach the interrupted wait')"
    grep -q 'GitHub release .* (production-101) started' "$T/out" || return "$(fail 'release summary missing')"
    if grep -q '^workflow run ' "$T/flatpak-calls"; then return "$(fail 'dispatched after the wait was interrupted')"; fi
}

test_flatpak_waits_explain_how_to_skip_and_publish_manually() {
    FLATPAK_FLAG=true DISPATCH_URL=https://github.com/AndBible/flatpak/actions/runs/99 flatpak_release > "$T/out" 2>&1 \
        || return "$(fail "rc $? $(cat "$T/out")")"
    local manual='gh workflow run publish.yml -R AndBible/flatpak -f tag=production-101'
    grep -E '^Waiting .*Windows signing.*Ctrl-C.*skip.*Flatpak' "$T/out" | grep -Fq "$manual" \
        || return "$(fail 'signing wait does not explain that Ctrl-C skips Flatpak or show the manual command')"
    grep -E '^Waiting .*1800 seconds.*Linux tarball.*Ctrl-C.*skip.*Flatpak' "$T/out" | grep -Fq "$manual" \
        || return "$(fail 'tarball wait does not show the deadline, Ctrl-C or the manual command')"
}

APT_DISPATCH='workflow run publish.yml -R AndBible/deb -f tag=production-101'
FLATPAK_DISPATCH='workflow run publish.yml -R AndBible/flatpak -f tag=production-101'

test_apt_release_dispatches_once() {
    APT_FLAG=true flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [[ $(grep '^workflow run ' "$T/flatpak-calls") == "$APT_DISPATCH" ]] || return "$(fail "expected exactly one Apt dispatch: $(grep '^workflow run ' "$T/flatpak-calls")")"
    grep -Fxq 'Apt: https://github.com/AndBible/deb/actions/runs/77' "$T/out" || return "$(fail 'missing run receipt')"
    grep -Fxq 'Flatpak: disabled (FLATPAK_REPO_ENABLED not true)' "$T/out" || return "$(fail 'Flatpak not disabled')"
    grep -E '^Waiting .*Windows signing.*Ctrl-C.*skips Apt' "$T/out" | grep -Fq "gh $APT_DISPATCH" || return "$(fail 'signing wait does not explain the Apt skip')"
}

test_apt_disabled_unless_variable_true() {
    local flag
    for flag in TRUE unset; do
        APT_FLAG="$flag" FLATPAK_FLAG=true flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
        grep -Fxq 'Apt: disabled (APT_REPO_ENABLED not true)' "$T/out" || return "$(fail "missing disabled line for $flag")"
        if grep -q 'WARNING: Apt:' "$T/out" || grep -Fxq "$APT_DISPATCH" "$T/flatpak-calls"; then return "$(fail "warned or dispatched for $flag")"; fi
        grep -Fxq "$FLATPAK_DISPATCH" "$T/flatpak-calls" || return "$(fail 'the Apt switch blocked Flatpak')"
    done
}

test_apt_warns_if_the_switch_cannot_be_read() {
    APT_FLAG=unreadable FLATPAK_FLAG=true flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -E '^WARNING: Apt:.*APT_REPO_ENABLED' "$T/out" | grep -Fq "gh $APT_DISPATCH" || return "$(fail 'missing switch warning and manual command')"
    if grep -q '^Apt: disabled' "$T/out" || grep -Fxq "$APT_DISPATCH" "$T/flatpak-calls"; then return "$(fail 'reported disabled or dispatched')"; fi
    grep -Fxq "$FLATPAK_DISPATCH" "$T/flatpak-calls" || return "$(fail 'the unreadable Apt switch blocked Flatpak')"
}

test_apt_beta_release_does_nothing() {
    APT_FLAG=true flatpak_release --beta > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    if grep -Eq 'APT_REPO_ENABLED|^workflow run ' "$T/flatpak-calls" || grep -q 'Apt:' "$T/out"; then return "$(fail 'beta entered the Apt step')"; fi
}

test_apt_missing_package_is_a_warning() {
    APT_FLAG=true ALLOW_FLATPAK_SLEEP=false SIGNING_STATE='completed failure' DEB_NAME=andbible-desktop-production-100-amd64.deb \
        flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    grep -E '^WARNING: Apt: andbible-desktop-production-101-amd64\.deb is not on the published release' "$T/out" | grep -Fq "gh $APT_DISPATCH" \
        || return "$(fail 'missing warning or manual command')"
    if grep -q '^workflow run ' "$T/flatpak-calls"; then return "$(fail 'dispatched without the package')"; fi
}

test_apt_waits_for_the_debian_package_only() {
    # The tarball is not there (READY_ON), the .deb is: each repository waits for its own asset.
    READY_ON=99 apt_publish production-101 60 1 > "$T/out" 2>&1
    grep -Fxq "$APT_DISPATCH" "$T/flatpak-calls" || return "$(fail 'the Apt publish waited for the tarball')"
    grep -E '^Waiting .*published Debian package .*Ctrl-C skips Apt' "$T/out" | grep -Fq "gh $APT_DISPATCH" || return "$(fail 'unclear wait message')"
}

test_apt_rejects_foreign_receipt() {
    APT_DISPATCH_URL=https://github.com/AndBible/flatpak/actions/runs/99 apt_publish production-101 0 30 > "$T/out" 2>&1
    grep -Fxq 'Apt: started; see https://github.com/AndBible/deb/actions' "$T/out" || return "$(fail 'receipt of another repository accepted')"
}

test_apt_runs_after_a_failed_flatpak_dispatch() {
    APT_FLAG=true FLATPAK_FLAG=true DISPATCH_RC=1 flatpak_release > "$T/out" 2>&1 || return "$(fail "rc $? $(cat "$T/out")")"
    [[ $(grep '^workflow run ' "$T/flatpak-calls") == "$FLATPAK_DISPATCH"$'\n'"$APT_DISPATCH" ]] || return "$(fail 'expected Flatpak, then Apt')"
    grep -q '^WARNING: Flatpak: could not dispatch' "$T/out" || return "$(fail 'missing Flatpak warning')"
    grep -Fxq 'Apt: https://github.com/AndBible/deb/actions/runs/77' "$T/out" || return "$(fail 'missing Apt receipt')"
    local hint; hint=$(grep -E '^Waiting .*Windows signing.*Ctrl-C.*Flatpak and Apt' "$T/out") || return "$(fail 'signing wait does not name both')"
    [[ "$hint" == *"gh $FLATPAK_DISPATCH"* && "$hint" == *"gh $APT_DISPATCH"* ]] || return "$(fail 'signing wait lacks a manual command')"
}

# package_wait <flatpak on> <apt on> <wait> <seconds that Flatpak takes>: record each publish and its time limit.
package_wait() (
    local helper; helper=$(sed -n '/^publish_package_repositories() {/,/^}$/p' "$REAL_REPO/scripts/github-release.sh")
    [[ -n "$helper" ]] || { echo 'Missing helper' >&2; return 1; }
    eval "$helper"
    local flatpak_seconds="$4"
    unset SECONDS; SECONDS=100
    publish_package_repository() {
        echo "$1 $2 $3 $5 $6"
        [[ "$1" != Flatpak ]] || SECONDS=$((SECONDS + flatpak_seconds))
        return 1
    }
    set -e
    publish_package_repositories "$1" "$2" production-101 "$3"
)

test_package_repositories_share_one_deadline() {
    local flatpak='Flatpak AndBible/flatpak andbible-desktop-production-101-linux-x64.tar.gz production-101'
    local apt='Apt AndBible/deb andbible-desktop-production-101-amd64.deb production-101'
    local expected
    while IFS='|' read -r arguments expected; do
        # shellcheck disable=SC2086
        [[ $(package_wait $arguments) == "$(printf '%b' "$expected")" ]] || return "$(fail "$arguments: $(package_wait $arguments)")"
    done <<EOF
true true 1800 0|$flatpak 1800\\n$apt 1800
true true 1800 600|$flatpak 1800\\n$apt 1200
true true 1800 1800|$flatpak 1800\\n$apt 0
true true 1800 1795|$flatpak 1800\\n$apt 0
true true 1800 1860|$flatpak 1800\\n$apt 0
true true 0 5|$flatpak 0\\n$apt 0
true false 1800 0|$flatpak 1800
false true 1800 0|$apt 1800
false false 1800 0|
EOF
}

for t in $(declare -F | awk '{print $3}' | grep '^test_'); do
    [ -z "$FILTER" ] || [[ "$t" == *"$FILTER"* ]] || continue
    cur=$t; rm -f "$T/failflag"
    "$t"; rc=$?
    if [ $rc -ne 0 ] || [ -e "$T/failflag" ]; then failn=$((failn + 1)); else pass=$((pass + 1)); echo "ok $t"; fi
done
echo "passed $pass, failed $failn"
[ "$failn" = 0 ]
