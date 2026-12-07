#!/usr/bin/env bash
# Tests for packaging/flatpak/prepare-flathub-submission.sh; uses a temp dir, never the real .local; no network.
# Run: bash packaging/flatpak/test-prepare-flathub-submission.sh
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPT="$HERE/prepare-flathub-submission.sh"
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
TAG=production-1234
COMMIT=0123456789abcdef0123456789abcdef01234567
failures=0
fail() { echo "FAIL [$1]: $2" >&2; failures=$((failures + 1)); }

# A copy of this directory outside any git repository, so the made-up commit is accepted.
rm -rf "$T/pkg"; mkdir -p "$T/pkg"; cp -a "$HERE/." "$T/pkg/"
run() { PACKAGING_DIR="$T/pkg" FLATHUB_SUBMISSION_ROOT="$T/out" bash "$SCRIPT" "$@"; }
D="$T/out/$TAG"

test_layout() {
    run "$TAG" "$COMMIT" > "$T/log" 2>&1 || { fail layout "rc $?: $(cat "$T/log")"; return; }
    local f
    for f in org.andbible.AndBible.yml gradle-sources.json node-sources.json flathub.json andbible README-maintainer.txt; do
        [[ -f "$D/$f" ]] || fail layout "$f missing"
    done
    [[ ! -e "$D/ci-manifest.yml" ]] || fail layout "ci-manifest.yml present"
    python3 -I - "$D/flathub.json" <<'PY' || fail layout "flathub.json is not exactly only-arches [x86_64]"
import json, sys
assert json.load(open(sys.argv[1])) == {"only-arches": ["x86_64"]}
PY
    grep -q "^        tag: $TAG\$" "$D/org.andbible.AndBible.yml" || fail layout "tag not pinned"
    grep -q "^        commit: $COMMIT\$" "$D/org.andbible.AndBible.yml" || fail layout "commit not pinned"
    cmp -s "$HERE/gradle-sources.json" "$D/gradle-sources.json" || fail layout "gradle sources differ"
    cmp -s "$HERE/node-sources.json" "$D/node-sources.json" || fail layout "node sources differ"
}

test_readme() {
    local r="$D/README-maintainer.txt"
    [[ -f "$r" ]] || { fail readme "missing"; return; }
    local w
    for w in "flathub/flathub" "new-pr" "pull request" "https://andbible.org/.well-known/org.flathub.VerifiedApps.txt" \
             "website/content-root" "current-stable" "$TAG" "$COMMIT"; do
        grep -qF -- "$w" "$r" || fail readme "does not mention '$w'"
    done
}

test_rerun_replaces_old_output() {
    echo stale > "$D/stale.txt"
    run "$TAG" "$COMMIT" > "$T/log" 2>&1 || { fail rerun "rc $?"; return; }
    [[ ! -e "$D/stale.txt" ]] || fail rerun "stale file kept"
}

test_bad_arguments() {
    run beta-x "$COMMIT" > /dev/null 2>&1; [[ $? -eq 2 ]] || fail bad_args "bad tag accepted"
    run "$TAG" abc > /dev/null 2>&1; [[ $? -eq 2 ]] || fail bad_args "short commit accepted"
    run > /dev/null 2>&1; [[ $? -eq 2 ]] || fail bad_args "no arguments accepted"
}

test_default_root_is_not_touched() {
    # Without FLATHUB_SUBMISSION_ROOT the output goes to <repo>/.local; only check the script says so, never run it.
    grep -q '\.local/flathub-submission' "$SCRIPT" || fail default_root "default path not .local/flathub-submission"
}

test_layout; test_readme; test_rerun_replaces_old_output; test_bad_arguments; test_default_root_is_not_touched
if [[ $failures -gt 0 ]]; then echo "$failures failure(s)" >&2; exit 1; fi
echo "All prepare-flathub-submission tests passed"
