#!/usr/bin/env bash
# make push: push the current branch, publishing our own submodules first so no pushed gitlink points at
# an unpublished commit.
#
#   scripts/push.sh [--dry-run] <submodule>...
#
# For each submodule:
#  1. The commit HEAD's gitlink names (not the checkout, which can lag behind) goes to the submodule
#     branch named after the superproject branch, fast-forward only.
#  2. `git push --recurse-submodules=check` inspects the gitlink of EVERY commit being pushed, not just
#     HEAD's. An intermediate gitlink can name a commit that later submodule history left out (a child
#     container's submodule commit that was merged around). Each such commit that no origin branch
#     contains goes to its own branch `gitlink/<sha>`, so the history stays fetchable.
# A submodule that is not checked out is skipped, unless a commit being pushed changes its gitlink: then nothing is pushed.
# Finally the superproject branch is pushed with --recurse-submodules=check as the safety net.
# --dry-run prints the pushes instead of running them (needs no network and no key touch).
set -euo pipefail

dry=0
if [ "${1:-}" = --dry-run ]; then dry=1; shift; fi
run() { if [ "$dry" = 1 ]; then echo "[dry-run] $*"; else "$@"; fi; }
die() { echo "push: $*" >&2; exit 1; }

branch=$(git symbolic-ref --short HEAD 2>/dev/null) || die "detached HEAD"
# The superproject commits this push publishes: the ones no origin branch has yet.
mapfile -t new_commits < <(git rev-list HEAD --not --remotes=origin)

# The gitlink a commit holds at a path; empty for no entry or a plain directory (mode 040000).
gitlink() { git ls-tree "$1" -- "$2" | awk '$1 == "160000" { print $3 }'; }

# A submodule that is not checked out cannot be published from here, and --recurse-submodules=check does not look into it
# either. That is fine for an optional checkout nobody touched, but not when a commit being pushed names a new gitlink:
# the remote may not have it. Checked for all submodules before the first push. `diff-tree -c` lists a merge only when it
# differs from every parent, so a merged-in bump that origin already has does not count.
refused=0
for sm in "$@"; do
    [ ! -e "$sm/.git" ] || continue
    for c in "${new_commits[@]}"; do
        [ -n "$(git diff-tree -r -c --root --no-commit-id --name-only "$c" -- "$sm")" ] || continue
        sha=$(gitlink "$c" "$sm")
        [ -n "$sha" ] || continue
        echo "push: $sm is not checked out, but $(git log -1 --format='%h %s' "$c") sets its gitlink to $sha," >&2
        echo "push:   which may be on no remote. Check it out and rerun: git submodule update --init --checkout $sm" >&2
        echo "push:   (if that cannot find the commit, fetch it into $sm from the clone or bundle that has it)" >&2
        refused=1
        break
    done
done
[ "$refused" = 0 ] || die "nothing pushed"

for sm in "$@"; do
    if [ ! -e "$sm/.git" ]; then echo "push: $sm not checked out, skipping"; continue; fi
    head_sha=$(git rev-parse "HEAD:$sm")
    [ "$(git -C "$sm" rev-parse HEAD)" = "$head_sha" ] ||
        echo "push: note: $sm checkout differs from the committed gitlink; pushing the gitlink"
    echo "push: $sm ($(git -C "$sm" rev-parse --short "$head_sha") -> $branch)"
    run git -C "$sm" push origin "$head_sha:refs/heads/$branch"

    declare -A seen=()
    for c in "${new_commits[@]}"; do
        # only a gitlink (mode 160000): an older commit may hold a plain directory at that path (a submodule that
        # replaced a directory, e.g. website/video), which is not a submodule commit to publish
        sha=$(gitlink "$c" "$sm")
        [ -n "$sha" ] || continue
        [ -z "${seen[$sha]:-}" ] || continue
        seen[$sha]=1
        # A gitlink whose commit no clone has any more (amended away in the container that made it) cannot be
        # published. git's own --recurse-submodules=check accepts it too, so warn and go on; if the commit does
        # exist elsewhere, fetch it into this clone first and rerun, and it gets its gitlink/ branch.
        if ! git -C "$sm" cat-file -e "$sha^{commit}" 2>/dev/null; then
            echo "push: $sm: warning: gitlink $sha (superproject $(git log -1 --format='%h %s' "$c")) is in no local clone;" \
                 "pushing without it (fetch it first if it still exists elsewhere)" >&2
            continue
        fi
        # published by step 1, or already on an origin branch
        git -C "$sm" merge-base --is-ancestor "$sha" "$head_sha" && continue
        [ -z "$(git -C "$sm" for-each-ref --count=1 --contains "$sha" refs/remotes/origin)" ] || continue
        echo "push: $sm: gitlink $(git -C "$sm" rev-parse --short "$sha") of $(git log -1 --format='%h %s' "$c")"
        echo "push:   is on no origin branch; publishing it as gitlink/$sha"
        run git -C "$sm" push origin "$sha:refs/heads/gitlink/$sha"
    done
    unset seen
done

echo "push: and-bible ($branch)"
run git push --recurse-submodules=check -u origin "$branch"
