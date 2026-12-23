#!/usr/bin/env bash
# Tests scripts/push.sh (make push) against throwaway local bare repositories: a submodule commit that
# an intermediate superproject commit names, but that later submodule history no longer contains, must
# be published so `git push --recurse-submodules=check` accepts the superproject push.
set -euo pipefail
push=$(cd "$(dirname "$0")" && pwd)/push.sh
t=$(mktemp -d); trap 'rm -rf "$t"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
g() { git -c protocol.file.allow=always -c user.name=t -c user.email=t@t -c init.defaultBranch=main "$@"; }
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1

setup() {
    rm -rf "$t"/*
    g init -q --bare "$t/sub.git"; g init -q --bare "$t/super.git"
    g clone -q "$t/sub.git" "$t/sub" 2>/dev/null
    g -C "$t/sub" commit -q --allow-empty -m A; g -C "$t/sub" push -q origin main
    g clone -q "$t/super.git" "$t/super" 2>/dev/null
    g -C "$t/super" commit -q --allow-empty -m root
    g -C "$t/super" submodule add -q "$t/sub.git" sub
    g -C "$t/super" commit -q -m "add sub"; g -C "$t/super" push -q origin main
    s=$t/super/sub
    # orphan: B on a side line, named by one superproject commit, then abandoned
    g -C "$s" checkout -q -b side; g -C "$s" commit -q --allow-empty -m B; B=$(g -C "$s" rev-parse HEAD)
    g -C "$t/super" commit -q -am "bump sub to B"
    g -C "$s" checkout -q main; g -C "$s" commit -q --allow-empty -m C; C=$(g -C "$s" rev-parse HEAD)
    g -C "$t/super" commit -q -am "bump sub to C"
}

# 1. Without the fix, the plain check refuses: the scenario reproduces the bug.
setup
g -C "$s" push -q origin "$C:refs/heads/main"
g -C "$t/super" push -q --recurse-submodules=check origin main 2>/dev/null && fail "scenario does not reproduce: check accepted"

# 2. --dry-run pushes nothing and names exactly the HEAD gitlink and the orphan.
setup
out=$(cd "$t/super" && "$push" --dry-run sub 2>&1) || fail "dry run failed: $out"
grep -q "\[dry-run\] git -C sub push origin $C:refs/heads/main" <<<"$out" || fail "dry run: no HEAD gitlink push: $out"
grep -q "\[dry-run\] git -C sub push origin $B:refs/heads/gitlink/$B" <<<"$out" || fail "dry run: no orphan push: $out"
[ "$(grep -c '\[dry-run\] git -C sub push' <<<"$out")" = 2 ] || fail "dry run: unexpected submodule pushes: $out"
[ "$(g -C "$t/sub.git" for-each-ref --format='%(refname)')" = refs/heads/main ] || fail "dry run created submodule branches"
[ "$(g -C "$t/sub.git" rev-parse main)" != "$C" ] || fail "dry run pushed the submodule"
[ "$(g -C "$t/super.git" rev-parse main)" != "$(g -C "$t/super" rev-parse HEAD)" ] || fail "dry run pushed the superproject"

# 3. The real run publishes the orphan and the superproject push goes through.
setup
out=$(cd "$t/super" && "$push" sub 2>&1) || fail "push failed: $out"
[ "$(g -C "$t/sub.git" rev-parse main)" = "$C" ] || fail "sub main not at C"
[ "$(g -C "$t/sub.git" rev-parse "gitlink/$B")" = "$B" ] || fail "orphan B not published"
[ "$(g -C "$t/super.git" rev-parse main)" = "$(g -C "$t/super" rev-parse HEAD)" ] || fail "superproject not pushed"

# 4. Gitlinks already reachable from the HEAD gitlink get no extra branch.
setup
g -C "$s" checkout -q main; g -C "$s" merge -q --no-edit side; g -C "$t/super" commit -q -am "bump sub to merge"
out=$(cd "$t/super" && "$push" sub 2>&1) || fail "push failed: $out"
[ -z "$(g -C "$t/sub.git" for-each-ref refs/heads/gitlink)" ] || fail "ancestor got a gitlink branch"

# 5. A submodule that replaced a plain directory: the older commits hold a tree at that path, not a gitlink,
#    and must be skipped (no "not in the local clone" refusal, no gitlink branch).
rm -rf "$t"/*
g init -q --bare "$t/vid.git"; g init -q --bare "$t/super.git"
g clone -q "$t/vid.git" "$t/vid" 2>/dev/null
g -C "$t/vid" commit -q --allow-empty -m V; g -C "$t/vid" push -q origin main
g clone -q "$t/super.git" "$t/super" 2>/dev/null
mkdir -p "$t/super/vid"; echo old > "$t/super/vid/file"; g -C "$t/super" add vid; g -C "$t/super" commit -q -m "plain dir"
g -C "$t/super" push -q origin main
echo more > "$t/super/vid/file"; g -C "$t/super" commit -q -am "unpublished change in the plain dir"
g -C "$t/super" rm -q -r vid; g -C "$t/super" commit -q -m "remove dir"
g -C "$t/super" submodule add -q "$t/vid.git" vid; g -C "$t/super" commit -q -m "dir becomes a submodule"
V=$(g -C "$t/vid" rev-parse HEAD)
out=$(cd "$t/super" && "$push" --dry-run vid 2>&1) || fail "dir-to-submodule dry run failed: $out"
grep -q "\[dry-run\] git -C vid push origin $V:refs/heads/main" <<<"$out" || fail "dir-to-submodule: no HEAD gitlink push: $out"
[ "$(grep -c '\[dry-run\] git -C vid push' <<<"$out")" = 1 ] || fail "dir-to-submodule: tree taken for a gitlink: $out"

# 6. A lost gitlink: an intermediate superproject commit names a submodule commit that exists in no clone (it was
#    amended away in the container that made it). Nothing can publish it; push.sh warns and goes on, and git's own
#    --recurse-submodules=check accepts a gitlink the submodule does not have, so the superproject push succeeds.
setup
g -C "$s" branch -q -D side
g -C "$s" reflog expire --expire=now --all; g -C "$s" gc -q --prune=now
g -C "$s" cat-file -e "$B^{commit}" 2>/dev/null && fail "lost-gitlink setup: B still present"
out=$(cd "$t/super" && "$push" sub 2>&1) || fail "lost gitlink: push failed: $out"
grep -q "warning: gitlink $B .* is in no local clone" <<<"$out" || fail "lost gitlink: no warning: $out"
[ "$(g -C "$t/sub.git" rev-parse main)" = "$C" ] || fail "lost gitlink: sub main not at C"
[ -z "$(g -C "$t/sub.git" for-each-ref refs/heads/gitlink)" ] || fail "lost gitlink: got a gitlink branch"
[ "$(g -C "$t/super.git" rev-parse main)" = "$(g -C "$t/super" rev-parse HEAD)" ] || fail "lost gitlink: superproject not pushed"

# 7. A listed submodule that is not checked out, while the pushed commits change its gitlink: refused before anything is
#    pushed, because nothing can tell whether its remote has the commit.
uncheckout() { g -C "$t/super" submodule deinit -q -f "$1"; [ ! -e "$t/super/$1/.git" ] || fail "setup: $1 still checked out"; }
nothing_pushed() {
    [ "$(g -C "$t/super.git" for-each-ref --format='%(objectname)')" = "$super_before" ] || fail "$1: superproject pushed"
    [ "$(g -C "$t/sub.git" for-each-ref --format='%(objectname)')" = "$sub_before" ] || fail "$1: a submodule was pushed"
}
remember() {
    super_before=$(g -C "$t/super.git" for-each-ref --format='%(objectname)')
    sub_before=$(g -C "$t/sub.git" for-each-ref --format='%(objectname)')
}
expect_refusal() {   # name path [checked-out submodule listed before it]
    local out
    remember
    for opt in --dry-run ""; do
        if out=$(cd "$t/super" && "$push" $opt ${3:-} "$2" 2>&1); then fail "$1 ($opt): accepted: $out"; fi
        grep -q "$2 is not checked out" <<<"$out" || fail "$1 ($opt): unclear message: $out"
        grep -q "git submodule update --init --checkout $2" <<<"$out" || fail "$1 ($opt): does not say what to run: $out"
        nothing_pushed "$1 ($opt)"
    done
}
setup; uncheckout sub
expect_refusal "bumped, not checked out" sub

# 7b. The same for a new submodule, also when a checked-out submodule with commits to push is listed before it.
setup
g init -q --bare "$t/new.git"; g clone -q "$t/new.git" "$t/new" 2>/dev/null
g -C "$t/new" commit -q --allow-empty -m N; g -C "$t/new" push -q origin main
g -C "$t/super" submodule add -q "$t/new.git" new; g -C "$t/super" commit -q -m "add new"; uncheckout new
expect_refusal "new, not checked out" new sub

# 7c. A bump made on a side branch and merged is found too.
setup
g -C "$t/super" push -q origin main
g -C "$t/super" checkout -q -b child; g -C "$s" commit -q --allow-empty -m D; g -C "$t/super" commit -q -am "bump sub to D"
g -C "$t/super" checkout -q main; g -C "$t/super" commit -q --allow-empty -m other
g -C "$t/super" merge -q --no-ff --no-edit child; uncheckout sub
expect_refusal "bump merged, not checked out" sub

# 8. Not checked out and no pushed commit changes the gitlink (an optional checkout): plain skip, the superproject goes out.
setup
g -C "$s" push -q origin "$C:refs/heads/main" "$B:refs/heads/side"; g -C "$t/super" push -q origin main
g -C "$t/super" commit -q --allow-empty -m "no submodule change"; uncheckout sub
out=$(cd "$t/super" && "$push" sub 2>&1) || fail "unchanged, not checked out: push failed: $out"
grep -q "sub not checked out, skipping" <<<"$out" || fail "unchanged, not checked out: no skip note: $out"
[ "$(g -C "$t/super.git" rev-parse main)" = "$(g -C "$t/super" rev-parse HEAD)" ] || fail "unchanged, not checked out: superproject not pushed"

# 8b. Merging a published bump (it is on an origin branch) does not count as a change of the pushed commits.
setup
g -C "$s" push -q origin "$C:refs/heads/main" "$B:refs/heads/side"; g -C "$t/super" push -q origin main
g -C "$t/super" checkout -q -b topic HEAD~2; g -C "$t/super" commit -q --allow-empty -m topic
g -C "$t/super" merge -q --no-ff --no-edit main; uncheckout sub
out=$(cd "$t/super" && "$push" sub 2>&1) || fail "published bump merged: push failed: $out"
grep -q "sub not checked out, skipping" <<<"$out" || fail "published bump merged: no skip note: $out"

echo "PUSH TESTS OK"
