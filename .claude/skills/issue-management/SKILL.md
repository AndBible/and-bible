---
name: issue-management
description: Use for AndBible issue and project-board work — creating, commenting on or closing an issue, triaging new issues or PRs, closing or relabelling issues, enriching an issue description, choosing what to work on next, moving board items, sponsorship labels, or checking the tracker for drift. Triggers: "triage issues", "käy läpi uudet tiketit", "mitä seuraavaksi", "päivitä board", "rikasta tiketti", "sulje duplikaatit", "issue triage", "pick next work", "board drift".
---

# AndBible issue and board management

## Two write routes: pick the right one first

- **Routine issue work → the JailBee issue outbox.** Creating an issue (a follow-up, a bug found
  while working, an osTicket report), commenting, editing a title or body, adding or removing labels,
  closing or reopening: stage it with the `jailbee issue create|comment|edit|labels|assign|state`
  commands (skill `jailbee-issue-management`; `--batch NAME` + `jailbee outbox submit NAME --kind issue`
  for several related actions). Never write `~/.jailbee/issue-outbox/` files by hand. Staging does
  not publish. If `jailbee inbox grant` shows `publish issues` covering the actions, publish them
  yourself right after staging, as `jailbee-issue-management` ("Orchestrator publication") says;
  otherwise the maintainer runs `jb issue apply` on the host.
  No submodule commit is involved. This is the default for everything in day-to-day work.
  **Load the `jailbee-issue-management` skill before any outbox write**: it is the reference for
  what the outbox can do (including image attachments on comments and new issues); this skill does
  not repeat it. Why: 2026-11-20, the orchestrator worked from memory and wrongly said GitHub images
  needed a manual browser upload.
- **Large triage runs → the triage batch toolchain** (`docs/superpowers/tools/triage/`,
  `triage/batches/`, `apply.py`, below). It exists for whole-area or whole-tracker passes that also
  change the project board, the label taxonomy or many items at once. **It is currently out of
  use (maintainer, 2026-11-02):** use it only when the maintainer explicitly asks for a triage run.
  Never stage a batch for a few issue creates or comments.
- **Board fields (Status, Priority, Size) → the same outbox** (since 2026-11-12). The board is org
  project `AndBible/11` (`target_project` in `docs/superpowers/triage/board-migration.yaml`).
  - Read: `gh project item-list 11 --owner AndBible --limit 2000 --format json` (items carry
    `status`, `priority`, `size`, `labels`, `content.number`); field options:
    `gh project field-list 11 --owner AndBible --format json`.
    Check the container token if the list comes back empty: it needs organization Projects read access
    (`gh api -i /user | grep -i token-expiration`; `GH_TOKEN` is fixed at container start, so a running container keeps its
    token). Fallback without that scope (`item-list` returns 0 items, GraphQL `projectV2` is null): the board is public, so read a
    view's items from its page, `curl -s -o proj.html https://github.com/orgs/AndBible/projects/11/views/4` (4 = Triage inbox;
    1 Priorities, 2 Quick wins, 3 Work, 5 PRs, 6 Sponsor me!). The HTML embeds JSON in `<script id="...">` tags (html-unescape
    first): `memex-views` (view numbers, names, filters), `memex-columns-data` (field option ids to names),
    `memex-paginated-items-data` (`nodes[].memexProjectColumnValues`; Title value has `number`, `title.raw`; `contentType`
    Issue/PullRequest; check `pageInfo.hasNextPage`). Read-only.
  - Write: `jailbee issue project <n> --project AndBible/11 --set Status=Backlog --set Priority=P2
    --set Size=S [--batch NAME]` (`--clear FIELD`, `--add`, `--remove` also exist). Values are the
    exact option names (`Status=Next up`, `Status=In progress`, `Priority=P0 Blocker`, `Priority=Someday`).
  - Publish like other issue actions when `jailbee inbox grant` lists `publish projects: andbible/11`.
  - Each `--set` is one action and each stage does a host read (slow: run a long list in the
    background).
  - Automation adds new issues as Needs triage and moves closed ones to Done; do not set Done by hand.
  - **Every issue you create gets its board fields** (maintainer, 2026-11-14): the automation only puts it in
    Needs triage with no Priority or Size. Publish the create first; once the issue has its number (the
    automation has added it to the board by then), stage and publish `jailbee issue project <n> --project
    AndBible/11 --set Status=<Backlog|Next up|In progress> --set Priority=<P0 Blocker|P1|P2|P3|Someday>
    --set Size=<S|M|L>`. Do not stage `--add` or `--set` on an `@REF` in the create's own batch: the
    automation adds the item between staging and publishing, so the actions' "not on the board" expectation
    fails (2026-11-14). Status: Backlog for follow-ups and found bugs, Next up / In progress only for work
    that is scheduled or already started. Leave an issue in Needs triage only when the maintainer has to
    judge it; say so in the report.

The tracker rules apply on both routes: labels from `docs/superpowers/triage/taxonomy.yaml`, one `Type:` and
one `Area:` label, short specific English text, no hour estimates, close an issue as soon as its fix is merged
(Flow 4 below), and the osTicket reply rules. On the outbox route, end comments **and the body of every issue
you create** with a short marker line naming the process that wrote it (for example `_— bug-fix round, Nov 2026_`,
`_— video round 4, Nov 2026_`, `_— orchestrator videot-2, Nov 2026_`) instead of the triage-run marker, so the
maintainer can tell session-written issues and comments from their own (maintainer, 2026-11-21). This holds for
every route that files issues: bug rounds, video and docs rounds (app bugs a child reports), orchestrators relaying
a child's report, and your own session.

## osTicket replies

Support tickets are answered with `ostickethelper` (rules in the maintainer's global instructions:
read-only freely, every write confirmed, all replies of a session in one `batch` file, dry-run first).

- **No greeting at the start and no signature at the end** ("Hello," / "God bless, AndBible team"
  etc.): osTicket adds both automatically (maintainer, 2026-11-07).
- Reply in the reporter's language (the ticket's own language).
- **Never promise that the maintainer will contact a third party** (CrossWire, a module publisher, a
  translator) on the user's behalf. Tell the user where and how to report it themselves (maintainer,
  2026-11-23).
- Link the GitHub issue that tracks or fixed the report; say "fixed on our development branch, will
  be in an upcoming version" for fixes that are not released yet.
- **A new bug reported in a ticket gets its GitHub issue first**, then the reply links it ("which you
  can follow here: <url>"), so the reporter can follow the real bug ticket (maintainer, 2026-11-10).
  Publish the issue before showing the batch for approval (it needs the number); do not reply "we
  have logged this as a bug" without the link.
- An old app version: name the version and ask the user to update.
- Never suggest clearing app data or reinstalling without warning that it deletes personal data.

# Triage runs (batch toolchain, currently out of use)

Maintainer-only: if `docs/superpowers/tools/triage/` does not exist, stop and say so.

The tracker is `AndBible/and-bible`; the board is the triage org project named by `target_project` in
`docs/superpowers/triage/board-migration.yaml`; #5 ("Tuomas' project board") is the
read-only archive, closed after the new board is verified and configured. Design:
`docs/superpowers/specs/2026-10-10-issue-triage-and-project-board-design.md`. Tools:
`docs/superpowers/tools/triage/` (operation reference: `batch_schema.md`). Data: `docs/superpowers/triage/`.

## Hard rules

- The container never writes to GitHub. In a triage run every change is a batch file under `triage/batches/`, committed for the maintainer to review and apply on the host. The host dry-runs with `python3 docs/superpowers/tools/triage/apply.py docs/superpowers/triage/batches/<file>.json` (several files run in order; `--apply` stops at the first batch with skipped or failed ops), then may apply with the same command plus `--apply`, then commits `triage/applied/` and pulls it back. These commands do not authorize running them in the container.
- Never write hour estimates. Suggest `Sponsor me!` + `Estimate needed`; the maintainer estimates.
- Priority lives only on the board (Priority field). Never add `Prio:` labels.
- Labels must be in `triage/taxonomy.yaml`. Never delete a label named by any file under `.github/`.
- GitHub text is English, short and specific; comments end with `_— issue triage, Oct 2026_` as the final line.
- Never write to project #5 (validation refuses it). Board batches name their `project`.
- The board export needs the Projects permission. If the container token lacks it, ask the maintainer to run `python3 docs/superpowers/tools/triage/github.py board-export --project <target_project> > docs/superpowers/triage/snapshot/board.json` on the host.

For the initial new-board migration, follow Part 2 O2/O5/O6 of the implementation runbook:
`stage.py board-migration --out batches/002-new-board.json`, then verify the host-applied
batch against a fresh target export with `stage.py board-verify --batch batches/002-new-board.json`.
The maintainer sets `target_project` before staging; never guess the project number.

## Board model

Status (workflow): Needs triage → Backlog → Next up → In progress → In review → Done; Waiting.
Priority: P0 Blocker, P1, P2, P3, Someday. Size: S, M, L. Views: Priorities, Quick wins, Work,
Triage inbox, PRs, Sponsor me. Automation adds new items as Needs triage and closes to Done.

## Verdicts

Issues: done / duplicate / obsolete / wontfix / stale-info (close with a comment) ·
keep / candidate (labels + Priority; candidates also require P1 or P2, Size, and enrichment).
PRs: reimplement (close with thanks; idea goes to an issue) · reject · review (stays open, In review;
the maintainer's own PRs land here) · stale-draft.
External PRs target `develop` (protected, the shared development branch), never `ios` (the maintainer's
work branch) or `current-stable`; ask a PR with another base to retarget (CONTRIBUTING.md, "Contributing code").
Why: 2026-11-20, maintainer.
Decision file format: see "Decision file format" in
`docs/superpowers/plans/2026-10-10-issue-triage-and-project-board.md`, Task 8. Brand-new issues (not
from an existing issue or PR) and comment-only notes on open issues go in the optional top-level
`new_issues:` and `comments:` lists (format in the `decision_ops` docstring of `tools/triage/stage.py`;
worked example `triage/decisions/open-work-2026-11-06.yaml`). New issues are auto-added to the board by
project automation; `apply.py` treats that as a satisfied `board.add` and still sets the fields.

## Flows

### 1. Inbox triage (new issues and PRs)

**Routine inbox (default):** list board items with Status `Needs triage` (`gh project item-list`, above),
read each with `gh issue view <n> --json ...,comments`, check the code on the current dev branch for
"already done", show the maintainer a Finnish table (one sentence per item, verdict, Status/Priority/Size)
and ask only the judgement calls (duplicates, wontfix, uncertain priority). Then stage the issue actions
(comments, closes, labels) and the board fields through the outbox and publish them. Worked example:
2026-11-12 inbox (18 items, `001-triage-nov12-issues` + `triage-nov12-board`).

**Batch toolchain variant** (only when the maintainer asks for a triage run):
1. `cd docs/superpowers/tools/triage && uv run --no-project --with pyyaml python fetch.py snapshot`; get a fresh `board.json` (see Hard rules).
2. Items with Status Needs triage are the inbox. Read issues from `snapshot/issues/<n>.md` and
   PRs from `snapshot/prs/<n>.md`; check `closed-index.tsv` and same-area open items for
   duplicates. Check the code for "already done".
3. Write `triage/decisions/inbox-<date>.yaml`, run `report.py`, and show the maintainer the
   report (Finnish summary, English report). Apply their overrides.
4. `stage.py decisions decisions/inbox-<date>.yaml --out batches/NNN-inbox-<date>.json`. Commit the
   submodule and the gitlink bump. Give the maintainer the host commands.

### 2. Enrich an issue

Write `triage/enrich/<n>-body.md`: Summary / Current behavior (bugs: Steps to reproduce, Expected,
Actual) / Proposed change (code pointers, Compose vs legacy view) / Open questions / Related, then
`<details><summary>Original description by @author</summary>` + the complete original body verbatim +
`</details>`. Preserve every original character in order; never paraphrase, omit, or normalize it. Add a short notification `comment`. `stage.py` refuses an enrichment that drops the original or exceeds 65536 chars.

### 3. Pick next work

From the Priorities and Quick wins views (P1–P2, Size S first, demand from `index.tsv`), propose
2–5 items as numbered questions. Move the chosen ones to Next up (`jailbee issue project <n> --set
"Status=Next up"`), and to In progress when work starts. Each picked item then
starts its own superpowers chain: brainstorming → spec/plan → SDD, with the issue as input.

Start work on each picked item as Flow 4 says (assign + In progress).

### 4. Close the loop (owner section: every route that works on an issue)

Applies to **every** route that works on or fixes an issue: bug rounds, SDD plan runs, feature and docs/website
children, video or other plan rounds, the maintainer's own sessions (also Codex ones), and work that fixes an
issue as a side effect. Other skills point here instead of repeating it.

1. **Work starts → assign + In progress** (maintainer, 2026-11-12). The moment an issue is taken into work (a
   child spawned for it, an SDD run or your own fix started), in the same turn, not at merge time:
   `jailbee issue assign <n> --me` and `jailbee issue project <n> --project AndBible/11 --set "Status=In progress"`
   (several: one `--batch NAME` + `jailbee outbox submit NAME --kind issue`). `Status=In review` only while it
   waits in an open PR.
2. **Commits name the issue.** First line `Fixes #NNN (short description)` for a full fix, `Refs #NNN (...)` for
   partial work or follow-ups. A child lists the issues its commits fix in its `done` report (`andbible-child`).
3. **Fix merged → comment + close.** Close an issue as soon as its fix is merged into a development branch (the
   branch the orchestrator merges into, the `ios`/`develop` lines), even if it is not yet in `current-stable`, the
   default branch, or a release (maintainer, 2026-10-31). Whoever merges does it in the same turn as the merge:
   the orchestrator for a child's merge; a session working on its own branch (maintainer's session, SDD run) when
   the fix is committed and its gate is green, at the latest when it reports the work finished. Stage
   `jailbee issue comment <n> --body-file <file>` and `jailbee issue state <n> closed --reason completed`. The
   comment says what the user sees now and that it is fixed on the development branch and will be in an upcoming
   version; it ends with a context marker line (e.g. `_— bug-fix round, Nov 2026_`). Partial work (`Refs`) gets
   a comment if useful and stays open.
   **Holding a close is a decision, never a silence.** If a merged fix should stay open (e.g. not yet checked on
   the platform the bug was seen on), stage a comment in the same turn ("fixed on the development branch; stays
   open until checked on <platform>") and list the issue under the board's / report's held closes, so the next
   session sees why it is open. Why: 2026-12-06, #4285 and #4286 merged with "unverified on Mac" and stayed open
   without a word, while #4287 from the same merge was closed; the next bug round found them as "fixed but open".
   **A visible change (UI, theme, dialog, widget, layout) gets its screenshots in that comment**, before/after pairs
   when available, as image attachments (`jailbee outbox stage issue proposal.json` with an `attachments` map; see
   `jailbee-issue-management`, "Image evidence"). Check the images for private data first (addresses, label names).
   Also post them when asking the maintainer to judge a visual result. Why: maintainer, 2026-11-21 (#4181): the
   reporter sees what changed without installing a build.
4. **Publish** right after staging when `jailbee inbox grant` shows `publish issues` (and `publish projects:
   andbible/11` for Status) covering the actions; otherwise list the staged batch under the host actions of your
   report (`jb issue apply <container>`). A child never stages: it names the issues in `done`.
5. Work only in an open PR stays open (Status In review) until merged. Closing moves the board item to Done
   automatically; never set Done by hand.

`Fixes #NNN` alone closes nothing here: GitHub auto-closes only when the commit reaches the default branch
`current-stable`, and the work lands on `ios`/`develop` weeks or months earlier.
Why: 2026-11-20, #4080 (`d3964e43aa` "Fixes #4080", merged 2026-11-17 in a maintainer's Codex session) and #4149
(child merge `7ef2025c0e`, 2026-11-18) stayed open and unassigned until the maintainer noticed on 2026-11-19: the
close rule lived only in this skill and the bug-round skill, so merges outside bug rounds never ran it.

### 5. Drift check

Re-fetch the snapshot and board. Report: open items missing from the board, open items without
Priority, closed items whose Status is not Done, labels outside the taxonomy, new issues that
duplicate older ones, and open issues that a `Fixes #NNN` commit on the development line names
(`git log origin/ios --since=<last check> --grep='Fixes #'`; close them per Flow 4). Stage fixes as a batch.

## Operational cautions

- A journal is a completion log, not an exactly-once transaction. If a remote write may have succeeded but its journal entry is missing, stop and manually inspect the live GitHub state before any retry; blind reruns can duplicate comments or issues. Use one host operator and preserve reviewed batches.
- Candidate enrichment must include Priority P1 or P2 and Size as well as the enriched body; do not mark a candidate ready if any are missing.


## Staging safety contracts

- Taxonomy deletion checks complete live label membership immediately before the
  host write. Merge sources must be empty after transfer; retired labels must match
  the reviewed snapshotted members. Added open/closed issue or PR associations
  block deletion and require restaging. Legacy deletion defaults to empty members.
- Decision staging validates the actual exported board SINGLE_SELECT fields and
  option names, including unchanged requested values. Desired migration YAML is
  not evidence the new-board migration has happened. Missing/incompatible exports
  refuse staging before any content batch is emitted.
- `reimplement` must hand off to an enriched P1/P2 candidate with size. `carry_to`
  requires that target's candidate decision in the same batch, containing the
  source PR URL; new_issue requires that URL and the verbatim PR description in
  its original-description details block. PR closure depends on completion of
  target enrichment and board setup, not just issue creation. No already-candidate
  shortcut is implemented. Reconcile partial new-issue creation after board failure.

## Calibration notes (O7, area sync-backup, 2026-10-16)

Learned from the calibration area: 43 items, maintainer-reviewed. Decision file:
`docs/superpowers/triage/decisions/sync-backup.yaml`. It is the worked example; read it before
drafting an area.

### Policies the maintainer set

- **Age policy for bugs.** If a bug has had no new report or comment for **12 months**, close it as
  `stale-info` with a friendly "please reopen or comment if it still happens with a current version"
  comment. Do not investigate it further. Support tickets (osTicket) about a known bug are noted on
  its GitHub issue, so the latest comment date is the latest report.
  **Exception:** if you verified in the dev code that the defect is still there *and* the fix is
  Size S, keep it at **P3** (not P1/P2). Examples: #3039 zip duplicate entry (last report 2024-03),
  #2518 global `lastForceSyncAll`. The age policy is for **user-reported** bugs only. The
  maintainer's own technical notes (no user report; for example #3392 Nextcloud error handling) and
  feature or improvement requests are judged on value.
- **Prefill the age policy before drafting an area:**
  `cd docs/superpowers/tools/triage && uv run --no-project --with pyyaml python prefill.py <area>`.
  - It appends a `stale-info` decision with the standard comment ("last reported in <Month YYYY> ...")
    for every user-reported bug of the area with no report or comment for 12 months.
  - It prints the maintainer notes (left for judgement) and the recent bugs.
  - Existing decisions are kept verbatim, and a rerun adds nothing.
  - Then read only the prefilled items quickly. Override one only for the exception (verified in dev +
    Size S -> keep P3) or when it duplicates a newer issue. Spend the real reading time on the recent
    bugs, the maintainer notes and the feature requests.
- **Judge against `dev`, not `current-stable`.** The Compose port on dev changed a lot of code and
  probably fixed old problems. Little bug-fixing goes into current-stable any more; a Compose beta
  from dev is next. Verify every "still there" and "done" claim in dev. Phrase comments for the
  current or upcoming version, never "fixed in stable".
- **Implemented but unreleased** (merged on dev, not yet in `origin/current-stable` or a release) **is
  `done`**: close it with a comment ("implemented on the development branch, will be in the next
  release"). Do not leave it open "until it ships" (maintainer, 2026-10-31; the old In-review-until-
  release rule is retired, e.g. #3837 WebDAV was closed this way). Only work still in an unmerged PR
  stays open with Status In review.
- **Module requests** (new Bible/commentary modules; maintainer, 2026-10-24): close as `wontfix`. The
  comment says AndBible does not create modules, custom repositories and direct MyBible/MySword installs
  exist, and if the contributor has the right to publish and the module is acceptable, a pull request to
  the AndBible module repository (https://github.com/AndBible/data) may be accepted at the maintainer's
  discretion. Do not promise acceptance.
- **Ask only what needs judgement.** In area reviews ask the maintainer only about low-confidence
  verdicts, `wontfix` and merges. Apply medium/high-confidence closes, plain priorities and In review
  marks without asking, and list them in the summary. Keep question batches small (about 1-3
  questions), give each ticket a one-sentence description (never bare numbers), and include only the
  context for that decision.
- The maintainer reviews from a Finnish summary. For each item it gives **what the issue is about**
  in one sentence, then the verdict and why, so nobody needs to open the tickets. Lead with the
  ranking principle (P1/P2/P3/Someday) and end with a "look at these first" list (low/medium
  confidence, wontfix, merges).

### Verdict boundaries, with examples from this area

- `done`: name the commit and the first release tag containing it. Check with
  `git merge-base --is-ancestor <sha> origin/current-stable` and
  `git tag --contains <sha> | grep ^v | sort -V | head -1` (needs `sort -V`: neither the default
  name order nor `--sort=creatordate` gives the earliest version). Examples:
  - #657: restore asks what to restore (`f6f4dd1dd`, 5.0.740), and per-database reset (`d00534fad`,
    5.1.1098).
  - #2634: sync on network restore (`d816a834f`, 5.0.840).
  
  If the fix only partly covers the request (#2097: notes export per StudyPad, not all at once),
  use `confidence: medium` and invite a new issue for the rest.
- `duplicate`: when several issues report the same crash, pick one **target that stays open**
  (usually the one with the clearest trace or the most tickets), enrich it, and close the rest into
  it. #1726, #3138 and #3230 → #3039. A crash with several entry points where most are already
  fixed also becomes a duplicate of the issue for the remaining one: #1899, #3026 and #3159 →
  #3135, because only the welcome-screen restore is still unguarded. Say in the comment which path
  is already fixed.
- `obsolete`: the platform or path is gone. Examples: #2748, where Windows Subsystem for Android is
  discontinued; #1972, a crash upgrading straight from a pre-4.0 database. Point to the alternative
  if there is one.
- `wontfix`: only where the maintainer already said "not on the roadmap", or the idea goes against
  the design. Example: #1931, search indexes in the module backup. Always `confidence: medium` or
  lower, so the maintainer sees it.
- `stale-info`: cannot be reproduced, the reporter has gone quiet or confirmed it works, or the age
  policy applies. Examples: #1822 (reporter confirmed it works), #2076 (not reproducible), #3089
  (age policy).
- `keep` vs `candidate`: `candidate` = P1/P2 **and** worth an enriched body. A recent report
  that is already precise and structured (timbze's #3863 and #3884) stays `keep` P2/S **without**
  rewriting; it still appears in Quick wins through its board fields.
- **Misassigned area:** decide the item anyway and set the right `Area:` label. Example: #940 and
  #2518 are about *window* sync, not cloud sync, so they move to `Area: Windows & workspaces`.

### Labels

- Labels are the full target set: always one `Type:` and one `Area:`.
- Remove `Affects: Alpha` from bugs whose alpha is long released.
- Remove `Waiting for information` when nobody is actually asked anything.
- Remove `Type: Discussion` from a concrete feature request.
- A maintainer note that is really a refactor or deprecation gets `Type: Code improvement`.
  Example: #2301 `fullBackupContent`.
- `Sponsor me!` + `Estimate needed` go only on feature requests that are larger and wanted by
  users. Examples: #3757 preference sync, #3425 sync subscriptions. Never on bugs.

### Good closing comments (quoted)

> Both parts of this are in the app now. Restoring a database backup asks which parts to restore
> (bookmarks, workspaces, reading plans, ...) since 5.0, and Backup & Restore has a per-database
> reset since 5.1.1098, which can reset just the workspaces and windows while keeping bookmarks
> and notes. See https://andbible.org/docs/backup_restore/

> Installing a zip from such a file now shows an error instead of crashing (5.0.874, #3160). The
> remaining crash, restoring a database from the welcome screen when the file cannot be read, is
> tracked in #3135.

These comments are specific: they name the version and what the user can do now. Do not write
the marker line yourself; stage.py appends `_— issue triage, Oct 2026_`.

### A good enriched body

See `docs/superpowers/triage/enrich/3039-body.md`. It merges four issues and seven tickets in the
Summary, gives the failing call chain under Steps to reproduce (honest: "not reproduced locally
yet"), names the exact functions and two likely root causes under Proposed change, notes the
second caller that the fix also protects (document sync), and has one real open question. Other
good ones: `enrich/3135-body.md` (crash with fixed and unfixed entry points) and
`enrich/3079-body.md` (two crash paths, one of them already mitigated).

### Common mistakes caught in calibration

- Claiming `done` without checking the fix is really merged on dev (a commit on an unmerged branch or
  an open PR is not done). Released or not does not matter.
- Getting a function's owner wrong in an enriched body: `determineFileType` is `CommonUtils`, not
  `BackupControl`. Grep every symbol you name.
- Taking the area from the snapshot as a given. Read what the issue is actually about: "sync" can
  mean window sync.
- Closing a crash as fixed because one code path now catches it. Check every entry point; the
  welcome-screen restore had no `try`.
- Spending time investigating an old bug the age policy would close anyway.
- Staging after changing decisions the maintainer has not seen. Any change after a review round
  (new verdicts, new comment texts, priority changes) needs another review round: a table of the
  changes and the new comment texts, then approval, then staging.

### How to check "done" in this codebase

- Code: `app/src/main/java/net/bible/...`. Sync is in `service/cloudsync/` (adapters `googledrive`,
  `nextcloud`, `webdav`; document sync in `documents/`). Backup is
  `android/control/backup/BackupControl.kt` and `service/backup/BackupServiceImpl.kt`. Migrations
  are in `android/database/migrations/`.
- History: `git log -S'<symbol>' --format='%h %ad %s' --date=short -- app/src/main/java | tail -1`
  finds when a symbol was introduced. `git log --grep='#NNN'` finds commits that name the issue
  (fix commits start with `Fixes #NNN`).
- Released or not (only for the comment wording, not for the verdict): `git merge-base
  --is-ancestor <commit> origin/current-stable` and `git tag --contains <commit>`.
- User docs (`website/content/en/docs/*.md`, live at `https://andbible.org/docs/<page>/`) give a
  link for the closing comment. A docs page for a dev-only feature is not live yet.
- Closed issues: grep `snapshot/closed-index.tsv` for the exception or feature name. A crash
  closed as fixed that is reported again is a recurrence: keep it and link the old issues
  (#3204 → #3029, #3075).
