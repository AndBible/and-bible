---
name: worktree-submodules
description: >
  Use when a linked git worktree of and-bible (a Claude Code `isolation: "worktree"` subagent, a reviewer's
  worktree, or a `git worktree add` in a child) needs submodule content: goldens PNGs
  (app/src/test/roborazzi), kotlin-sword sources, or another submodule a diff touches. Initialises them from the
  main clone's module stores in about a second, with no network. Triggers: "goldens not checked out in my
  worktree", "submodule is empty in the worktree", "review the moved goldens", "alimoduuli tyhjä worktreessä".
---

# Submodules in a linked worktree

A new linked worktree has empty submodule directories. Claude Code's worktree isolation also refuses
`git -C <main clone>` and `--git-dir` into the main checkout, so you cannot read the main clone's submodules
from there. Initialise them in your own worktree instead:

```bash
.claude/skills/worktree-submodules/scripts/init-worktree-submodules.sh            # goldens + kotlin-sword
.claude/skills/worktree-submodules/scripts/init-worktree-submodules.sh website/media kdom   # any paths
```

The script clones each submodule from the main clone's module store (`<git-common-dir>/modules/<name>`)
with `--reference`, so objects are shared through alternates, nothing is downloaded, and commits that exist
only locally (a child's goldens commit imported by the orchestrator) are present. It checks out the gitlink of
your worktree's HEAD. Cost: about 1 s and the working tree size (goldens ~35 MB, kotlin-sword ~20 MB).
Tested 2026-12-11, also under Claude Code worktree isolation.

To read a child's submodule commit, initialise first, then `git -C app/src/test/roborazzi show <sha>:<file>`
(or check out the child's gitlink inside the submodule; it is your worktree's copy).

## Rules

- **Never run `git submodule deinit`** in a worktree. Worktrees share `.git/config` with the main clone, and
  `deinit` deletes the main clone's `submodule.<name>.url` entries. Just leave the worktree; removing it
  (`git worktree remove --force`, or Claude Code's cleanup) also removes its module clones.
  If it happened: restore with `git config submodule.<name>.url <url from .gitmodules>` in the main clone.
- `docs/superpowers` (~575 MB checkout, `update = none`) only when you need it.
- The main clone must have the submodule initialised (its store under `.git/modules/<name>`); the script
  says so if not. A plain `git submodule update` in the main clone needs none of this.
