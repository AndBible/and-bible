# Store reference: Play tracks, App Store states, failure tables

Read this when a promote, publish or status run fails or reports an unexpected state. The commands are in
`.claude/skills/release/SKILL.md` ("Commands (store steps)"). Spec: `docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md`
(§6.4, §7.2-7.4). Facts from the spikes: `.superpowers/sdd/2026-12-05-production-release-pipeline/s1-s2-results.md` and
`s1-addendum.md` (in the container's working tree, not in git).

Verified by spikes S1 and S2 (2026-12-05, read-only and validate-only). Rows marked **(not run)** were not exercised.
Rows marked **(not seen in S2, from Play documentation)** are Play API texts that the spike did not produce. Screenshot
upload hosts are still unknown (not run).

## 1. Google Play tracks

| Track | Meaning | Set by |
|---|---|---|
| `internal` | Internal testing; the maintainer's testers. `release-internal` uploads here. | `make release-internal` |
| `beta` | Open testing (the public beta). `TO=beta` promotes the versionCode here from `internal`. | `make release-promote TO=beta` |
| `production` | Public release. A held launch sits here completed but unpublished while managed publishing is on. | `make release-promote TO=production [HOLD=1]` |

Rules the commands enforce:

- The versionCode in `version.properties` at HEAD must be on the source track: `internal` for `TO=beta`; `beta` for
  `TO=production`, unless `FROM=internal` (the straight-to-production exception, which the skill confirms with the
  maintainer first). The track listing is read from the `Result: [...]` line of `supply`'s output. The check runs in the
  Android branch after the decrypt, not in the preflight; its message is
  `versionCode <n> is not on Play track <src> (tracks: ...); run make release-internal first`.
- `TO=production` with a suffix (`-beta` development cycle) is refused in the preflight: the development cycle never
  reaches production.
- `ROLLOUT` below 1 is a staged rollout: `supply` sets the release to `inProgress` and the user fraction itself. A rollout
  raise (`publish --rollout`, or the recorded partial rollout) targets the `production` track's `inProgress` release.
- `HOLD=1` sends the release completed and managed publishing keeps it unpublished. It cannot be combined with `ROLLOUT`.
  The API cannot read the managed-publishing switch, so the run needs `PLAY_MANAGED_PUBLISHING=on`, the maintainer's
  confirmation that they turned it on in Play Console.

## 2. Play results and errors

`play-promote.sh` prints one result line per call. The fastlane output of a failing call is in `supply.log` under the
promote log directory (`.local/release/<versionCode>/promote-<to>/`).

Result lines (exit 0 unless marked):

| Line | Meaning | What to do |
|---|---|---|
| `promoted <vc> <from> -> <to>` | The promote call succeeded. | None; check the track with `make release-status`. |
| `already on <to>: <vc>` | The target track already holds the versionCode. Success, nothing uploaded. | None. `supply` itself would not refuse this, so the script checks first. |
| `not on <from>: <vc>` (exit 1) | The build is not on the source track. | `make release-status`. For `TO=production` the build may still be on `internal` (beta skipped): `FROM=internal` only with the maintainer's explicit confirmation. If it was never uploaded: `make release-internal PLATFORM=android` (new ask). |
| `not on production: <vc>` (exit 1) | A publish-time rollout raise found the versionCode is not on production. | Check `make release-status`; the production promote has not happened. |
| `no inProgress release on production for <vc>` (exit 1) | A rollout raise found no `inProgress` release. | The release is already complete, or was never a staged rollout. Check `make release-status` before anything else. |
| `rollout <vc> production already complete` | The rollout is already at 1.0. Success. | None. |
| `listing track <track> failed (rc=N)` (exit 1) | The track listing call failed (network, OAuth, 403). | Read `tracks-<track>.log`; check the Play egress hosts (below); rerun. |
| `fastlane supply failed (rc=N); see supply.log` (exit 1) | The promote or rollout call failed for another reason. | Read `supply.log`. Fix the cause (usually service-account permission), then rerun: the promote is idempotent. |
| `no open secrets bundle` (exit 1) | The bundle was not opened in this run (internal error). | Report it; do not retry blindly. |

Texts Play returned in S2 (verified):

- `[!] Track 'internal' doesn't have any releases`: the versionCode is not on the source track. The script reports it as
  `not on <from>: <vc>`.
- `[!] Unable to find the requested release on track - 'production'`: a rollout raise found no `inProgress` release. The
  script reports it as `no inProgress release on production for <vc>`.
- A versionCode already on the target track is **not** an error in `supply` (it validates). Idempotency comes from the
  script (`already on <to>`).
- The target status flag on promote is `--track_promote_release_status`, not `--release_status`.

Play texts not seen in S2 (from Play documentation):

| Text | Meaning | What to do |
|---|---|---|
| `Only releases with status draft may be created on draft app` (not seen in S2, from Play documentation) | The app has no released version yet: Play refuses a `completed` first release on a track. | Maintainer: create the first release on the track by hand in Play Console (one-time per track), then rerun. |
| `Version code <n> has been used` (not seen in S2, from Play documentation) | Another track or an earlier release already holds the code. | `make release-status`; bump if the code belongs to an older build. |
| `403 ... insufficient permissions` (not seen in S2, from Play documentation) | The service account lost its Play permission. | Maintainer: Play Console, Users and permissions. Repack the bundle if the JSON changed (`docs/release-secrets.md`). |

Play egress (per container, removed afterwards): `androidpublisher.googleapis.com`, `oauth2.googleapis.com`,
`www.googleapis.com`. Host: `jailbee net egress add <host> <container>`; after the run `jailbee net egress rm <host> <container>`.

## 3. App Store Connect states

The version string is `6.0.<versionCode>`. `asc.sh state <versionCode>` prints `state 6.0.<n> <appStoreState>`, or `none`
when the version does not exist yet. The values below are the `appStoreState` values S1 listed from the API (the full
list is the S1 result). The meanings are from Apple's documentation (not run in S1).

| State | Meaning | Pipeline behaviour | What to do |
|---|---|---|---|
| `PREPARE_FOR_SUBMISSION` | Version exists, not submitted. | `promote TO=production` fills it and submits. | None. |
| `READY_FOR_REVIEW` | Ready to submit, not yet submitted. | `promote` submits it. | None. |
| `WAITING_FOR_REVIEW` | Submitted, queued for App Review. | `promote` prints `already submitted WAITING_FOR_REVIEW`; `publish` refuses. | Wait. |
| `IN_REVIEW` | Apple is reviewing. | As above. | Wait. |
| `ACCEPTED` | Review passed; Apple is moving it on. | `promote` prints `already submitted ACCEPTED`. | Wait; the next state is one of the approved states below. |
| `PROCESSING_FOR_APP_STORE` | Approved, Apple is processing it for sale. | `promote` prints `already submitted`; `publish` refuses. | Wait. |
| `PENDING_DEVELOPER_RELEASE` | Approved; release type manual (`HOLD=1`); not yet released. | `publish` releases it (`asc.sh release`). | `make release-publish` once both platforms are approved. |
| `PENDING_APPLE_RELEASE` | Approved; release type after approval; Apple releases it itself. | `publish` refuses (state is not `PENDING_DEVELOPER_RELEASE`). | No action. |
| `READY_FOR_SALE` | Live. | `promote` prints `already submitted`; `publish` refuses (already live). | None; the host `github-release` is next. |
| `PREORDER_READY_FOR_SALE` | Live as a pre-order. | `publish` refuses. | Not used by this pipeline; ask the maintainer. |
| `REJECTED` | Apple rejected the version. | Pipeline stops and reports (not run). | Read the Resolution Center in App Store Connect (maintainer). Fix, new commit; if the binary changed, `make release-internal PLATFORM=ios` (ask first), then promote again. Check the state before rerunning (not run). |
| `METADATA_REJECTED` | Only metadata was rejected. | As `REJECTED`. | Fix the text (`fastlane/metadata/ios/`), `make release-texts`, then promote again. |
| `INVALID_BINARY` | Apple rejected the binary. | As `REJECTED`. | New build: fix, new commit, `make release-internal PLATFORM=ios`. |
| `WAITING_FOR_EXPORT_COMPLIANCE` | Apple waits for the export-compliance answer. | Not handled by the pipeline. | Maintainer answers in App Store Connect; the build's `ITSAppUsesNonExemptEncryption` is already false. |
| `DEVELOPER_REJECTED` | The maintainer withdrew the submission. | Treated as not submitted. | Promote again when ready. |
| `PENDING_CONTRACT` | The account holder has not accepted the current agreement. | Not handled by the pipeline. | Account holder accepts the agreement in App Store Connect. |
| `DEVELOPER_REMOVED_FROM_SALE`, `REMOVED_FROM_SALE` | A live version was pulled. | Not handled by the pipeline. | Maintainer decision. |
| `REPLACED_WITH_NEW_VERSION` | A newer version superseded this one. | Not handled by the pipeline. | No action. |
| `NOT_APPLICABLE` | No review applies to this version. | Not handled by the pipeline. | No action. |

Remaining states of the spike list are covered by the rows above. A state the pipeline does not name is reported as is;
read it in App Store Connect before rerunning.

### TestFlight (build states)

`asc.sh build` finds the build; `asc.sh beta` is the write that puts it into the external group and submits it for beta
review. Beta states come from the build's `buildBetaDetail`:

| Field and value | Meaning | What to do |
|---|---|---|
| `externalBuildState` `READY_FOR_BETA_SUBMISSION` | Not yet in the external group / not submitted for beta review. | `asc.sh beta` submits it. |
| `externalBuildState` `WAITING_FOR_BETA_REVIEW` | Submitted; Apple's beta app review is running. The duration is not measured yet. | Wait. |
| `externalBuildState` `IN_BETA_TESTING` | External testers (public link) can install it. | None. |
| `internalBuildState` `IN_BETA_TESTING` | Internal testers can install it. | None. |
| `processingState` `VALID`, `expired` false | Usable build. | `asc.sh build` picks it. |
| `processingState` `PROCESSING` | Apple is still processing the upload. | Wait a few minutes; rerun. |
| `processingState` `FAILED` / `INVALID` | Apple rejected the binary. | Read the build in App Store Connect; fix, new commit, `make release-internal PLATFORM=ios`. |

Build identity: TestFlight builds have marketing version `6.0.<versionCode>` and build number `YYYY.MMDD.HHMMSS`
(`ios-build.sh`). **ASC drops leading zeros in build-number parts:** `2026.1205.071047` is stored as `2026.1205.71047`.
Never match on the build-number string. The lookup matches the marketing version `6.0.<versionCode>`, takes the first
VALID, non-expired build, newest first. One build per marketing version so far (S1 addendum).

Beta group: `Public AndBible IOS Beta` (the external group behind the public link; `asc.sh` default). `ASC_BETA_GROUP`
overrides it and is needed only if the group is renamed. The internal group is `AndBible IOS internal tester group`.
Beta review duration: not measured.

## 4. Failure table: promote, publish, status

| Symptom | Command | Fix |
|---|---|---|
| `versionNameSuffix is '<s>': a production release needs an empty suffix` (preflight) | promote TO=production | Development cycle. Use `TO=beta`, or a stable-cycle bump (`make bump-version SUFFIX=`, new commit). |
| `--hold is only for --to production (a beta promote has nothing to hold)` (preflight) | promote TO=beta HOLD=1 | Drop `HOLD=1` for a beta. |
| `--hold needs managed publishing on in Play Console; turn it on, then run with PLAY_MANAGED_PUBLISHING=on` (preflight) | promote TO=production HOLD=1 | The maintainer turns managed publishing on in Play Console, then reruns with `PLAY_MANAGED_PUBLISHING=on`. |
| `--hold sends the release completed; do not combine it with --rollout` (preflight) | promote HOLD=1 ROLLOUT=<f> | Choose one: held completed release, or a staged rollout. A held release cannot be staged. |
| `store texts fail check-store-texts.py --mode <to>` (preflight) | promote | Read the lines: length limits, a missing locale, a forbidden word, a placeholder. Fix the text, commit, rerun. |
| `store screenshots (android|ios): ...` (preflight, production) | promote TO=production | Finish the #4021 output in `store-screenshots/{android,ios}/`, or rerun with `SCREENSHOTS=keep` if the store already has the right set. |
| `not on <from>` / `not on Play track ...; run make release-internal first` | promote | See section 2. Never upload from a promote run. |
| `asc.sh build`: `no processed build of 6.0.<n>` | promote, status | The upload has not finished processing. Wait, rerun. If it never arrives: `make release-internal PLATFORM=ios` (ask first). |
| `already submitted <state>` (asc.sh production) | promote | Nothing to do: the version is past submission. |
| `refusing to release <ver>: state is <s>, not PENDING_DEVELOPER_RELEASE` | publish | Read the state (section 3). Do not force. |
| Publish asks whether Play Console shows the release approved and ready | publish (held launch) | The maintainer confirms. Rerun with `PLAY_APPROVED=yes` only when they said so. |
| `no inProgress release on production for <vc>` | publish with a rollout | Check `make release-status`; the release may already be complete. |
| Egress error to `api.appstoreconnect.apple.com` (curl `000`, resolve failure) | promote, publish, status (iOS) | Host: `jailbee net egress add api.appstoreconnect.apple.com <container>`; rerun. Remove the host after the run. |
| Egress denial for a host other than the Play and ASC API hosts | promote TO=production (iOS, screenshots) | Screenshot upload hosts are unknown (not run). Add the host named in the error for this run only, then note it in the status entry. |
| iOS branch `FAIL` with a `.p8` or JWT error | promote, publish, status | The bundle's `AuthKey.p8` or `asc-api.env` is stale: the maintainer repacks it (`docs/release-secrets.md`). |
| Another run is active | any | Wait; the release lock is per container. |
| One platform `FAIL`, the other `PASS` | any | Retry only the failed platform (`PLATFORM=android` or `ios`), one new ask. Check `make release-status` first: the store may already have changed. |
| Cleanup warning about a RAM dir or egress | any | Run the host line the summary prints (`jailbee unmount release-secrets <container>`, `jailbee net egress rm ...`). |

## 5. Retry rules

- Promote is idempotent per platform: `already on <to>` and `already submitted` are success. A rerun after partial
  success is safe; the summary says which branch changed something.
- Publish is not idempotent for live versions: a second publish on `READY_FOR_SALE` refuses. That refusal is correct, not a
  failure to work around.
- Never run `promote TO=production` twice in parallel from two containers.
- A retry is a new ask: one run of the named command (SKILL.md section 2).
- Nothing is re-uploaded by a promote: promotion reuses the uploaded build. A new binary means a new versionCode (new
  commit, bump), so a rebuild never hides in a retry.

## 6. Store text rules and field limits (verified 2026-12-05)

`scripts/release/check-store-texts.py` enforces everything in this table; tests in `scripts/release/tests/test_store_texts.py`.

| Store | Field | Limit | Source |
|---|---|---|---|
| Google Play | title 30, short description 80, full description 4000 (full-width and half-width count the same) | characters | <https://support.google.com/googleplay/android-developer/answer/9859152> |
| Google Play | release notes (changelog) | 500 Unicode characters per language | <https://support.google.com/googleplay/android-developer/answer/9859348> |
| App Store | name 30 (min 2), subtitle 30 | characters | <https://developer.apple.com/help/app-store-connect/reference/app-information/app-information> |
| App Store | promotional text 170, description 4000, What's New 4000 | characters | <https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information> |
| App Store | keywords 100 | **bytes** (multibyte scripts fit fewer); names of other apps or companies not allowed | same page |
| Flathub (AppStream) | summary: at most 35, ideally 10-25; no full stop; sentence case; must not repeat the name; no generic nouns (app, tool); name shorter than 20 | characters | <https://docs.flathub.org/docs/for-app-authors/metainfo-guidelines/quality-guidelines> |
| Flathub | description: substantially longer than the summary, 3-6 lines; no feature list over 10 items | guideline | same page |
| Microsoft Store (MSI/EXE listing) | description 10,000; short description 1,000 (keep under 270 for display); product features 20 x 200; What's new 1,500 | characters | <https://learn.microsoft.com/en-us/windows/apps/publish/publish-your-app/msi/add-and-edit-store-listing-info> |

Microsoft's MSIX page (`.../msix/add-and-edit-store-listing-info`) shows 1,500 for the description; the product is
listed as MSI/EXE-type, so the 10,000 of the MSI/EXE page applies. The checker enforces 10,000 and the short limit.

### Which platform names may a listing carry

Apple App Review Guideline 2.3.10 (<https://developer.apple.com/app-store/review/guidelines/>):

> Make sure your app is focused on the experience of the Apple platforms it supports, and don't include names, icons,
> or imagery of other mobile platforms or alternative app marketplaces in your app or metadata, unless there is
> specific, approved interactive functionality. Make sure your app metadata is focused on the app itself and its
> experience. Don't include irrelevant information.

- The rule names **other mobile platforms** (Android) and **alternative app marketplaces** (Google Play, F-Droid,
  Microsoft Store, Galaxy Store, AppGallery, Amazon Appstore, Flathub, ...). Windows, Linux and macOS are not mobile
  platforms and the text does not forbid naming them; nothing in section 2.3 restricts saying an app is available on
  other (desktop) systems. This is a reading of the text, not an Apple statement: if App Review objects, fall back to
  "your phone, tablet and computer".
- 2.3.7 (subtitle must not "reference other apps") and 2.3.14 are unaffected by platform words.
- The checker therefore bans for Apple texts (including the changelog, which doubles as TestFlight What to Test):
  Android in any inflection and the marketplaces above. It does not ban Windows, Linux, Mac, iPhone, iPad.
- The Play changelog is shared with TestFlight and the App Store notes, so it names no platform product: no
  Android, iPhone, iPad, App Store ("phone, tablet and computer", "Windows and Linux"). The Play listing itself may
  name Apple devices (6.0 is multiplatform); only "App Store" is banned there (`PLAY_LISTING_BANNED`).
- Apple-only wording lives in `play/appstore.yml` `overrides` (variables and fields), not in `neutralize()`.
- No donation or shop links in App Store texts (guideline 3.1.1: no calls to action towards payment outside in-app
  purchase in metadata): the checker rejects github.com/sponsors, shop.andbible, paypal and similar in every Apple file.
  The Play listing, Flathub and Microsoft texts may carry them.

### Where each store text lives (6.0 structure)

- Play listing: `play/playstore-description.yml` (keys grouped as headline, intro, platforms, study_*, notes_*, listen_*,
  library_*, custom_*, ai_text, support_*, link_*) + `play/full_description_template.txt`, translations in
  `play/description-translations/<play-locale>.yml`, rendered by `play/compile_description.py`.
- App Store: same keys through `play/full_description_template_plaintext.txt` (no support section, three links),
  English differences in `play/appstore.yml` `overrides.en-US`, other locales in `play/appstore-translations/<play-locale>.yml`
  (platforms, notes_06, listen_02, subtitle, promotional_text, keywords), rendered by `play/compile_appstore.py` (default: all
  App Store locales). `release_notes.txt` per locale is written by hand/translation, not rendered.
- Changelog: `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt` (500 characters, platform-neutral; no trailing
  newline needed but a count includes it).
- Flathub: `desktopApp/packaging/linux/org.andbible.AndBible.metainfo.xml` (summary, description with `<ul>`).
  Microsoft Store: `packaging/windows/store/translations/<play-locale>.yaml` (47 languages) + fixed fields in
  `packaging/windows/store/listing.csv`, sent by the workflow `ms-store-listing.yml` (`docs/desktop-release.md`).

