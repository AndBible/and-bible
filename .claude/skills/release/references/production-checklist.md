# Production checklist: 6.0 launch roadmap and first-launch day order

Read this when preparing the first production release (6.0) or when the maintainer asks what is still open before it.
Source of every row: `docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md` §9 (roadmap rows R8-R16,
R11b, R12b). Tick a box only when the "How to verify" column is true; say which evidence you checked.

Owner key: **M** = maintainer action (console, host, decision); **P** = this pipeline or a repo change; **I** = an issue
or spec that owns the work.

## One-time items (before the first promote)

- [ ] **R8 (I, #3983)** 6.0 release notes include the iOS changes: CloudKit to iCloud Drive, the one-time notice, the
  Swift-app features still missing. *Owner: I (#3983, `website/content/en/docs/releases/release_6_0.md`). Blocks: iOS production.
  Verify:* the page lists each change; the text matches `fastlane/metadata/ios/en-US/release_notes.txt` in substance.
- [ ] **R9 (I)** I3 Swift-app freeze check before the replacing release: the Swift app's migrator pin still matches
  the Android schema. *Owner: I (memory `andbible-i3-swift-freeze-check`, #3983). Blocks: iOS production.
  Verify:* the check passes on the release HEAD, recorded in the status entry.
- [ ] **R10 (I, #3946, M)** Real-device checks for the replacing release: TestFlight build over the App Store Swift app,
  Keychain items kept. *Owner: M (physical device). Blocks: iOS production.
  Verify:* the maintainer reports the device result; the status entry names the device and the build.
- [ ] **R11 (M)** App Store Connect one-time web settings: App Privacy answers (not in the API), age rating, categories,
  pricing and availability unchanged. *Owner: M. Blocks: iOS production.
  Verify:* App Store Connect shows each section complete (no "Missing" badge on the app page).
- [ ] **R11b (M)** TestFlight external group exists with the public link (open since 2026-11-10, #3983 comment). Record
  its name for `ASC_BETA_GROUP`; check that "Test Information" (beta description, feedback email) is filled.
  *Owner: M. Blocks: iOS beta promote.*
  Verify: App Store Connect > TestFlight shows an external group named `Public AndBible IOS Beta` with the public link on
  and Test Information filled. `asc.sh beta` is a write (it submits the build), not a check. `ASC_BETA_GROUP` is needed
  only if the group was renamed.
- [ ] **R12 (M)** Play Console one-time: Data safety form re-check for 6.0 (AI providers, Google Drive sync, crash
  reports), content rating, target audience; the open-testing track (`beta`) exists and has testers.
  *Owner: M. Blocks: Android beta and production.*
  Verify: Play Console > Testing > Open testing shows the track with testers. After the first promote,
  `make release-status` lists `beta` for that versionCode.
- [ ] **R12b (M, Q8)** Play **managed publishing** on before the first production promote; off again after the launch.
  *Owner: M. Blocks: first launch.*
  Verify: before `make release-promote TO=production HOLD=1`, the maintainer confirms it is on (the run needs
  `PLAY_MANAGED_PUBLISHING=on`); after the launch, the maintainer confirms it is off.
- [ ] **R13 (M)** Branch merge `ios` into `develop`, then `current-stable`, before the first production release. The
  GitHub release pushes the branch; F-Droid and the website deploy from `current-stable`. *Owner: M (`issue-management`
  and the branch model). Blocks: first production tag.*
  Verify: `git merge-base --is-ancestor <release commit> origin/current-stable` on the host is true.
- [ ] **R14 (M)** F-Droid: fdroiddata `UpdateCheckData` reads `version.properties` (I4 §5.1). *Owner: M in fdroiddata.
  Blocks: F-Droid update.*
  Verify: the fdroiddata merge request is merged; the next `v<versionName>-fdroid` tag builds there.
- [ ] **R15 (I, #3007)** Secondary stores (Samsung, Huawei, Amazon, Accrescent): manual, outside the pipeline. The
  Accrescent artifact is `make accrescent`. *Owner: I (#3007). Blocks: nothing in 6.0.*
  Verify: each store's listing either updated by hand or deliberately left at an older version.
- [ ] **R16 (I, #3983, optional)** In-app "rate the app" link on iOS. *Owner: I. Blocks: nothing.*

Rows already done or owned elsewhere (no checkbox here): R1-R4 are the pipeline commands and this skill (`release-promote`,
`release-publish`, `release-status`, `release-texts`, the host script changes); R5 and R6 are Flathub (below); R7 is the
screenshots (#4021, verify with the #4021 validator); R17 is the Windows Store (`production-*` is submitted and committed by CI;
no Partner Center step); R18 (sync, #3985) is done and should be closed.

## Flathub (R5, R6)

- [ ] **R5 (M + P)** First submission to Flathub, by hand (`packaging/flatpak/README.md`, "Flathub submission"). Blockers
  at the time of writing: the three real screenshots at the metainfo URLs (`lint`: `screenshot-image-not-found`) and the
  domain-verification token at `https://andbible.org/.well-known/org.flathub.VerifiedApps.txt` (a `website/` change).
  Verify: `flatpak-builder-lint appstream` shows no `screenshot-image-not-found`; the URL serves the token; Flathub accepts
  the PR and creates `flathub/org.andbible.AndBible`.
- [ ] **R6 (M, then automatic)** Create the `FLATHUB_REPO_TOKEN` environment secret (fine-grained, the one repository,
  Contents and Pull requests) and record its expiry in `docs/desktop-release.md`. Verify: the next `beta-*` tag's
  `flathub-update` job reaches "Flathub deployment approved" in the host output.

## First-launch day order

Used once, for 6.0. The maintainer's clicks are marked M; the rest is the skill's sequence.

1. **Days before (M):** R8-R13 done, managed publishing on (R12b), the release HEAD tested on internal and the beta period
   over. The stable-cycle beta went out with `make release-promote TO=beta`.
2. **Tuesday or Wednesday (P):** `make release-promote TO=production HOLD=1` (Android completed but held, iOS submitted with
   manual release). Both reviews are then running.
3. **Waiting (P):** `make release-status` once a day. Android: the maintainer checks Play Console review state (the API
   cannot). iOS: `WAITING_FOR_REVIEW` then `IN_REVIEW` then `PENDING_DEVELOPER_RELEASE` (stores.md section 3).
4. **Both approved (M, then P):** `make release-publish` asks whether Play Console shows the release approved and ready
   (`PLAY_APPROVED=yes` only when the maintainer says so). After the confirmation it releases iOS and prints "click Publish
   in Play Console now". The maintainer clicks **Publish** in Play Console right away, within minutes, so both stores go
   live the same day.
5. **Same day (M, host):** `make github-release COMMIT=<sha>` (tags `production-N` on the same commit as `beta-N`;
   pushes the F-Droid tag; prints the Windows Store, Flatpak, Apt and Flathub lines). If `Flatpak:` or `Apt:`
   gives a run URL, use it to check deployment to `flatpak.andbible.org` or `deb.andbible.org`; the line itself confirms
   only that the workflow started.
6. **Same day:** the Windows Store submission is committed by CI after step 5; check its certification in Partner Center (the script prints the link). No click.
7. **Same day (M):** merge the Flathub pull request when it is not auto-merged (the script prints its URL).
8. **Following days (M, fdroiddata):** F-Droid builds from the `v<versionName>-fdroid` tag.
9. **After the launch (M):** managed publishing off (R12b). Close #3985 if it is still open (R18), and update the status
   entry with the launch dates and the review durations.

## Rollback notes

- Android: a published production release cannot be deleted; halt it by adding a release with a higher versionCode
  (a fix) or by moving the rollout (staged rollout is opt-in and only for later releases).
- iOS: a live version cannot be withdrawn by the pipeline; the maintainer removes it from sale in App Store Connect only
  after deciding so, and ships a new version.
- GitHub: the tag and release are the maintainer's; do not delete them from the container (it cannot push).
