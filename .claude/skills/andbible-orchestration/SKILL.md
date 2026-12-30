---
name: andbible-orchestration
description: >
  Use when orchestrating AndBible work with JailBee child containers from an orchestrator container:
  spawning, briefing, reviewing, merging and cleaning up children, running a round's final gate.
  Extends jailbee-orchestration with AndBible's own rules; load both. Triggers: "orkestroi",
  "orkestroi kontteja", "jaa kontteihin", "jaa tehtävät kontteihin", "lapsikontti", "käynnistä
  lapsikontti", "mergeä lapset", "orchestrate child containers", "spawn a child", "dispatch to
  containers", "merge the children".
---

# Orchestrating AndBible with JailBee children

**REQUIRED BASE SKILL:** jailbee-orchestration. It owns everything generic (grant, spawn, prompts,
runners, inbox loop, watching, done/import, rework mechanics, cleanup). This skill only adds AndBible
rules; never restate the base here. Bug rounds additionally use `fixing-bug-backlog`.

## Role and delegation

- **Reviews run outside your own context:** review every child's `done` before merging with the
  `superpowers:requesting-code-review` skill, dispatching its reviewer subagent with the issue/spec and the diff
  range, not your conclusion. You read the findings and spot-check one.
  **Reviewer model by difficulty** (always pass `model`, never fable): **opus** for code changes with logic,
  concurrency, data/migrations, cross-platform or security impact, large or many-file diffs, and anything where
  a missed defect is costly; **sonnet** for routine, well-specified diffs (docs, text/narration edits,
  mechanical renames, small scoped fixes). When unsure, opus.
  Why: 2026-11-18, the orchestrator reviewed and fixed #4146 inline and spent its context, so reviews moved to
  subagents (opus for every child). 2026-11-19 the maintainer made the model a judgement call: video round 3 ran
  ~35 opus reviews of mostly narration edits.
  A reviewer runs with `isolation: "worktree"`, or its prompt says "read with `git show <sha>:<path>`; never
  `git checkout`/`switch` in this tree". Why: 2026-12-12, a translations reviewer without a worktree checked out
  the child's commit in the orchestrator tree while the batch verify ran.
- **Reviewers that need submodule content** (moved goldens, a kotlin-sword bump): a worktree reviewer cannot read
  the main clone's submodules; tell it to load the `worktree-submodules` skill and run its script first (1 s, no
  network, local-only child commits included). Never let anyone `git submodule deinit` in a worktree (it
  deletes the main clone's submodule URLs). Why: 2026-12-11, two goldens reviews could not see the PNGs.
- **CloudSync changes get the most careful review** (`sharedLogic/.../cloudsync/`, sync adapters, join/merge,
  patch numbering, watermarks): always opus, prompted to hunt data-loss paths (missed or re-applied patches,
  overwritten files, cross-version devices sharing one sync folder, crash between writes, clock skew), and a
  **second independent opus review** of the whole unmerged branch with a different focus (adapter semantics
  WebDAV/NextCloud/Drive, concurrency, whether tests go red without the fix). Before the round's final gate, one more
  opus review of everything the round merged under `cloudsync/` together (`git diff <BASE>..HEAD -- <paths>`): the
  pieces interact. Why: 2026-12-11 (maintainer): "sync on erityisen tärkeä mennä oikein"; in that round each sync
  review still found an Important data-loss path (#4294, #4298).
  Judging findings: sync robustness and test coverage are worth the extra rounds, since a sync bug can mean lost user
  data and is hard to repair later. But ask each reviewer to rate how likely the timeline is in real use (which
  adapters, which user actions, how often); fix data-loss paths that real usage can reach, and file the far-fetched ones
  as issues instead of spending a child on them. Real sync data-loss reports have been rare over the years.
  (maintainer, 2026-12-11)
- **Video children: review before the final render.** A video child asks for review after TTS and preview frames
  ("ready for review" with the diff range and preview still paths); dispatch the reviewer then, on the diff, narration,
  claims and previews. Answer with the findings or "render". The child's `done` after the render only needs the
  mechanical checks (guard, `flashes`, review page, a sonnet look at clip cuts and outro); a clean one is merged
  without a second full review (`making-videos`, "Review before the final render"). Brief new video children this
  way. Why: 2026-11-21 (maintainer): reviewing rendered videos cost a second multi-hour render per finding.
- **Review fixes never run in your tree**, not even ones found while resolving a conflicted merge: resolve
  only the conflict in the merge commit, then fix with a fork / worktree subagent (`isolation: "worktree"`,
  no runs needed) or a `fork` child (tests or builds needed). Only tiny one-line edits stay inline.
  Why: 2026-11-13, #4070: a coder subagent kept the tree dirty for its whole run, so the maintainer could
  not merge another branch into it.
- **Keep the orchestrator tree clean** at all times: the maintainer merges other containers' branches into
  it whenever they like.
- **Parallel work next to a running batch:** when asked what can run alongside, offer items whose
  *implementation* can start now (no spec-only items). File overlap is a managed risk, not a veto: name the
  overlapping files and mitigations (move-only commits, smallest unit, second merger resolves) and run it.
  Why: 2026-10-15/16, "maximise work in progress".

## Spawning

- **Briefs are short:** every implementation brief starts with "Load the `andbible-child` skill." and keeps to
  Task / Context / Acceptance (+ runner/egress specifics, the `.local/<topic>/` folder). The skill carries process,
  the child gate tier, commit, evidence, cleanup and `done`-report rules; do not repeat them in briefs.
- **Start from your HEAD:** a `fork` (default), or `--ref <HEAD sha>` (or the commit to rework). Never a
  bare `--new`: it branches from origin's default `current-stable` (classic tree, no shared modules).
  Why: 2026-11-14, three children started on `current-stable`. A child reporting a classic tree gets
  `update --ref <sha>` (have it `git -C docs/superpowers clean -fd` first if a stale untracked tree blocks).
- **Issue work:** a child whose task is a GitHub issue (any kind: bug, feature, docs, video) gets its issue
  assigned and set In progress in the same turn as the spawn (issue-management Flow 4, step 1).
- **Commits outside HEAD** (local branches, other imports): send with spawn/update `--ref`; submodule
  commits do not travel that way, so put a `git bundle` in `.local/` for the child to fetch.
- **Runner:** what the maintainer says at the start of the session (it changes with quota); otherwise omit
  it and let the grant default decide. No standing per-difficulty table; runner notes from earlier sessions
  do not carry over. If `jailbee inbox runners` shows the default as "unknown", ask. Never fable.
- **Egress:** spawn strict; list the hosts the task needs and grant the least (`--egress HOST --for` before
  `--loose`). Never add one-off hosts to `.jailbee/config.yaml` (it holds only what the project always
  needs, and editing it here does not reach children). A step you cannot run for a blocked host goes to a
  short child with the right, not to the maintainer.
- **Evidence folder:** `.local/` is one host directory shared by all containers and survives a child's
  destroy. Name the exact `.local/<topic>/` folder for screenshots, logs and fixtures and ask for the paths
  in `done`; never the child's `/tmp` or scratchpad. `ls` before calling a destroyed child's files lost.
- **Holds on shared resources** (Mac lock: `ios-mac`; the Windows VM needs none, free like the emulator): keep a list; when the
  holder is merged, done or destroyed, message every waiting child "hold released".

## Tracking

- **The orchestrator owns every workstream in progress in its container**, not just the latest one:
  a session that orchestrates widgets and add-on collections drives both to their final gates.
- **Keep one tracking board per orchestrator container:** `docs/superpowers/status/<date>-<container>-orchestration.md`.
  It lists:
  - each workstream with its spec and plan paths and its waves;
  - each child: its name, runner/model, tasks, base sha, state (planned / running / done / reviewing / merged /
    destroyed), merge sha and gate result;
  - Mac holds, parked decisions (or a link to the decisions file), and the next action.
- **Update it at every spawn, `done`, review verdict, merge and gate,** and commit it in the submodule with a
  gitlink bump. It is the state that survives compaction and session restarts. After a compaction, re-read it
  before acting, and check it against `jailbee inbox status` and git.
  Why: 2026-11-20, the maintainer asked one session to orchestrate two workstreams across a compaction.

## Watching

- **Quiet notes:** read child notes and routine statuses silently; tell the maintainer only questions,
  blockers, scope changes, parked decisions and `done` results.
- **A dead agent is dead by default** (`blocked`, `inbox status` shows `dead`): handle it as the base skill
  says. Only when the maintainer has said they resumed the child by hand is it alive but unsupervised:
  then do not `restart --agent-only` (a second agent would start); judge it by messages and commits.
  A pane tail with a fresh prompt is a reason to ask, not proof. Why: 2026-11-03, #3932/#3933.

## Decisions

- A product decision a child or review raises never stops the run. Take the recommended default, record it
  in the round's decisions file (`docs/superpowers/status/...-decisions.md` or the batch `decisions.md`)
  marked "default taken, pending maintainer", let the child build it so it is easy to change (no safe
  default: keep the import unmerged or preserved as a local branch), carry on.
  Why: 2026-10-28..11-07, questions asked while the maintainer was away stalled children.
- Mention the number of parked decisions in progress replies (one line); present them as a numbered
  plain-text list with options and a recommendation when asked or when the work is done. No forms unless
  the maintainer explicitly asks for one.
- Only a blocker that makes the whole run pointless justifies an immediate message.
- A live brainstorm with the maintainer has priority: no new spawns, merges or gates in between; children
  keep running and their reports wait for the next stopping point.

## Notifications

- Send `PushNotification` (reaches the maintainer's phone when Remote Control is on) whenever something
  waits for them: a question only they can answer, a Google challenge, a blocker, a `done` to merge or
  review, a newly parked product decision. Always notify when the session's work is finished (round merged,
  final gate run, publish and host reminders ready). One short line naming what is waiting; no routine
  progress.
- Notifying does not make orchestration blocking: questions stay plain text, the inbox monitor keeps delivering
  and other children keep moving.
- **Questions are plain text while orchestrating**, never a blocking dialog: child messages, merges and spawns
  must not wait behind one. Ask numbered, self-contained questions and send a `PushNotification`; act on the
  maintainer's explicit plain-text answer. A confirmation that a rule requires (e.g. every osTicket write) is still
  required: show the exact actions and texts in plain text, then wait for that specific yes before running it, while everything else keeps moving.
- **Ask each question once.** Never print an open `❓ **Q<n>**` block again, not in a status summary, a reminder or the
  first reply after a compaction, unless the maintainer asks for a repeat. Refer to it by number only ("Q105 and Q107 are
  still open"). Keep the full text and options of open questions on the board, so that nothing is lost. A question whose
  content changed gets a follow-up number (`Q105.1`). Why: 2026-12-30, JailBee's UI collects every printed question block,
  so repeated ones came back to the maintainer, and were answered, two or three times.

## Rework

- Rework after a kept child's `done` on a long task goes to a **fresh session**: `restart --agent-only`
  **without** `--resume`, with a self-contained brief (what was built, where the plan/spec/notes are, what
  to change, acceptance). `--resume last` only for short follow-ups where the conversation is the context
  (an answer to its open question, a mid-task continuation). Why: 2026-11-13, a resumed long context cost
  more per turn and got compacted.
- A fix that is wrong or misses the root cause: do not merge; spawn a new child (fresh fork, branch such as
  `fix/issue-<n>-2`) with the review findings in its brief.
- **Inbox delivery is JailBee's job** (since JailBee 1.8.9, 2026-11-19): interactive Claude Code children get the
  managed inbox monitor (`jailbee inbox follow`), which survives messages and restarts. Do not tell a child to
  re-arm a waiter or start one: a second waiter next to the monitor is wrong. Only a headless or non-Claude child
  uses the fallback `jailbee inbox wait`. A child that does not answer: check `jailbee inbox status` first.
- **Mark every handled inbox item read** (`jailbee inbox read <id>`; success statuses in bulk with
  `jailbee inbox read --ok-statuses`). A monitor event or `inbox ls` does not mark anything read, and the
  orchestrator's own `inbox follow` re-announces every unread item when it starts: after a Claude restart, stale
  questions and notes come back as if new. Why: 2026-11-22, two day-old messages (already handled, children
  merged) re-surfaced after a restart.
- **A hung child:** first try `restart --agent-only --resume last` (keeps its slot, no queue). Only when the
  broker refuses (non-waiter background processes) `stop` and do an ordinary `restart`; that queues for a slot.
- **Every restart prompt after a `stop` (or any container restart) says so explicitly:** "The container was
  restarted: every background process is gone, including any render/build. Check with `pgrep -fa` and your logs
  which runs are unfinished, kill leftovers, and re-run what is missing as background commands that exit with the
  work." A resumed session remembers its old jobs as running, so without this it does not notice dead or duplicate
  runs. Why: 2026-11-19, video round 3: ep20 had two stale `render.py` processes hanging at 0 % CPU.

## Merging

- Merge only after your independent review (`superpowers:requesting-code-review`, reviewer model by difficulty, see Role and delegation); a review the
  child ran itself does not replace it.
- **A UI change waits for the maintainer's look at its screenshots before the merge.** This holds for every visible
  change (new UI, layout, dialog, theme, icon, visible text). Finish everything else first: the review, its fixes and
  the child gate. Then show the screenshots (before/after, light and dark, monochrome when colours are involved, small
  phone and wide window when the layout depends on size) with file links and a numbered question, and send a
  notification. Hold only that merge: keep the import on a local branch (`git branch hold/issue-<n> <imported_ref>`),
  list it on the board, and let all other children, reviews and merges go on. Spawn briefs for UI work name the
  screenshot folder `.local/<topic>/`. Why: maintainer, 2026-12-29 (#4408).
- `git merge --no-ff` with a message naming the child and the issue:
  `Merge <branch> (child <short>): <what> (#<n>)`.
- **Submodule gitlink trap:** after a conflicted merge stage only the conflicted paths. `git add <submodule>`
  records the submodule worktree's *current* (old) HEAD and silently reverts the child's bump. Compare
  `git ls-tree HEAD <sub>` with `git ls-tree MERGE_HEAD <sub>` before committing, then
  `git submodule update --checkout <sub>`. Why: 2026-10-30, desktop D2b dropped a jsword bump.
- **Submodule conflicts** (`docs/superpowers`, goldens): resolve inside the submodule (merge or cherry-pick
  the child's submodule commits there, commit), then stage the resulting gitlink explicitly and confirm it
  with `git ls-tree`.
- **No rebase or amend in submodules** (you, children, subagents): a submodule commit that any gitlink names is
  joined by `git merge` only. Before merging a child, check every gitlink its range records is still in the
  child's submodule history, while the child still exists:
  `for c in $(git rev-list HEAD..<child-branch>); do git ls-tree $c <sub>; done | awk '$1=="160000"{print $3}' | sort -u | while read s; do git -C <sub> cat-file -e "$s^{commit}" 2>/dev/null || echo "missing $s"; done`.
  A miss: ask the child to merge the old commit back. Why: 2026-11-28, interview-v2 rebased five `website/video`
  commits after bumping two; the dangling gitlinks surfaced only at the host's `make push`.
- **Close the loop in the same turn as the merge** (issue-management Flow 4 owns the steps): for every issue the
  child's `done` lists under "Issues" as fixed, and every issue the merged range names
  (`git log --format=%B HEAD^1..HEAD | grep -oE '#[0-9]+' | sort -u`; #4149's commits said `#4149:`, not `Fixes`), stage the closing comment + close
  (`Refs` only: a comment if useful, stays open) and publish it when the grant allows. This holds for every round,
  not only bug rounds, and for issues fixed by your own commits. Why: 2026-11-20, #4149 merged on 2026-11-18 in a
  non-bug round stayed open and unassigned for a day.
- A green merge can still break tests (removed APIs, unrun test classes): checklist in
  `.claude/skills/ios-mac/references/runtime-traps.md` ("Merging parallel iOS stream branches").

## After each merge: disk hygiene

1. `du -sh .local/*` and `df -h .local`.
2. Delete the merged child's leftovers in `.local/`.
3. Under 50 GB free (maintainer, 2026-11-21: the host disk is large, so a percentage is misleading; they watch
   it too): ask the maintainer, naming candidates and sizes, before deleting anything another live
   container may use. Never delete another live container's files (`.local/mac/<c>`,
   `.local/windows-vm/runs/<c>`) without asking.
4. Other containers' trees on the remote Mac go only via `mac-remote.sh prune ... --yes` with names the
   maintainer gave (dry run first).

## Final gate

Gates are tiered (`docs/superpowers/CLAUDE.md`, "Gate selection"): children run only the short child gate, so the
**batch gate is yours** and is the only place the full `:app` suite runs. Brief children with the child tier, not
"full verify". Run the batch gate once at HEAD after the last merge, **in parallel**:

- Start `:app:verifyRoborazziStandardGoogleplayDebug` (30-50 min, the long pole) first, in this container.
- Run the light non-Gradle steps (Vue `test:ci`/`lint`/`type-check`, `make site site-check`) here at the
  same time.
- Never run a second Gradle build in this checkout while verify runs (same build dirs and locks). Give the
  other Gradle steps (`assembleStandardGithubDebug`, `compileStandardGoogleplayDebugAndroidTestKotlin`, the changed
  shared `jvmTest`s + iOS compiles, desktop tests) to a light child: a `fork` of HEAD with `--autostart-profile none`,
  a bounded command and "report the result, change nothing". The host's cores are shared, so do this when the load
  allows.
- A red only the full run shows: bisect it to the merged child (revert-test or `--tests` the suspects), fix in a new
  child, rerun the batch gate.

## Finishing

- The maintainer usually merges their own branches without a PR: report the branch, HEAD and what to push
  (including `docs/superpowers` / goldens submodule commits) instead of staging `jailbee pr source`, unless
  asked (docs/superpowers/CLAUDE.md, Working with the user).
- Before reporting the session finished: every issue the session's merges fix is closed, its close is staged
  and listed under host actions, or its close is held with a staged comment and listed under held closes (issue-management
  Flow 4, step 3) (`git log --format=%B <session BASE>..HEAD | grep -oE '#[0-9]+' | sort -u`,
  then `gh issue view <n> --json state`).
- Notify (see above), then clean up: no emulator, no idle own Gradle daemons, own `.local/` scratch removed.
