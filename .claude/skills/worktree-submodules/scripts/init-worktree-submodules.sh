#!/usr/bin/env bash
# Initialise submodules in a linked git worktree from the main clone's module stores:
# no network, local-only commits included, objects shared through alternates.
# Usage (inside the worktree): init-worktree-submodules.sh [path ...]   (default: app/src/test/roborazzi kotlin-sword)
set -euo pipefail
top=$(git rev-parse --show-toplevel)
common=$(git rev-parse --path-format=absolute --git-common-dir)
cd "$top"
[ "$(git rev-parse --path-format=absolute --git-dir)" != "$common" ] || { echo "not a linked worktree: use plain 'git submodule update' in the main clone" >&2; exit 2; }
paths=("$@"); [ ${#paths[@]} -gt 0 ] || paths=(app/src/test/roborazzi kotlin-sword)
for p in "${paths[@]}"; do
  name=$(git config -f .gitmodules --get-regexp '^submodule\..*\.path$' | awk -v p="$p" '$2==p {sub(/^submodule\./,"",$1); sub(/\.path$/,"",$1); print $1}')
  [ -n "$name" ] || { echo "no submodule at $p" >&2; exit 2; }
  url=$(git config -f .gitmodules "submodule.$name.url")
  store="$common/modules/$name"
  [ -d "$store" ] || { echo "main clone has no module store for $p ($store): initialise it there first" >&2; exit 2; }
  git -c protocol.file.allow=always -c "url.$store.insteadOf=$url" \
    submodule update --init --checkout --reference "$store" -- "$p"
done
