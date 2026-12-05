# Store reference: Play tracks, App Store states, failure tables

Read this when a promote, publish or status run fails or reports an unexpected state. The commands are in
`.claude/skills/release/SKILL.md` (section "Production and beta"). Spec: `docs/superpowers/specs/2026-12-05-production-release-pipeline-design.md`
(§6.4, §7.2-7.4).

Status of this document: the Play error texts come from spike S2 and the App Store Connect states, failure rows and
egress hosts from spike S1. Both spikes need a maintainer sitting (secrets, egress). Rows marked **(unverified until S1)**
or **(unverified until S2)** are written from the spec and the store documentation, not from a run. Replace them with the
real text after the first real run, and say so in the status entry.

## 1. Google Play tracks

| Track | Meaning | Set by |
|---|---|---|
| `internal` | Internal testing; the maintainer's testers. `release-internal` uploads here. | `make release-internal` |
| `beta` | Open testing (the public beta). The versionCode is promoted here from `internal`. | `make release-promote TO=beta` |
| `production` | Public release. A held launch sits here completed but unpublished while managed publishing is on. | `make release-promote TO=production [HOLD=1]` |

Rules the commands enforce:

- The versionCode in `version.properties` at HEAD must be on the source track: `internal` for `TO=beta`; for
  `TO=production` it is `beta`, unless `FROM=internal` (the straight-to-production exception, which the skill confirms
  with the maintainer first). The preflight refuses otherwise.
- `TO=production` with a suffix (`-beta` cycle) is refused: the development cycle never reaches production.
- A rollout below 1.0 is recorded as `inProgress`; `release-publish` raises it to 1.0. `ROLLOUT` must satisfy 0 < f <= 1.
- Managed publishing cannot be read through the API. `HOLD=1` needs `PLAY_MANAGED_PUBLISHING=on` in the environment
  (the maintainer's confirmation) and the maintainer must have turned the switch on in Play Console first.

## 2. Play error texts and what to do

`play-promote.sh` prints its own lines first, then the fastlane output in `android/` under the promote log directory
(`.local/release/<versionCode>/promote-<to>/`). Texts from fastlane are **(unverified until S2)**.

| Output | Meaning | What to do |
|---|---|---|
| `already on <to>: <versionCode>` | The track already holds the code. Success, nothing uploaded. | None. |
| `not on <from>: <versionCode>` | The build is not on the source track (never uploaded, or already promoted past it). Exit 1. | Check `make release-status`. For `TO=production` the build may still be on `internal` (beta promote skipped): use `FROM=internal` only with the maintainer's explicit confirmation. If it was never uploaded, `make release-internal PLATFORM=android` (new ask). |
| `listing track <track> failed (rc=N)` | The track listing call failed (network, OAuth or 403). | Read `tracks-<track>.log`. Check Play egress (below), then rerun. |
| `fastlane supply failed (rc=N); see supply.log` | The promote call failed. | Read `supply.log`. Most often: OAuth or 403 (service account lost access), or a rollout fraction rejected by Play. Fix at the source; the promote is idempotent, rerun. |
| `no open secrets bundle` | The bundle was not opened in this run (internal error). | Report it; do not retry blindly. |
| `Play already has versionCode <n>` **(unverified until S2)** | Only on upload, not on promote. | Bump the version (new commit), see SKILL.md section 5. |
| `Only releases with status draft may be created on draft app` **(unverified until S2)** | The app has no released version yet on the track: Play refuses a `completed` release as the first release on a track. | Maintainer: create the first release by hand in Play Console (one-time per track), then rerun. |
| `Version code <n> has been used` / `not allowed to be used` **(unverified until S2)** | A different track or an earlier release holds the code. | Read the track listing (`make release-status`); bump if the code belongs to an older build. |
| `The Android Publisher API ... is not enabled` / `403 ... insufficient permissions` **(unverified until S2)** | Service account lost its Play permission. | Maintainer: Play Console, Users and permissions. Repack the bundle if the JSON changed (`docs/release-secrets.md`). |
| Rollout error mentioning `userFraction` **(unverified until S2)** | Raise on a release that is not `inProgress`, or fraction out of range. | `release-publish` only raises partial rollouts; check the state with `make release-status`. |

Play egress (per container, removed afterwards): `androidpublisher.googleapis.com`, `oauth2.googleapis.com`,
`www.googleapis.com`. Host: `jailbee net egress add <host> <container>`; after the run `jailbee net egress rm <host> <container>`.

## 3. App Store Connect states

The version string is `6.0.<versionCode>` (the build's `CFBundleShortVersionString`). `asc.sh state <versionCode>` prints
`state 6.0.<n> <appStoreState>`, or `none` when the version does not exist yet. The states below are App Store Connect's
`appStoreState` values; the descriptions and actions are from the App Store Connect documentation and **(unverified until S1)**
for how the API reports each one.

| State | Meaning | What the pipeline does | What to do |
|---|---|---|---|
| `PREPARE_FOR_SUBMISSION` | Version exists, not submitted. | `promote TO=production` fills it and submits. | None. |
| `WAITING_FOR_REVIEW` | Submitted, queued for App Review. | `promote` reports "already submitted"; `publish` refuses. | Wait. Typical review time is about a day. |
| `IN_REVIEW` | Apple is reviewing. | Same as above. | Wait. |
| `PENDING_DEVELOPER_RELEASE` | Approved; release type is manual (`HOLD=1`) and not yet released. | `publish` releases it. | `make release-publish` once both platforms are approved. |
| `PENDING_APPLE_RELEASE` | Approved, scheduled to release by Apple (pre-order style). | `publish` refuses (not `PENDING_DEVELOPER_RELEASE`). | Nothing to do. |
| `READY_FOR_SALE` | Live. | `publish` refuses (already live). | Nothing to do; host `github-release` is next. |
| `REJECTED` | Apple rejected the version. | Pipeline stops and reports. | Read the Resolution Center in App Store Connect (the maintainer). Fix the app or metadata, new commit, new internal build if the binary changed (`make release-internal PLATFORM=ios`), then a new promote. |
| `METADATA_REJECTED` | Only metadata was rejected. | As `REJECTED`. | Fix the text in `fastlane/metadata/ios/` (`make release-texts`), then promote again. |
| `DEVELOPER_REJECTED` | The maintainer withdrew the submission. | Treated as not submitted. | Promote again when ready. |
| `DEVELOPER_REMOVED_FROM_SALE` / `REMOVED_FROM_SALE` **(unverified until S1)** | Live version pulled. | Not handled by the pipeline. | Maintainer decision. |

TestFlight build states (`asc.sh build`, `asc.sh beta`):

| Processing state | Meaning | What to do |
|---|---|---|
| `PROCESSING` | Apple is still processing the upload. | Wait a few minutes and rerun. |
| `VALID` | Processed; usable. | Promote may pick it. |
| `FAILED` / `INVALID` | Apple rejected the binary. | Read the email or the build in App Store Connect; fix, new commit, `make release-internal PLATFORM=ios`. |

TestFlight **beta app review**: the first build of a version, and each new version on the public link, goes through a
short beta review (**(unverified until S1)** for how long). `asc.sh beta` prints `review=<state>`; wait until it is
approved before testers can install. The external group (name in `ASC_BETA_GROUP`, the public link) and its "Test
Information" are one-time maintainer settings (roadmap R11b).

## 4. Failure table: promote, publish, status

| Symptom | Command | Fix |
|---|---|---|
| `versionNameSuffix is '<s>': a production release needs an empty suffix` | promote TO=production | Development cycle. Use `TO=beta`, or a stable-cycle bump (`make bump-version SUFFIX=`, new commit). |
| `--hold needs managed publishing on in Play Console` | promote HOLD=1 | The maintainer turns managed publishing on in Play Console, then reruns with `PLAY_MANAGED_PUBLISHING=on` (the API cannot read the switch). |
| `held launch: confirm that Play Console shows the release approved` | publish | The maintainer confirms, then rerun with `PLAY_APPROVED=yes`. Only when they said so. |
| `not on Play track <track> (tracks: ...); run make release-internal first` | promote, publish | The build is not on the track it must come from: see the `not on <from>` row above; never upload from a promote run. |
| `check-store-texts` fails | promote (preflight), release-texts | Read its lines: length limits, a missing locale, a forbidden word, a placeholder. Fix the text, commit, rerun. |
| Screenshot folders missing or failing the #4021 validator | promote TO=production | Finish the #4021 output in `store-screenshots/{android,ios}/`, or rerun with `SCREENSHOTS=keep` if the store already has the right set. |
| `asc.sh build`: `no processed build of 6.0.<n>` | promote, status | The upload has not finished processing. Wait, rerun. If it never arrives, `make release-internal PLATFORM=ios` (ask first). |
| `asc.sh production`: `already submitted` | promote | Nothing to do: the version is in review. |
| `asc.sh release`: exit 1 (state not `PENDING_DEVELOPER_RELEASE`) | publish | Read the state it printed (section 3). Do not force. |
| Egress error to `api.appstoreconnect.apple.com` (curl `000`, `Could not resolve`) | promote, publish, status (iOS) | Host: `jailbee net egress add api.appstoreconnect.apple.com <container>`; rerun. Remove the host after the run. **(S1 may add hosts: the screenshot upload hosts, if `deliver` needs them.)** |
| iOS branch `FAIL` with a `.p8` / JWT error | promote, publish, status | Bundle `AuthKey.p8` or `asc-api.env` is stale: ask the maintainer to repack (`docs/release-secrets.md`). |
| Another run active | any | Wait; `release-stores.sh` holds the release lock per container. |
| Branch `FAIL` on one platform, other `PASS` | any | Retry only the failed platform (`PLATFORM=android` or `ios`), one new ask. A branch that already changed a store is not retried blindly: check `release-status` first. |
| Cleanup warning about a RAM dir or egress | any | Run the host line the summary prints (`jailbee unmount release-secrets <container>`, `jailbee net egress rm ...`). |

## 5. Retry rules

- Promote is idempotent per platform: "already on <to>" and "already submitted" are success. A rerun after a partial
  success is safe; the summary says which branch changed something.
- Publish is not idempotent for live versions: a second `publish` on `READY_FOR_SALE` refuses. That refusal is correct,
  not a failure to work around.
- Never run `promote TO=production` twice in parallel from two containers.
- A retry is a new ask: one run of the named command (SKILL.md section 2).
- Nothing is re-uploaded for a promote: promotion reuses the uploaded build. A new binary means a new versionCode
  (new commit, bump), so a rebuild never hides in a retry.
