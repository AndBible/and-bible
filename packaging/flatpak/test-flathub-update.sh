#!/usr/bin/env bash
# Tests for packaging/flatpak/flathub-update.sh against a throwaway "Flathub checkout"; no network.
# Run: bash packaging/flatpak/test-flathub-update.sh
set -uo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
SCRIPT="$HERE/flathub-update.sh"
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
TAG=production-1234
COMMIT=0123456789abcdef0123456789abcdef01234567
# The pins the manifest has now, read from it so that a re-pin does not break these tests.
pin_of() { grep -A1 "url: https://github.com/$1.git" "$HERE/org.andbible.AndBible.yml" | sed -n 's/^ *commit: //p'; }
APP_PIN=$(pin_of AndBible/and-bible)
SWORD_PIN=$(pin_of AndBible/kotlin-sword)
failures=0
fail() { echo "FAIL [$1]: $2" >&2; failures=$((failures + 1)); }

# A copy of this directory outside any git repository, as the tests that use a made-up commit need.
copy_pkg() { rm -rf "$T/pkg"; mkdir -p "$T/pkg"; cp -a "$HERE/." "$T/pkg/"; }

# A Flathub checkout holding an older copy of the manifest.
fresh_checkout() { rm -rf "$T/flathub"; mkdir -p "$T/flathub"; cp "$HERE/org.andbible.AndBible.yml" "$T/flathub/"; echo old > "$T/flathub/gradle-sources.json"; }

test_pins_tag_and_commit() {
    fresh_checkout; copy_pkg
    PACKAGING_DIR="$T/pkg" bash "$SCRIPT" "$T/flathub" "$TAG" "$COMMIT" > "$T/out" 2>&1 || { fail pins_tag_and_commit "rc $?: $(cat "$T/out")"; return; }
    local m="$T/flathub/org.andbible.AndBible.yml"
    python3 -I - "$m" "$TAG" "$COMMIT" "$APP_PIN" <<'PY' || fail pins_tag_and_commit "app source not pinned"
import re, sys
text = open(sys.argv[1]).read()
tag, commit = sys.argv[2:4]
m = re.search(r'url: https://github\.com/AndBible/and-bible\.git\n(\s+)tag: (\S+)\n\s+commit: (\S+)\n', text)
assert m, "no tag+commit under the app source"
assert m.group(2) == tag and m.group(3) == commit, m.groups()
assert text.count('tag: ') == 1, "exactly one tag pin"
assert sys.argv[4] and sys.argv[4] not in text, "old commit left behind"
PY
    # Everything else of the manifest is untouched.
    diff <(grep -v -e 'tag: ' -e 'commit: ' "$HERE/org.andbible.AndBible.yml") <(grep -v -e 'tag: ' -e 'commit: ' "$m") > /dev/null \
        || fail pins_tag_and_commit "other manifest lines changed"
    [[ -n "$SWORD_PIN" ]] && grep -q "commit: $SWORD_PIN" "$m" || fail pins_tag_and_commit "kotlin-sword pin changed although the source is not in a git repository"
}

test_copies_all_files() {
    fresh_checkout; copy_pkg
    PACKAGING_DIR="$T/pkg" bash "$SCRIPT" "$T/flathub" "$TAG" "$COMMIT" > "$T/out" 2>&1 || { fail copies_all_files "rc $?: $(cat "$T/out")"; return; }
    local f
    for f in gradle-sources.json node-sources.json flathub.json andbible; do
        [[ -f "$T/flathub/$f" ]] || { fail copies_all_files "$f missing"; continue; }
        cmp -s "$HERE/$f" "$T/flathub/$f" || fail copies_all_files "$f differs from the source"
    done
    [[ -f "$T/flathub/org.andbible.AndBible.yml" ]] || fail copies_all_files "manifest missing"
    [[ ! -e "$T/flathub/ci-manifest.yml" ]] || fail copies_all_files "ci manifest copied"
}

test_refuses_two_app_sources() {
    fresh_checkout
    local src="$T/src"; rm -rf "$src"; mkdir -p "$src"; cp -a "$HERE/." "$src/"
    python3 -I - "$src/org.andbible.AndBible.yml" <<'PY'
import re, sys
p = sys.argv[1]; t = open(p).read()
block = re.search(r'      - type: git\n        url: https://github\.com/AndBible/and-bible\.git\n.*?\n(?=      - type)', t, re.S).group(0)
open(p, 'w').write(t.replace(block, block + block, 1))
PY
    local rc=0
    PACKAGING_DIR="$src" bash "$SCRIPT" "$T/flathub" "$TAG" "$COMMIT" > "$T/out" 2>&1 || rc=$?
    [[ $rc -eq 1 ]] || { fail refuses_two_app_sources "rc $rc, expected 1: $(cat "$T/out")"; return; }
    grep -qi 'exactly one' "$T/out" || fail refuses_two_app_sources "message: $(cat "$T/out")"
    [[ "$(cat "$T/flathub/gradle-sources.json")" == old ]] || fail refuses_two_app_sources "checkout modified despite the refusal"
}

# A repository holding gitlinks for kotlin-sword and kdom, with this directory as packaging/flatpak.
make_repo() {
    local r="$T/repo"; rm -rf "$r"; mkdir -p "$r/packaging"; cp -a "$HERE" "$r/packaging/flatpak"
    git -C "$r" init -q
    git -C "$r" update-index --add --cacheinfo "160000,1111111111111111111111111111111111111111,kotlin-sword"
    [[ "${1:-both}" == both ]] && git -C "$r" update-index --add --cacheinfo "160000,2222222222222222222222222222222222222222,kdom"
    git -C "$r" add packaging
    git -C "$r" -c user.name=t -c user.email=t@t commit -qm c
    git -C "$r" rev-parse HEAD
}

test_syncs_submodule_gitlinks_in_a_repository() {
    fresh_checkout
    local sha; sha=$(make_repo)
    PACKAGING_DIR="$T/repo/packaging/flatpak" bash "$SCRIPT" "$T/flathub" "$TAG" "$sha" > "$T/out" 2>&1 || { fail syncs_submodule_gitlinks "rc $?: $(cat "$T/out")"; return; }
    local m="$T/flathub/org.andbible.AndBible.yml"
    grep -q 'commit: 1111111111111111111111111111111111111111' "$m" || fail syncs_submodule_gitlinks "kotlin-sword not synced"
    grep -q 'commit: 2222222222222222222222222222222222222222' "$m" || fail syncs_submodule_gitlinks "kdom not synced"
    grep -q "tag: $TAG" "$m" && grep -q "commit: $sha" "$m" || fail syncs_submodule_gitlinks "app source not pinned"
}

test_fails_closed_without_gitlink_in_a_repository() {
    fresh_checkout
    local sha rc=0; sha=$(make_repo kotlin-sword-only)
    PACKAGING_DIR="$T/repo/packaging/flatpak" bash "$SCRIPT" "$T/flathub" "$TAG" "$sha" > "$T/out" 2>&1 || rc=$?
    [[ $rc -eq 1 ]] && grep -q 'no gitlink for kdom' "$T/out" || fail fails_closed "rc $rc: $(cat "$T/out")"
    [[ "$(cat "$T/flathub/gradle-sources.json")" == old ]] || fail fails_closed "checkout modified"
    # An unknown commit inside the repository is refused too, unless explicitly allowed.
    rc=0; PACKAGING_DIR="$T/repo/packaging/flatpak" bash "$SCRIPT" "$T/flathub" "$TAG" "$COMMIT" > "$T/out" 2>&1 || rc=$?
    [[ $rc -eq 1 ]] || fail fails_closed "unknown commit accepted (rc $rc)"
    FLATHUB_ALLOW_NO_GITLINKS=1 PACKAGING_DIR="$T/repo/packaging/flatpak" bash "$SCRIPT" "$T/flathub" "$TAG" "$COMMIT" > "$T/out" 2>&1 \
        || fail fails_closed "explicit allowance refused: $(cat "$T/out")"
}

test_rejects_bad_arguments() {
    fresh_checkout
    local rc
    for args in "$T/flathub test-5 $COMMIT" "$T/flathub $TAG notasha" "$T/missing $TAG $COMMIT"; do
        rc=0; bash "$SCRIPT" $args > "$T/out" 2>&1 || rc=$?
        [[ $rc -eq 2 ]] || fail rejects_bad_arguments "'$args' gave rc $rc"
    done
}

for t in test_pins_tag_and_commit test_copies_all_files test_refuses_two_app_sources test_syncs_submodule_gitlinks_in_a_repository test_fails_closed_without_gitlink_in_a_repository test_rejects_bad_arguments; do
    before=$failures; "$t"; [[ $failures -eq $before ]] && echo "ok ${t#test_}"
done
[[ $failures -eq 0 ]] || { echo "$failures failure(s)" >&2; exit 1; }
