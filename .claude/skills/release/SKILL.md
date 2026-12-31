---
name: release
description: >
  Use when the maintainer wants a release of the current HEAD to any channel: the internal tracks (Google Play internal,
  TestFlight internal), the public beta channels (Play open testing, TestFlight external), production (Play production,
  App Store), publishing a held production launch, the Flathub update, or the release order around them (version bump
  first, store texts, GitHub release only after the maintainer tested the build). One command, one YubiKey touch per
  store step. Triggers: "tee release", "julkaise internal", "play internal", "internal release", "release both stores",
  "julkaise molempiin kauppoihin", "tee testflight-build", "testflight", "uusi testflight", "tee uusi testflight",
  "upload to TestFlight", "make testflight", "make release-internal", "nosta versio", "bump version", "make bump-version",
  "github release", "make github-release", "julkaise tuotantoon", "nosta betaan", "julkaise beta", "promote",
  "production release", "publish", "julkaisun tila", "flathub", "uusi stable-release", "stable-build",
  "tee stable-julkaisu", "tee tuotantoversio", "new stable release".
---

# Release: what the maintainer wants

Decide the sequence from the request. Commands and their flags are in the Makefile header comments; store details are in
`references/stores.md`, the first-launch checklist in `references/production-checklist.md`. Each store step is one run of
one command with one YubiKey touch (approval: section 2 of the internal release, below).

**Before every version bump, read `versionNameSuffix` in `version.properties`.** Android decides beta at build time
from the version name (`-beta`/`-test`/`-alpha` = beta notice, beta features), so a `-beta` build stays beta on every
track, production included, and cannot be fixed later. iOS decides at run time (TestFlight receipt) and the desktop at
packaging time (the git tag's kind), so the suffix matters only for Android. If the suffix is `-beta` and the goal is a
stable or production release (or the request does not say which), ask before bumping. Why: 2026-12-13, internal
6.0.1292 went out as `-beta` when the maintainer meant the stable build.

**Every internal release is beta-ready** (maintainer, 2026-12-30). The cycle is internal -> beta -> production with the same
binary, so whatever the beta needs must be in the internal build: the UI strings are translated and the store texts are
written, translated and committed **before** `make release-internal` ("Beta readiness" below). The only exception: the
maintainer says that this internal build is not meant to be published. Then skip the translations and say so in the
status entry; a later beta needs a new version. Why: 6.0.1303 went to the internal tracks with 30 untranslated UI strings
and had to be replaced by 1304 before the beta.

| The maintainer asks for | Sequence (container unless marked host) |
|---|---|
| New stable release ("uusi stable-release", "stable-build", "tee tuotantoversio") | `make bump-version SUFFIX=` (empties the suffix; a new versionCode), with the beta readiness steps (below) around it -> `make release-internal` -> maintainer tests -> then the stable-cycle beta (`make release-promote TO=beta`) or, with the maintainer's explicit confirmation, production. |
| Internal only ("tee release", "julkaise internal") | Beta readiness (below; skipped only when the maintainer says the build is not meant to be published), with `make bump-version` if the version is new; `make release-internal`. Host `make github-release-test` or `github-release-beta` only when they say so. In a stable cycle a GitHub beta is worth making only when the Windows or Linux builds need testing before production (maintainer, 2026-12-22); it is not a precondition of `release-promote`. |
| Stable-cycle beta ("nosta betaan", "julkaise beta") | The internal build at HEAD is beta-ready and tested: only `make release-promote TO=beta`. No such build yet: `make bump-version` (with `SUFFIX=` only when the cycle switches back from `-beta`; the bump keeps the current suffix otherwise) -> store texts (below; **fix the changelog first**: platform-neutral, 500 characters, no "iPhone"/"Android"; `release-promote` refuses a changelog that breaks either store's rules) -> `make release-internal` -> maintainer tests -> host `make github-release-beta COMMIT=<sha>` -> `make release-promote TO=beta` (before it: fix the changelog if the preflight lists it). |
| Production ("julkaise tuotantoon", "promote") | `make release-promote TO=production` (the build is on the beta track). Its store texts were committed before the beta; rerun `make release-texts` (and the texts step) only if HEAD changed since. After both stores approve, host `make github-release COMMIT=<sha>`. |
| First 6.0 launch (both stores at once) | Checklist first (`references/production-checklist.md`). `make release-promote TO=production HOLD=1` -> both reviews approved -> `make release-publish`: it asks whether Play Console shows the release approved and ready; after the confirmation it releases iOS and prints "click Publish in Play Console now" -> the maintainer clicks Publish within minutes -> host `make github-release COMMIT=<sha>` (the Windows Store submission is committed by CI), Flathub merge. Managed publishing off afterwards. |
| Straight to production (urgent fix, skip beta) | Store texts (below) first. The maintainer confirms the exception explicitly, then `make release-promote TO=production FROM=internal`. After approval, host `make github-release COMMIT=<sha>`. Never without that confirmation. |
| Development cycle (preparing 6.1) | `make bump-version SUFFIX=-beta`, with `STEP=100` at the start of the beta series so stable patches fit below it. Steps: store texts -> `make release-internal` -> host `make github-release-beta` -> `make release-promote TO=beta`. Never `TO=production` (refused). |
| Hotfix during a development beta (6.0.x while 6.1 beta runs) | Fix on the stable line; `make bump-version` in its versionCode gap (empty suffix); store texts -> `make release-internal` -> `make release-promote TO=production FROM=internal` after the maintainer's explicit confirmation -> after approval, host `make github-release COMMIT=<sha>`. The beta channels stay with the development line. |
| Is it approved yet? / julkaisun tila | `make release-status` (read-only, but it still opens the bundle: one touch; run when asked). |
| Snap Store | CI publishes the `andbible` snap for `beta-*`/`production-*` tags only when the repo variable `SNAP_ENABLED` is `true` (environment secret `SNAPCRAFT_STORE_CREDENTIALS`, expires: renew with `snapcraft export-login`; a production tag uploads a fresh snap to stable, and to beta too unless beta holds a newer version). `github-release.sh` approves the job and prints `Snap: <channel> revision <n>` or `Snap: disabled (SNAP_ENABLED not true)`; never changes the exit code. `docs/desktop-release.md`, "Snap Store". |
| Flatpak repository | The host's `make github-release` dispatches `publish.yml` in `AndBible/flatpak` after the production tarball is public, only when `FLATPAK_REPO_ENABLED` is `true`. No beta or test publish. The `Flatpak:` line reports dispatch, not deployment; a warning never changes the release exit code. See [Flatpak repository](../../../docs/desktop-release.md#flatpak-repository-flatpakandbibleorg). |
| Apt repository | As the Flatpak repository, right after it: `publish.yml` in `AndBible/deb` once the production `.deb` is public, only when `APT_REPO_ENABLED` is `true`; the line is `Apt:`. See [Apt repository](../../../docs/desktop-release.md#apt-repository-debandbibleorg). |
| Flathub | Parked (2026-12-19): Flathub forbids AI-assisted manifests; nothing to do. The `flathub-update` job and release-script waiter run only when the repo variable `FLATHUB_ENABLED` is `true` (`docs/desktop-release.md`, "Flathub"). |

### Beta readiness (before every internal release)

1. **UI strings, before the bump:** `python3 .claude/skills/update-translations/scan_languages.py --needs-work --tier 1,2` must list no
   language. Otherwise translate the missing strings (skill `update-translations`), validate, run the tests they can move
   (`:strings-gen:test`, BibleView `test:ci` when its language files changed, the goldens of screens that show a new
   string in another language) and commit.
2. **Bump, then the store texts** (next section), committed. `make release-texts` exits 0.
3. `make release-internal`. After it nothing that ships in the binary may still be owed for the beta.

### Store texts (before every internal release)

After the bump, before `make release-internal`:

1. Run `make release-texts`. It renders the App Store listing from `play/` (`compile_appstore.py`) and validates every
   store text in production mode; it lists every problem the validator finds and exits non-zero if there is one. It does **not** create the App Store
   What's New file. Note that `make bump-version`'s changelog is cross-platform: it may contain words banned in one store
   ("iPhone" in a Play text) or exceed 500 characters, so this step rewrites the Play changelog to fit.
2. Write `fastlane/metadata/ios/en-US/release_notes.txt` (4000 characters maximum) from the English Play changelog
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`, in platform-neutral wording (no "Android", "Google
   Play" or "APK" in Apple texts).
3. Translate what is missing, following `.claude/skills/update-translations` (its language tiers; a locale outside the
   tiers keeps English, i.e. no file):
   - Play changelogs `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt` (500 characters maximum); Play
     falls back to the default language when a file is missing. The folder is the Play code
     (`store_locales.PLAY_LOCALE_RENAMES`: Cantonese `yue` is `zh-HK`); Esperanto has no Play listing (`PLAY_UNSUPPORTED`).
   - App Store What's New `fastlane/metadata/ios/<asc-locale>/release_notes.txt` (4000 maximum).
   - App Store listing files `description`, `subtitle`, `promotional_text` for non-English locales. `compile_appstore.py`
     writes only `name`, `keywords` and the URLs for them, so these translations are this AI step's job.
   - TestFlight "What to Test" is English only (the English changelog).
4. Rerun `make release-texts` until it exits 0.
5. Commit once: `Store texts for <versionName>`.

For a development-cycle beta the lenient check is enough: `python3 scripts/release/check-store-texts.py --mode beta`
(missing translations are a warning there; a broken file still fails). `release-promote` runs the production check in its
preflight and blocks production on any failure.

### Commands (store steps)

- `make release-promote TO=beta|production [PLATFORM=android|ios|both] [HOLD=1] [FROM=internal] [ROLLOUT=<f>]
  [SCREENSHOTS=keep|all] [DRY_RUN=1]`: promotes the uploaded build. Beta: Play `internal` -> `beta`; App Store external group
  `Public AndBible IOS Beta` with "What to Test". Production: Play `production` (completed; `HOLD=1` keeps it unpublished
  under managed publishing); App Store version `6.0.<versionCode>` submitted for review (`HOLD=1` = manual release).
  `HOLD` is only for `TO=production`, and it cannot be combined with `ROLLOUT`. `ROLLOUT` below 1 is a staged rollout
  (opt-in, for later releases; refused with `TO=beta`). iOS production needs the `6.0.<versionCode>` build in the beta group
  with state IN_BETA_TESTING (the beta must have been tested); `FROM=internal` skips that check, as it skips the Play beta
  track. Production uploads only the screenshots
  that differ from the store (Play SHA-256, App Store MD5 per set; the logs count unchanged and uploaded). `SCREENSHOTS=all`
  sends every image; `SCREENSHOTS=keep` does not compare them and also leaves the Play listing texts out.
- `make release-publish [PLATFORM=android|ios|both] [ROLLOUT=<f>] [DRY_RUN=1]`:
  - iOS releases an approved version (`PENDING_DEVELOPER_RELEASE` only; otherwise it prints the state and stops).
  - Android: `ROLLOUT=<f>` raises the production rollout to f (`ROLLOUT=1.0` completes it). Without it nothing changes on
    Android: a rollout that a partial promote recorded is only printed as a hint, publish never completes a staged
    rollout by itself. The run prints both possible next steps.
  - A held Play launch: the run asks whether Play Console shows the release approved and ready. After the confirmation it
    releases iOS and prints "click Publish in Play Console now". The maintainer clicks Publish within minutes.
- `make release-listing [DRY_RUN=1]`: uploads only the Play store listing (title, descriptions, video, icon, feature
  graphic of every locale folder); no track, build, changelogs or screenshots. For a listing fix after the promote (e.g. a new video); with managed
  publishing it joins the held changes. Runs the Play text check first.
- `make release-status [PLATFORM=android|ios|both]`: prints the Play tracks holding the HEAD versionCode and the App
  Store Connect state. Read-only.
- The summary of each run has one line per branch (`PASS`, `FAIL`, `SKIPPED`), a `retry:` line for a failed branch and
  the next step. Logs: `.local/release/<versionCode>/promote-<to>/` (or `publish`, `status`). A failed branch is retried
  alone (`PLATFORM=android|ios`), one new ask; failures are in `references/stores.md` section 4.
- `DRY_RUN=1` needs no secrets mount and no egress: it runs the helpers with `--dry-run`, so their argument checks run.
- Preflight misses are listed with their fix; for an iOS production promote that includes the App Review contact file,
  `release_notes.txt` of every App Store locale, `jq` and `ruby`. A held Play launch needs `PLAY_MANAGED_PUBLISHING=on`, set by the
  maintainer after they turned the switch on in Play Console (the API cannot read it).

### Host lines

Give the maintainer these after each step, as the summary prints them:

- After `release-internal` (before `release-promote TO=beta`; after `promote beta` the next step is the beta period, then
  `TO=production`): `make github-release-beta COMMIT=<sha>` (the GitHub release
  is the maintainer's, from the host, after they tested). The Windows Store package is submitted by CI only when `WINDOWS_STORE_BETA_TARGET` is
  `public` or `flight` (now `none`: beta tags skip the Store); Flathub is parked (no job, no approval); the Snap beta channel is published by CI when `SNAP_ENABLED` is `true`.
- After `release-promote TO=production` once both stores approved (or after the `release-publish` Publish click):
  `make github-release COMMIT=<sha>` (same commit as `beta-N`; it also pushes the F-Droid tag). The Windows Store
  submission is made and committed by CI (no Partner Center step).
- After the Windows Store listing texts (`packaging/windows/store/translations/`) or the Windows screenshots
  (`store-screenshots/windows/`) changed, once no Store submission is pending (a `production-*` submission is
  published): `gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=draft` (approve "And Bible Builds";
  optional `-f languages=fi-FI,de-DE`), check the per-language log and the draft in Partner Center without editing it,
  then `gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=commit-draft -f submission_id=<id>` (the id
  the draft run printed). Details: `docs/desktop-release.md`, "Store listing (texts and screenshots)".
- After any store run: `jailbee unmount release-secrets <container>`, and `jailbee net egress rm <host> <container>` for
  the three Play hosts and `api.appstoreconnect.apple.com` (one line per host, as `docs/release-secrets.md` lists).

# Internal release (`make release-internal`)

Sections 1-7 below describe `make release-internal` and the bump it needs. The store steps above are separate runs after it.

## Release order

Every release goes through the internal tracks first; GitHub comes only after the maintainer has tested that build:

1. **Bump** (container): `make bump-version [STEP=N]` (`scripts/bump-version.sh`): versionCode +1 (or +N), desktop
   AppStream release, the changelog `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (summary of the
   commits since the previous bump above the carried footer) and one commit `Increment version to <versionName>`. No
   tag, no push. Without a terminal it accepts the generated changelog (`YES=1` does the same): read it, fix it in a
   new commit if needed, before step 2. The UI translations come before the bump and the store texts after it ("Beta readiness" above). The changelog is what Play, F-Droid and the GitHub release show.
2. **Internal release** (container): this skill, `make release-internal`. On an upload that passed it sets the local
   tag `internal-<versionCode>` at the built commit and the summary prints
   `github: after testing, on the host: make github-release-beta COMMIT=<sha>` (target from `versionNameSuffix`; an empty suffix, the stable cycle, prints `github-release-beta` first and a second line for `make github-release` after store approval).
3. **GitHub release** (host, maintainer, after testing): that printed line (`scripts/github-release.sh`; `make
   github-release` for production, `github-release-test` for a developer test build, `DRY_RUN=1` checks only). It tags
   exactly the tested commit (`beta-N` / `production-N` / `test-N`, version and changelog read at that commit, so later
   commits change nothing), pushes the branch and the tag, approves the CI deployments and waits for the SignPath
   signing. The Desktop run's `windows-store` job also submits the MSIX to the Microsoft Store: a `beta-N` tag goes, as the
   variable `WINDOWS_STORE_BETA_TARGET` says, to the public submission (`public`), the Beta flight
   (`flight`) or nowhere (`none`, also when unset: the default since 6.0 is in production; switching: `docs/desktop-release.md`, "Microsoft Store"); a `production-N` tag is submitted and **committed** straight to certification (the script prints a `Store:` line; details:
   `docs/desktop-release.md`, "Microsoft Store"). It refuses a commit that is not an ancestor of HEAD, a suffix that does not fit the kind, a missing
   changelog and a tag that already exists. Never run it from a container (it pushes).

The old `make increment-version` / `increment-beta-version` / `increment-test-version` (bump + tag + push in one) are
gone. Give the maintainer step 3's line in the final report; the status entry (section 6) names it too.

`make release-internal` takes the clean HEAD and ships the same version (`version.properties`) to **Google Play
`internal`** (signed `standardGoogleplayRelease` AAB, release status completed, no store texts) and to **TestFlight
internal** (archive on the remote Mac, IPA checks, upload). `scripts/release/release-internal.sh`:

1. takes the release lock (one run per container), runs the preflight (no secrets; every miss is listed with its fix),
   wipes a stale RAM dir of a killed run, decides artifact reuse;
2. decrypts the secrets bundle **once** into a RAM dir: the maintainer touches the YubiKey at the line
   `secrets: decrypting andbible-release-secrets.tar.gpg: touch the YubiKey ...`;
3. runs the **Android branch** (`android.sh`: Gradle `--no-daemon` with `ANDBIBLE_SIGNING_PROPERTIES`, certificate and
   version checks, `fastlane supply --track internal`) and the **iOS branch** (`ios-build.sh` -> `mac/archive.sh`, the
   proven TestFlight route) in parallel; each uploads as soon as its artifact passed its checks;
4. wipes the RAM dir when both have ended (the Mac key volume is detached by the iOS branch), writes the summary.

About 20 minutes. Variants: `PLATFORM=ios` (TestFlight only; `make testflight` is exactly this), `PLATFORM=android`,
`DEST=export` (both build and check, nothing is uploaded: the rehearsal), `DRY_RUN=1` (preflight and plan only).
Secrets, the bundle and what lives where: `docs/release-secrets.md`. Mac basics: skill `ios-mac`.

Chat with the maintainer in Finnish; this file and the status entry are English.

## 1. Prerequisites

The preflight checks all of these and prints each miss with its fix; the host lines name the container's short name.
When one is missing, ask the maintainer to run the host command, and wait. Never look for keys elsewhere, and
never print or cat anything from the bundle or the RAM dir.

- Secrets: `~/.release-secrets/andbible-release-secrets.tar.gpg`. Host: `jailbee mount release-secrets <container> --for 2h`.
  No bundle yet: the maintainer packs it once with `scripts/release/secrets-pack.sh` (four touches, announced one by one)
  and runs the host commands it prints (`docs/release-secrets.md`).
- Android: `fastlane` on `PATH`, and egress to `androidpublisher.googleapis.com`, `oauth2.googleapis.com`,
  `www.googleapis.com`. Host, per host: `jailbee net egress add <host> <container>`. Never add these to the shared
  `.jailbee/config.yaml` (`www.googleapis.com` is an exfiltration path).
- iOS: `~/.ssh-mac/config` (host: `jailbee mount mac-ssh <container>`), `scripts/mac-remote.sh check` answers and no
  other container holds the Mac lock (the run never waits for it; `scripts/mac-remote.sh queue` shows who waits).
- Clean tree: everything committed (tracked and untracked, incl. `kotlin-sword`/`kdom` gitlinks; `docs/superpowers` and
  `app/src/test/roborazzi` are ignored). No override; commit first.
- `version.properties` already holds the version to ship: a new version is `make bump-version` (step 1 above) when
  the maintainer asks for a new release. Play refuses a versionCode it already has; a retry of the same version needs no bump.

## 2. Approval

The maintainer asking for a store step (internal, beta, production, publish) is the approval for one run of that command.
For the internal release that run is the current HEAD to the stores asked for. If the skill was reached from another task, ask the maintainer first. Never upload
again without a new ask; a retry of a failed branch (section 5) is part of the same approval only when the maintainer
asked for it.

## 3. Run

Start the command as a background command, e.g. `make release-internal` (or `make testflight`, `make release-internal
PLATFORM=android`, `... DEST=export`). Tell the maintainer to touch the YubiKey when the decrypt line appears (a PIN may
be asked); the decrypt waits about 15 s for the touch. The terminal shows one line per step, prefixed `[android]` /
`[ios]`, and `[android] PASS` / `[ios] FAIL (rc n); see <log>` at the end of each branch; the full logs are
`.local/release/<versionCode>/{android,ios}/branch.log` (Gradle: `android/gradle.log`, Play: `android/upload.log`).
Do not kill the run casually: the trap stops both branches, detaches the Mac key volume and wipes the RAM dir, but a
half-done upload is then unknown.

## 4. Result and evidence

The summary (terminal and `.local/release/<versionCode>/summary.txt`) has one line per branch: `PASS`, `FAIL` or
`SKIPPED`, version, iOS build number, duration, artifact paths, a `retry:` line per failed branch and the host
reminders. Exit 0 only when every requested branch passed.

- Android: `.local/release/<versionCode>/android/andbible-<versionName>.aab` and `artifact.env` (commit, versionCode,
  versionName, SHA-256); the AAB is checked against the bundle keystore's certificate and `version.properties` before
  upload, and must carry the R8 mapping (`BUNDLE-METADATA/.../proguard.map`; Play de-obfuscates its crash reports with
  it). The build's `mapping-<versionName>.txt` is kept next to the AAB; `scripts/retrace-crash.sh` finds it by the
  map id in a stack trace (`docs/r8-obfuscation.md`).
- iOS: the TestFlight evidence as before in `.local/release/testflight/<build>/` (`summary.txt` last line `result=PASS
  upload` | `result=PASS export` | `result=FAIL <step>`; trust it and the rc). `ios/artifact.env` records the build
  number of this commit, and the kept symbols: `ios/dsym-<build>.tar.gz` (every dSYM of the archive: the app's, which
  holds the statically linked Kotlin framework's symbols too) with its `.uuids`; `DSYM`, `DSYM_SHA256` and `DSYM_UUIDS`
  in `artifact.env`. `archive.sh` packs them before exporting, also on `--reuse`, and fails the build (`FAIL dsyms`)
  rather than ship one whose crashes could never be symbolicated; `ios-build.sh` exits 5 with an ERROR when the
  tarball did not reach the container (`release-internal.sh` shows that as `ios: PASS (dSYMs NOT kept)` with the fetch command, no retry line). `scripts/retrace-ios-crash.sh <report>` reads them
  (`docs/ios-crash-symbolication.md`). The iOS log prints `mac asckey volumes after detach: ...`; if a WARNING says the detach
  failed, run the command it prints (`scripts/mac-remote.sh ssh 'hdiutil detach -force /Volumes/<vol>'`).

## 5. Failures and retry

A failed branch does not stop the other. Retry only the failed one, with the summary's line:
`make release-internal PLATFORM=android|ios` (one new touch). The retry **reuses** the artifact when it was built from
the same commit and version: the AAB (re-verified, no Gradle), or the Mac archive of the recorded build number (fresh
export and checks; when the archive is gone, e.g. after `mac-remote.sh cleanup`, it archives again with a new build
number). A new commit or version bump always rebuilds. A branch that already uploaded is not reused (iOS gets a new
build number; Play would refuse the versionCode).

| Symptom | Fix |
|---|---|
| Preflight lists misses | Do what each line says (host commands go to the maintainer), rerun. Nothing was decrypted. |
| `another release run is active in this container` | A run (or `secrets-pack.sh`) is still going; wait for it. |
| Decrypt failed (no touch in time, "Bad PIN") | Nothing was built or sent; rerun and touch in time. |
| `Play already has versionCode <n>` | The version was already uploaded; the maintainer bumps the version (new commit), then rerun. |
| Play OAuth / 401 / 403 in `android/upload.log` | The service account lost access or the JSON is stale: ask the maintainer (Play Console users and permissions); repack the bundle if the JSON changed. |
| `curl` code `000` for a Play host during upload | Egress was removed mid-run; host: `jailbee net egress add <host> <container>`, retry `PLATFORM=android`. |
| Android `the AAB certificate ... is not the release keystore's` | The build was signed with something else: never upload; check `ANDBIBLE_SIGNING_PROPERTIES` handling in `app/build.gradle.kts`. |
| Gradle failed | Read `android/gradle.log`; fix, commit, rerun `PLATFORM=android`. |
| `result=FAIL upload` (iOS) | Read `upload.log`; ask the maintainer whether the build arrived in App Store Connect. A retry reuses the archive. |
| Mac lock held by another container | The iOS branch fails fast; wait, then `PLATFORM=ios`. Do not `unlock` another container's lock. |
| Version/commit mismatch with `Version.xcconfig` | Stale sync; rerun (the sync regenerates it). |
| K/N link `OutOfMemoryError` (`DevirtualizationAnalysis`, Java heap space) | The Release link runs out of process (`iosApp/project.yml`, Release only: `-Pkotlin.native.disableCompilerDaemon=true -Pkotlin.native.jvmArgs=-Xmx12g`); raise `jvmArgs` there, not the daemon heap. Check the Mac's free memory with `scripts/mac-remote.sh check`; shut booted simulators down first (`scripts/mac-remote.sh cleanup`). |
| `--reuse` exits 3 naming `AndBibleWidgets.appex` | The reused archive predates the widget extension; run without `--reuse` to archive afresh. |
| `IPA check failed: extension-*` / `app-group` | `archive.sh` ad-hoc re-signs the extension with `widgets.entitlements` and the app with `release.entitlements`; the IPA must show the exact App Group `group.org.andbible.ios` on both (`app-group`, `extension-group`), an Apple Distribution authority and no `get-task-allow` on the extension. Read `ipa-entitlements.txt` and `ipa-widgets-entitlements.txt` in the evidence, fix `iosApp/AndBibleWidgets/AndBibleWidgets.entitlements` / the profile, new commit, rerun. |
| Missing iCloud entitlements | `archive.sh` ad-hoc re-signs the unsigned archive with the Release-expanded `iosApp.entitlements`; check `ipa-entitlements.txt`. |
| `-exportArchive` "Copy failed" | openrsync spawns Homebrew rsync from PATH; the export must run with `PATH=/usr/bin:/bin:/usr/sbin:/sbin` (`EXPORT_PATH` in `archive.sh`). |
| Xcode blocked by an orphan "Apple Development: Created via API" cert | Do not add a temporary keychain or provisioning flag to the archive path; revoke the cert via the App Store Connect API (ask the maintainer). |
| `ios: PASS (dSYMs NOT kept)` in the summary | The build is uploaded; do **not** rerun (it would upload a second build). Run the two `scripts/mac-remote.sh fetch ...` lines the summary prints while the Mac archive exists (`artifact.env` carries `DSYM_MISSING=1` until then; add the `DSYM*` lines by hand or rerun nothing). |
| Nonzero rc after the iOS upload step | Read `upload.log` and `summary.txt` first; the upload may have succeeded (`result=PASS upload`). |
| ITMS-9xxxx rejection | Read `upload.log`; fix the app/plist, new commit, rerun. |

## 6. Status entry

After a run that uploaded, add one bullet at the top of the "Next up" list in
`docs/superpowers/status/ios-readiness-status.md` naming both stores, in the shape of the fifteenth build's entry:
"N-th internal release <date>: Play internal <versionName> (versionCode) + TestFlight build <build> (<version>)",
and-bible commit; "Since build N-1:" contents from `git log <previous build's commit>..HEAD`; the latest known gate at that
HEAD ("no gate at this HEAD" is valid); timings from the summary (per branch and total) and the iOS archive timing from
the evidence `summary.txt`; the entitlements check (`checks=`). A branch that failed or was skipped is named as such.
Commit in the `docs/superpowers` submodule, then the gitlink bump in and-bible. Never push.

The same entry rule covers the store events after the internal release: one bullet per event at the top of the same list,
with the date, the event (`beta` promote, `production` promote, `production HOLD` submitted, `publish`, `github-release`
and the `Store:`, `Snap:`, `Flatpak:`, `Apt:` and `Flathub:` lines it printed), the versionCode and the store state from `make release-status`
(e.g. "Play production completed, held; App Store 6.0.<n> WAITING_FOR_REVIEW"). A branch that failed or was skipped is
named as such. A launch's review durations and the Play managed-publishing switch change go into the first-launch entry.

## 7. Cleanup and host reminders

- `scripts/mac-remote.sh cleanup` after an iOS run. The run capture in `.local/mac/<container>/runs/<id>/` (about 490 MB
  with the xcarchive) is scratch: delete it after the status entry. Keep `.local/release/testflight/<build>/` only as long
  as the status entry needs it.
- `.local/release/<versionCode>/`: keep the last two versions' AABs (retries need the latest); delete older ones, but
  keep each version's `android/mapping-<versionName>.txt` (`gzip` it): crash traces of that release need it
  (`docs/r8-obfuscation.md`).
- `.local/release/<versionCode>/ios/dsym-<build>.tar.gz` (+ `.uuids`) is kept **forever**, like the Android mapping: never
  delete it, not with the old versions' AABs and not with `.local/mac/...` or Mac scratch; every TestFlight/App Store
  build's in-app crash reports need the dSYMs of exactly that build, and the Mac's xcarchive is gone after `cleanup`.
- Give the maintainer the summary's `github:` line (step 3 of the release order) for after testing.
- Remind the maintainer of the host lines the summary prints: `jailbee unmount release-secrets <container>` and, after an
  Android run, `jailbee net egress rm <host> <container>` for the three Play hosts; after an iOS run,
  `jailbee net egress rm api.appstoreconnect.apple.com <container>`.
