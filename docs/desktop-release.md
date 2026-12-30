# Desktop release

## Windows

Windows packaging requires Windows x64, JDK 17, Node 24, the Windows SDK desktop tools (MakeAppx and SignTool), and WiX Toolset 3 (3.14 in CI). Build BibleView first with `npm ci && npm run build-production` in `app/bibleview-js`, then run:

```powershell
.\gradlew.bat :desktopApp:packageWindowsZip :desktopApp:packageWindowsMsix :desktopApp:packageWindowsMsi
```

The `packageWindowsMsi` task invokes jpackage with the built app image and the dedicated `packaging/windows/jpackage-resources` directory; the post-image WiX resource assigns `org.andbible.AndBible` to its AndBible shortcuts. The raw icon is staged at `app/resources/andbible.ico` for notification registration. Portable ZIP builds have no installer-created Start menu shortcut, so Windows toast identity and notification delivery are not guaranteed. Verify the installed MSI shortcut and notification delivery on Windows.

The `ui.wxf` resource overrides only JDK 17's UI fragment: `JP_UPGRADABLE_FOUND` selects a single update confirmation instead of the first-install wizard. `AndBibleUI_en.wxl` holds the update text; the target version comes from MSI's `ProductVersion`. Legacy uninstall-key `InstallLocation` is recovered by AppSearch after FindRelatedProducts; new installs also remember their location under `HKCU\Software\AndBible\Installer`. An upgrade whose old location cannot be found falls back to the folder wizard rather than silently moving a custom install. First installs and same-version maintenance retain WiX's stock dialogs. Keep jpackage's `main.wxs`, upgrade removal, per-user scope, and post-image shortcut customization unchanged. Packaging runs `packaging/windows/test-msi-ui.ps1` against the compiled MSI, evaluating its real conditions for upgrade, first install and maintenance. Recheck these conditions and the VM walkthrough when changing JDK/WiX versions.

The versioned zip, MSIX and MSI are in `desktopApp/build/compose/binaries/main/`. The MSI in `main/msi/AndBible-<version>.msi` is the intermediate unsigned jpackage output, not the signed release copy. Use `-PwindowsPackageVersion=<version>` for a test upgrade build; do not reuse a release version for a different payload.

### Reading engines

The Windows distribution uses only the system WebView2 Evergreen runtime. It does not bundle CEF natives or support the retired `andbible.windows.webEngine=kcef` override. Linux KCEF packaging is unchanged. `WebView2Loader.dll` and its licence (from the pinned Microsoft.Web.WebView2 SDK 1.0.4191.47, fetched and SHA-256-verified by `prepareWebView2Loader`) are staged into `resources/webview2/`; the app never downloads a browser on startup. For an offline build pass `-Pandbible.webview2Archive=<local .nupkg>`; it is verified against the same archive digest. Windows resource preparation deletes any old staged `kcef-natives` directory, and app-image/ZIP assertions reject a leftover CEF payload.

The actual Compose window must use Direct3D. Missing/unusable WebView2 shows a localized error with the Evergreen download URL and log path; a different renderer shows a distinct graphics error without suggesting a runtime download will fix it. Both paths close instead of presenting blank reading panes. Exercise the latter with `-Dskiko.renderApi=SOFTWARE`, checking the actual `SOFTWARE_FAST` renderer. A missing-runtime test can point `WEBVIEW2_BROWSER_EXECUTABLE_FOLDER` to an empty test folder. Use separate profiles, inspect the visible dialog, and include only app-owned browser processes in cleanup (not Windows widgets' WebView2).

`compose.interop.blending=true` remains an experimental global Compose dependency. The Windows smoke checks the WebView2 engine log, loader presence, absence of CEF natives, readiness and clean exit. Native visual tests still run in an interactive Windows session; SSH-only windows do not establish correct rendering.

### Identity and signing

The MSIX carries the real Microsoft Store identity by default (the `windowsIdentity` and `windowsPublisher` block in `desktopApp/build.gradle.kts`, the template `desktopApp/packaging/windows/AppxManifest.xml.template`, pinned by `WindowsManifestTest`): Name `SykerSoftware.AndBibleBibleStudy`, Publisher `CN=0BD0F79B-515F-4A81-8416-B8A107ED0154`, PublisherDisplayName `Sykerö Software`, Store ID `9MZ52K1LQRBZ`. `Properties/DisplayName` is the reserved Store name `AndBible: Bible Study`; the Start menu and taskbar name (`uap:VisualElements/@DisplayName`) stays `AndBible`. These are public identifiers, not secrets. `-PwindowsPublisher=<CN=...>` still overrides the publisher (VM test signing with a throwaway certificate of that subject). If Partner Center ever rejects the two different display names, set both to `AndBible: Bible Study`.

CI signs the Windows packages through the [SignPath Foundation](https://signpath.org) program, not with a certificate of its own. The `windows` job in `.github/workflows/desktop.yml` builds and smoke-tests unsigned packages and uploads the zip and MSI as the artifact `andbible-desktop-windows-x64-unsigned`; the `windows-sign` job submits it with `signpath/github-action-submit-signing-request`; SignPath signs `AndBible.exe` inside the zip and the MSI (deep signing) and the MSI itself, and the job then checks that the signatures are present and uploads the signed files as `andbible-desktop-windows-x64`, which the release uses. The MSIX is not sent to SignPath: it is only for the Microsoft Store, which signs submitted packages itself. What is signed is defined in `.signpath/artifact-configuration.xml`; keep it identical to the artifact configuration `windows-desktop` in the SignPath project; the workflow names it explicitly. Only AndBible's own binaries are signed: the bundled JDK runtime and `WebView2Loader.dll` are third-party files (SignPath Foundation policy).

`windows-sign` runs for every non-pull-request run (tags and manual runs) in the GitHub environment `And Bible Builds`; only that job sees the token. The job waits up to three hours for SignPath (malware scan and, for release signing, the approver's manual approval); `scripts/github-release.sh` (`make github-release-beta` etc.) approves the environment deployment, reminds you to approve the SignPath request and reports the result. Configure these in that environment:

| Name | Kind | Value |
| --- | --- | --- |
| `SIGNPATH_API_TOKEN` | secret | API token of the SignPath CI user (submitter of the signing policy) |
| `SIGNPATH_ORGANIZATION_ID` | variable | SignPath organization id |
| `SIGNPATH_PROJECT_SLUG` | variable | project slug, default `and-bible` |
| `SIGNPATH_ARTIFACT_CONFIGURATION_SLUG` | variable | artifact configuration slug, default `windows-desktop` |
| `SIGNPATH_SIGNING_POLICY_SLUG` | variable | default `release-signing` (production certificate, each request approved by hand in SignPath); `test-signing` for SignPath's self-signed test certificate |
| `WINDOWS_MSIX_PUBLISHER` | repository variable (read by the `windows` build job, not the environment) | optional override of the MSIX `Publisher` (`-PwindowsPublisher`); obsolete for releases, because the default is the Store publisher, and can be deleted |

The MSIX `Publisher` must match the Partner Center publisher for a Store submission, which the default does; Microsoft re-signs the package, so it needs no SignPath signature. A sideloaded MSIX would instead need a signature whose certificate subject equals `Publisher`; AndBible does not publish one.

For local signing outside CI, set `ANDBIBLE_WIN_CERT` to a PFX file path and `ANDBIBLE_WIN_CERT_PASSWORD` to its password; packages are unsigned if both are absent. Never commit a certificate or password. Signing requires an RFC 3161 timestamp, by default `http://timestamp.digicert.com`; override it with `-PwindowsTimestampUrl=<url>`. Timestamp failure fails the build. For a disposable self-signed certificate in the isolated test VM only, `-PwindowsTestSigning=true` disables timestamping; never use it for a release. Trust a self-signed test certificate only in that VM.

### Installation and updates

MSIX and MSI are intended to use the real `%APPDATA%\\AndBible` data directory, not an MSIX private LocalCache. Both can be installed simultaneously and have separate Start menu entries, but share that directory and the single-instance lock; only one instance should run at a time. Uninstall removes the program, not the user's data. Verify upgrade, coexistence and uninstall behavior on a Windows VM before release; these are not claims that the live checks have already passed.

Windows reserves the `.ttf` association in MSIX and the SDK rejects it. Install fonts through AndBible's in-app font import instead. Other registered file associations should be verified in Explorer.

Store distribution uses Store updates. Eligible GitHub MSI builds can, with consent, notify users of a newer version and open its GitHub release page. They do not install updates automatically.

### Microsoft Store

AndBible for Windows is in the Microsoft Store as **AndBible: Bible Study** (Store ID `9MZ52K1LQRBZ`, publisher Sykerö Software). The first publication was made **by hand** in Partner Center (listing, age rating, capability justifications, certification notes: `packaging/windows/store/partner-center.md`; listing text and screenshots: `packaging/windows/store/`). Every later release is submitted by CI from the existing `andbible-desktop-windows-x64-msix` artifact.

**Channels.**

| Tag | Store target | Committed? |
| --- | --- | --- |
| `beta-*`, `WINDOWS_STORE_BETA_TARGET=none` or unset (the default) | none: the job skips with a log line and is green | no submission |
| `beta-*`, `WINDOWS_STORE_BETA_TARGET=public` | the public (main) submission, for everyone | yes: goes live after certification, no click |
| `beta-*`, `WINDOWS_STORE_BETA_TARGET=flight` | package flight "Beta" (a known user group) | yes: goes live for the group after certification, no click |
| `production-*` | production submission for everyone | yes: goes live after certification, no click (since 6.0 is in production, 2026-12-19; before that it was an uncommitted draft) |
| `test-*`, pull requests, manual runs | none | no Store job |

**Beta target.** `WINDOWS_STORE_BETA_TARGET` (`public`, `flight` or `none`) decides where a `beta-*` tag goes. **Unset means `none`**, the safe default: 6.0 is in production (2026-12-19), so beta tags no longer touch the Store and only `production-*` tags are submitted. With `none` the job's first step logs `Skipping the Microsoft Store: ...`, every other step is skipped and the job is green; the beta tag still builds and attaches its release assets as before. Any other value fails the job. For a future development cycle: `public` makes every beta tag update the public Store version (the setting used from 2026-11-29 until 6.0), `flight` sends it to the Beta flight (create the known user group and the flight below, set `WINDOWS_STORE_BETA_FLIGHT_ID`, then set the variable); nothing else changes. A public beta is guarded like production: the job fails, and deletes nothing, when the main submission has a pending submission (for example one still in certification). A production tag after a `flight` beta (or when the Store already has that package version) commits a publish of a duplicate package; if Partner Center refuses it, delete the failed pending submission in Partner Center and move the flight package to production by hand.

Host command (the maintainer runs it, the container cannot write GitHub variables; the variable lives in the environment "And Bible Builds" as the Configuration table says, and `-e` selects it):

```bash
gh variable set WINDOWS_STORE_BETA_TARGET --body none -R AndBible/and-bible -e "And Bible Builds"   # or: gh variable delete WINDOWS_STORE_BETA_TARGET -R AndBible/and-bible -e "And Bible Builds"
```

If the variable was set at repository level instead, drop `-e "And Bible Builds"`. `gh variable list -R AndBible/and-bible [-e "And Bible Builds"]` shows where it is.

**Beta flight group** (needed only for the `flight` target). In Partner Center: Customers -> known user groups -> "AndBible beta testers" (personal Microsoft account emails, up to 10,000; managed by hand), and the product's Package flights -> "Beta" targeting that group. A flight member receives whichever of the flight and production packages has the higher version; versionCodes only grow, so the newest tag wins.

**The `windows-store` job** (`.github/workflows/desktop.yml`, after `windows`; pinned test: `WindowsStoreWorkflowTest`) runs in the environment "And Bible Builds" and only for `beta-*` and `production-*` tags (for a beta tag with target `none` or unset, only step 1 runs):

1. checks that the variables exist (a missing one fails the job, it never skips), that `WINDOWS_STORE_BETA_TARGET` is `public`, `flight`, `none` or unset, and decides whether to submit at all (a beta tag with `none` or unset: log line, output `submit=false`, all later steps skipped, job green);
2. checks that the artifact holds exactly one MSIX whose manifest identity, publisher, `Sykerö Software`, and version `<versionMajorMinor>.<versionCode>.0` match `version.properties` at the tag, and that the tag kind matches `versionNameSuffix` (production empty; a beta tag accepts empty, because production reuses the beta's commit, or the old `-beta`);
3. installs the Microsoft Store Developer CLI (`msstore`, pinned release `v0.4.4`, zip SHA-256 verified), configures it from the environment and then turns its telemetry off;
4. refuses to continue if the target (the flight, or the main submission for `production-*` and a public beta) already has a pending submission (`msstore publish` would delete it), or if the product has no published submission yet;
5. for `production-*` only, after the pending check: reads the submission (`msstore submission get`, parsed as JSON) and, when it is the last published one and an `applicationPackages` entry (not `PendingDelete`) has the MSIX version (a public beta already published this commit), skips the submission; the step `Already published by beta-<n>` then succeeds and prints `Production version already public (published by beta-<n>)`, which `scripts/github-release.sh` reports as `Store: production version already public (...)`. With the `flight` target nothing is public yet, so production submits as usual; if Partner Center refuses the duplicate version, use "move flight package to production" by hand in Partner Center; Any error or missing field means no skip: the job submits as usual;
6. `beta-*` to the flight: `msstore publish <msix> --appId 9MZ52K1LQRBZ --flightId <flight>`; `beta-*` public: `msstore publish <msix> --appId 9MZ52K1LQRBZ` (committed); `production-*`: `msstore publish <msix> --appId 9MZ52K1LQRBZ` (committed, straight to certification). The new submission is created from the last published one (listing, screenshots, notes);
7. removes the CLI's credentials and caches (`always()`).

The job is independent of `windows-sign` and `release-assets`: a Store failure never fails or delays the GitHub release. `scripts/github-release.sh` approves the environment deployment (normally one approval covers `windows-sign` and `windows-store`, which wait at the same moment; if `windows-store` stays waiting, approve it in the run's page) and prints the outcome after the signing wait: `Store: beta not submitted (...)` (target `none` or unset), `Store: public beta submitted and committed (...)` or `Store: Beta flight submitted (...)` (the script reads `WINDOWS_STORE_BETA_TARGET` from the environment; unset means none; an unreadable variable, which `gh` also reports for a variable that is not set, gives a neutral line naming all three targets), `Store: production submission committed (...; status in Partner Center: <link>)`, or a warning with the run URL. It never changes the script's exit status.

**Configuration** in the environment "And Bible Builds" (Settings -> Environments):

| Name | Kind | Value |
| --- | --- | --- |
| `WINDOWS_STORE_CLIENT_SECRET` | secret | key of the Entra application below; **expires 2028-11-28** |
| `WINDOWS_STORE_TENANT_ID` | variable | `cc795d1c-82ad-41c1-8615-b4d25bd42ec8` |
| `WINDOWS_STORE_SELLER_ID` | variable | `97407410` |
| `WINDOWS_STORE_CLIENT_ID` | variable | `320c931d-1f6f-4283-9fa3-aafb28f950da` |
| `WINDOWS_STORE_BETA_TARGET` | variable | `public`, `flight` or `none` (unset = `none`); where `beta-*` tags go |
| `WINDOWS_STORE_BETA_FLIGHT_ID` | variable | the Beta flight's ID (Partner Center, package flight page); needed for `beta-*` only while the target is `flight` |

The product ID `9MZ52K1LQRBZ` is a constant of the workflow. Only the submit step receives the secret.

**Entra application `andbible-store-ci`.** Partner Center -> Account settings -> User management -> Azure AD applications -> Add Azure AD application (tenant `cc795d1c-82ad-41c1-8615-b4d25bd42ec8`, created and associated on 2026-11-28 for Store automation), role **Manager** (the Submission API documentation requires it; Developer can be tried later). Client ID above, reply URL `https://andbible.org` (unused).

**Rotating the key** (before 2028-11-28): Partner Center -> Account settings -> User management -> the application -> Add new key -> copy the secret once -> update the GitHub secret `WINDOWS_STORE_CLIENT_SECRET` in the environment -> run the next beta release to check it -> delete the old key in Partner Center.

**Failures and what to do.**

- *Version already uploaded* (the Store refuses a package version it already has): bump the version (`make bump-version`) and release again; a failed submission after the upload is retried with a new version, not the same tag.
- *Pending production or public submission* (the job fails naming it; typically the previous one still in certification: wait, then re-run; or a draft made by hand): publish or delete the draft in Partner Center, then re-run the job (Actions -> Desktop -> the tag's run -> Re-run failed jobs). The job never deletes a submission.
- *Pending Beta flight submission*: wait for its certification, or delete it in Partner Center, then re-run the job.
- *Certification pending or failed*: the job only reports that the submission was accepted for certification; read the result in Partner Center.
- *Missing variable or secret*: add it to the environment and re-run the job.
- *Product not yet published*: the first publication is manual (see above).

The CLI and the job have not been run against the live Store before the first `beta-*` tag after the first publication; that run (M4 of the deployment plan) is the first real test, and fixes follow as new commits.

#### Store listing (texts and screenshots)

The listing (description, short description, release notes and desktop screenshots of every language) is updated by the
manually started workflow **Microsoft Store listing** (`.github/workflows/ms-store-listing.yml`, script
`scripts/release/ms_store_listing.py`, pinned test: `MsStoreListingWorkflowTest`). It replaces the Partner Center CSV
import, which is now only a fallback (`packaging/windows/store/README.md`).

Sources:

- texts: `packaging/windows/store/translations/<play-locale>.yaml` (`description`, `short_description`, `release_notes`;
  `en-US.yaml` is the English source, 46 other languages);
- fixed fields, the same in every language: the English column of `packaging/windows/store/listing.csv` (Title,
  ShortTitle, SortTitle, VoiceTitle, DevStudio, CopyrightTrademarkInformation, AdditionalLicenseTerms, SearchTerm1-7 as
  keywords). The Features rows are English and go only to the English listing;
- screenshots: `store-screenshots/windows/<lang>/NN-*.png` (1920x1080). The folder is looked up by the Play code
  (`fi-FI`), the Store code (`fi-fi`) or the short code (`fi`); a language without a folder gets `windows/en/`.

Play codes map to Partner Center listing codes in `scripts/release/store_locales.py` (`MS_STORE_LOCALES`); all 47 are
Store languages (`iw-IL` -> `he-il`, `no-NO` -> `nb-no`, `sr` (Cyrillic) -> `sr-cyrl-rs`, the rest lowercase with a
region, e.g. `fi-fi`). An existing listing under another code of the same language (`en` instead of `en-us`) is updated
in place.

The workflow has two jobs. `build-listing` (no environment, no credentials) runs the unit tests and the dry run
(`ms_store_listing.py build`: all languages present, description <= 10000, short description <= 1000, release notes
<= 1500, no word "beta", screenshot sizes) and uploads the payload (`listing.json`, `images.zip`) as the artifact
`store-listing`; its summary lists every language with its text lengths and screenshot folder. `update-listing` runs in
the environment "And Bible Builds" (the same approval and credentials as `windows-store`; only its last step sees the
secret; the seller ID and the `msstore` CLI are not needed) and calls the submission API directly:

1. refuses when the product has a pending submission (one at a time, e.g. a release still in certification) or no
   published one; it never deletes or changes a submission it did not create in the same run;
2. creates a new submission, which the API clones from the last published one (packages, pricing, properties, age
   rating, certification notes stay);
3. replaces only `listings`: per language the texts and fixed fields above, old desktop screenshots `PendingDelete`,
   new ones `PendingUpload` (logos and other image types stay; listing languages outside our 47 stay as they are). When the
   submission holds several listings for one language (`en` and `en-us` after a CSV import), each gets the same texts and
   screenshots (same file names, one zip entry each), and the read-back check covers every one of them;
4. uploads `images.zip` to the submission's upload URL, reads the submission back and logs one line per language
   (`ok`, or `MISSING`/`DIFFERS`, which fails the run);
5. by `mode`: `draft` leaves the submission uncommitted and prints its id; `submit` commits it and waits until the Store
   accepts it for certification (PreProcessing); `commit-draft` commits the draft named by `submission_id`, after
   checking that it is the product's pending submission and that its listings (texts and screenshot counts) equal what
   this repository builds; `fill-draft` writes the listing into the product's *existing* pending submission named by
`submission_id` (refused unless it is the pending one): it GETs it, merges the listing into the keys the submission
already has (case-insensitive, no second key per language), uploads `images.zip` to the submission's own upload URL,
PUTs and reads back. It never commits and never deletes (the submission is not ours; a failure leaves it as it is). Use
it when languages were added by hand in Partner Center: listings the API writes for languages the last published
submission lacks show there as "Removed" (opt-out). Reload Partner Center afterwards, then press Submit there or run
`commit-draft`.

**New listing languages (one-time, done 2026-12-19 for 6.0.1295).** Partner Center shows a language's listing only
when the package declares the language (`<Resource Language>` in the MSIX manifest, generated from
`scripts/release/ms_store_locales.json`) **and** the language is opted in for the submission. Listings the API writes
for a language that the last published submission lacks are kept, but Partner Center lists the language as "Removed"
with an "Add" action. What worked: run `mode=draft`, click "Add" for each language in that draft in Partner Center,
let Partner Center finish processing the submission (a commit that is still processing answers a PUT with HTTP 409
"being processed"), then the languages showed as complete with the API's texts and screenshots; Submit in Partner
Center. Once the languages are in a published submission, later runs need only `draft` + `commit-draft`.

A failure after step 2 and before the commit call deletes the submission this run created (also when the run is
cancelled). Once the commit call was sent the submission is never deleted, even if the call failed: it may already be in
certification. The delete is retried on HTTP 5xx or a network error (4 attempts, 3/6/9 s backoff); only the cancel path is quick. Creating and committing are sent once, never retried (a lost answer can hide a success); if the create
answer is lost, the error names the product's pending submission so it can be deleted by hand. A `commit-draft` run
runs `build-listing` too and rebuilds the payload from the repository (give it the same `languages` as the draft run);
it commits only when the read-back check passes against the pending submission. That proves the submission holds this
repository's listing, so a submission someone else made, or a draft edited in Partner Center, is refused.

A new language's listing is seeded with the unmanaged fields of the English listing (privacy policy, website, support
contact, hardware, ...), not its images. Submissions this tool creates get a `friendlyName` starting with
`andbible-listing-tool` as a label only (the Store generates that field; nothing relies on it). Cancelling the run (or
the 45-minute timeout) makes Python delete the submission it created: it receives SIGINT and SIGTERM directly, ignores
further cancel signals while it deletes (short timeout, one retry, to finish before the runner's SIGKILL), and writes
`apply.log` itself without the masked upload URL; the summary is a separate `always()` step.

**A pending listing draft, or a listing submit still in certification, blocks the next `production-*` tag's
`windows-store` job** (one pending submission per product). Commit the draft with `commit-draft` or delete it in Partner
Center before tagging, and tag only after a submitted listing update was published.

When to run it: after the listing texts or the Windows screenshots changed, and only while no submission is pending
(after a `production-*` tag, wait until that submission is published). Host commands:

```bash
gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=draft                  # all languages, uncommitted
gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=draft -f languages=fi-FI,de-DE
gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=commit-draft -f submission_id=<id from the draft run>
gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=fill-draft -f submission_id=<pending id>   # fill an existing pending submission, uncommitted
gh workflow run ms-store-listing.yml -R AndBible/and-bible -f mode=submit                 # straight to certification
```

Approve the "And Bible Builds" deployment in the run's page (or `gh run watch`). Review a draft in Partner Center but do
not edit it there: an edit in Partner Center ends API control of the submission (then finish or delete it by hand). The
uploaded screenshots are processed at commit, so a draft may show the new texts before the new images. To drop a draft,
delete the submission in Partner Center.

Not verified against the live Store yet (no credentials in the container): the first draft run, after 6.0.1294 is
certified, is the real test. Open question it answers: the MSIX declares only `en-us`, so the other 46 are "additional"
listing languages; the documentation does not say whether the API accepts them for such a package. The per-language log
shows it (a dropped language fails the run and deletes the draft).

### winget submission

`packaging/winget/manifests/a/AndBible/Desktop/6.0.1230/` is an **unpublishable template**: its URL is a future-release placeholder and its all-zero SHA256 is not an installer hash. After publishing the actual signed MSI to a stable public release URL, copy the manifests into the target version directory, update all `PackageVersion` values, replace `InstallerUrl` with that exact release asset URL, and replace `InstallerSha256` with the SHA256 of the downloaded release MSI (`Get-FileHash -Algorithm SHA256 <file>`). Confirm publisher, identifier, license and metadata against the actual release.

Run `winget validate --manifest <version-directory>` on Windows and resolve all errors. Then follow the current microsoft/winget-pkgs contribution instructions to submit the three manifests in a PR; validation alone does not publish anything. No public PR has been made.

## Linux

On Linux x86-64, JDK 17 and Node 24, build the packages with:

```sh
./gradlew -PdesktopReleaseKind=test :desktopApp:packageDeb :desktopApp:desktopTarball :desktopApp:packageAppImage
```

**Class path in one jar (Linux).** Packaging moves the app image's `app.classpath` lines into the manifest of `lib/app/andbible-classpath.jar` and leaves one line in `lib/app/andbible.cfg`. jpackage's Linux launcher sends the cfg's data to itself through a pipe and reads it with one unchecked `read()` ([JDK-8380085](https://bugs.openjdk.org/browse/JDK-8380085)), so with the full class path (about 17 kB) it segfaulted when new pipes were small ([#4348](https://github.com/AndBible/and-bible/issues/4348)). The step (`desktopApp/packaging/linux/java/net/bible/packaging/LinuxClasspathJar.java`) runs for the app image (tarball, AppImage, snap, Flatpak) and for the `.deb`, and fails the build if the class path is back in the cfg, the cfg is over 1536 bytes (paths expand in the launcher's data, which must fit a 4096-byte pipe), the jar names a missing file or the finished tarball or `.deb` lacks the jar as `-rw-r--r--`. Command-line arguments go through the same pipe, which packaging cannot help: opening many files at once can still crash on a small pipe. It can be removed once the bundled JDK has the JDK-8380085 fix (in December 2026 only OpenJDK mainline had it). Windows is unchanged. In the packaged app `java.class.path` names only that jar.

### Flatpak repository (flatpak.andbible.org)

[AndBible/flatpak](https://github.com/AndBible/flatpak) publishes the official signed Flatpak repository at
<https://flatpak.andbible.org>. It serves `org.andbible.AndBible` on the `stable` branch for x86-64, using the
`org.freedesktop.Platform//26.08` runtime. It does not publish beta or test builds.

| | Own repository (in use after setup) | Flathub (parked) |
|---|---|---|
| Manifest | [AndBible/flatpak](https://github.com/AndBible/flatpak) | [packaging/flatpak/](../packaging/flatpak/README.md) in `and-bible` |
| Built from | the release tarball | source, offline |
| Switch | `FLATPAK_REPO_ENABLED` | `FLATHUB_ENABLED` |
| Script output | `Flatpak: ...` | `Flathub: ...` |

The Flathub manifest is kept in case Flathub's generative AI policy changes. A future move to Flathub can keep the
app ID and data. Users would still need to switch remotes: uninstall without `--delete-data`, then install from Flathub.

**Release flow.** On a `production-<versionCode>` tag, the Desktop workflow's `release-assets` job uploads
`andbible-desktop-<tag>-linux-x64.tar.gz` to the draft GitHub release after Windows signing and publishes the release.
With the `and-bible` repository variable `FLATPAK_REPO_ENABLED` set to `true`, the host's `scripts/github-release.sh`
waits up to 30 minutes for the tarball to appear on the published release. If the Windows signing waiter failed, it
checks once. It then dispatches `publish.yml` in `AndBible/flatpak` with the tag, using the maintainer's `gh` login.
Ctrl-C at any wait before the `Flatpak:` line skips the Flatpak dispatch. If you skipped it, once the tarball is published
run `gh workflow run publish.yml -R AndBible/flatpak -f tag=<tag>` to dispatch it manually.
The host needs Perl to enforce time limits on these optional GitHub calls.
`Flatpak: <run URL>` is a dispatch receipt, not a deployment result. If dispatch returns no receipt, a matching run
found in Actions is labeled `possible run` because the list can lag. If no unique match can be located, the script
prints `Flatpak: started; see https://github.com/AndBible/flatpak/actions`. If the switch is off or unset, it prints
`Flatpak: disabled (FLATPAK_REPO_ENABLED not true)`. If the switch cannot be read, it warns and prints the manual
command. No Flatpak failure changes the GitHub release's exit status.

`publish.yml` first verifies the tarball digest against GitHub's release metadata and requires its build attestation:
`desktop.yml` in this repository must have built it from the release tag. If that fails, nothing is published and the live
site stays as it is. It then repackages the same tarball, signs the OSTree repository, smoke-tests installation and
startup, and deploys to GitHub Pages. The signed site retains only the latest build and
no static deltas, and must fit within 900 MB. A daily `check.yml` is a backup: it dispatches a publish if the live site
is behind the highest complete production versionCode. GitHub may disable that schedule after 60 days without
repository activity; manual and host dispatch of `publish.yml` still work. To restore the schedule on the host:

```bash
gh workflow enable check.yml -R AndBible/flatpak
```

**One-time setup and recovery (maintainer, on the host):**

1. The dedicated signing key was created on 2026-12-23. The maintainer keeps the encrypted private key,
   `andbible-flatpak-signing-key.asc.gpg`, in their own backup. Its recovery requirements and fingerprint are in
   [Release secrets](release-secrets.md#flatpak-repository-signing-key). The public half is
   `keys/andbible-flatpak.asc` in `AndBible/flatpak`.
2. Push the prepared `AndBible/flatpak` `main` branch. The first push starts a run expected to fail at **Select the
   release** because the site does not yet have a certificate.
3. From the host's `and-bible` checkout, configure the `signing` environment to allow only `main`, then decrypt the
   backup copy directly into its GitHub secret (requires the maintainer's YubiKey):

   ```bash
   gh api -X PUT repos/AndBible/flatpak/environments/signing --input - <<< '{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}'
   gh api -X POST repos/AndBible/flatpak/environments/signing/deployment-branch-policies -f name=main
   gpg --decrypt /path/to/andbible-flatpak-signing-key.asc.gpg | gh secret set FLATPAK_GPG_PRIVATE_KEY -R AndBible/flatpak --env signing
   ```

4. DNS is already configured. In the repository's Pages settings choose **GitHub Actions** as the source and set
   `flatpak.andbible.org` as the custom domain.
5. Bootstrap with `gh workflow run publish.yml -R AndBible/flatpak -f force=true`. This initial run skips the live
   version check and selects the highest complete production release. When the certificate is ready, enable **Enforce
   HTTPS** and check `https://flatpak.andbible.org/version.txt`.
6. On a real Linux desktop, run `flatpak install --user https://flatpak.andbible.org/andbible.flatpakref` and
   `flatpak run org.andbible.AndBible`. Verify Bible rendering, module download, opening a backup through the system
   file dialog, and sync credentials surviving a restart.
7. Only after the site is live and the install works, enable host dispatch with
   `gh variable set FLATPAK_REPO_ENABLED -R AndBible/and-bible --body true` and publish the user docs.

**Rollback.** On the host, disable the backup check and dispatch the older production tag explicitly:

```bash
gh workflow disable check.yml -R AndBible/flatpak
gh workflow run publish.yml -R AndBible/flatpak -f tag=production-<older-versionCode> -f force=true
```

Replace `production-<older-versionCode>` with the actual tag. Clients receive the rollback on update. Re-enable
`check.yml` only after a fixed release is live; until then avoid pushes to `main` that could publish the newest release
again.

**Limits.** GitHub Pages limits a site to 1 GB and has a soft bandwidth limit of 100 GB per month. If downloads run into
that limit, move the repository files to external object storage behind the same domain and retain the signing key so
clients can keep using their existing remote.

| Symptom | Action |
|---|---|
| Publish refused as a downgrade | Compare the requested versionCode to `version.txt`. Publish the newer release; use `force=true` only for a deliberate rollback or bootstrap. |
| Signing key missing or does not match the public key | Restore the correct secret from the offline backup and verify it against the committed public key. Do not replace the public key to make a run pass. |
| Site exceeds 900 MB | Inspect the build and confirm it retains only the latest build with no static deltas. Move off Pages if the required payload no longer fits. |
| Live site unreadable (e.g. timeout, TLS or HTTP 5xx) | Restore connectivity or fix DNS, HTTPS, or Pages. Retry normally; only a 404 means the site is not published yet. |
| Tarball missing or release still a draft | Check the Desktop run's `windows-sign` and `release-assets` jobs. Once the tarball is published, run `gh workflow run publish.yml -R AndBible/flatpak -f tag=<tag>` on the host with the actual tag. |

### Apt repository (deb.andbible.org)

[AndBible/deb](https://github.com/AndBible/deb) publishes the official signed apt repository at
<https://deb.andbible.org>: suite `stable`, component `main`, architecture `amd64`, package `andbible`. It serves the
`.deb` of the GitHub release unchanged, for production releases only. Supported and smoke-tested: Ubuntu 24.04,
Ubuntu 26.04 and Debian 13. The package's `Depends` uses the `t64` library names of its Ubuntu 24.04 build host, so
Ubuntu 22.04, Linux Mint 21 and Debian 12 cannot install it; they use the snap, Flatpak or AppImage.

**Release flow.** The same as for the Flatpak repository, with these names:

| | Apt | Flatpak |
|---|---|---|
| Repository | `AndBible/deb` | `AndBible/flatpak` |
| Release asset | `andbible-desktop-<tag>-amd64.deb` | `andbible-desktop-<tag>-linux-x64.tar.gz` |
| Switch in `and-bible` | `APT_REPO_ENABLED` | `FLATPAK_REPO_ENABLED` |
| Script output | `Apt: ...` | `Flatpak: ...` |
| Environment secret | `APT_GPG_PRIVATE_KEY` | `FLATPAK_GPG_PRIVATE_KEY` |

`scripts/github-release.sh` handles Apt right after Flatpak. The switches are independent, and a failed Flatpak dispatch
does not stop Apt, but Ctrl-C during the Flatpak wait also skips Apt. They share one 30-minute wait for their release
assets; if Flatpak uses all of it, Apt checks once. To dispatch by hand once the package is published:
`gh workflow run publish.yml -R AndBible/deb -f tag=<tag>`. No Apt failure changes the GitHub release's exit status.

`publish.yml` checks the package against GitHub's digest and its own name, architecture and version, and requires its
build attestation: `desktop.yml` in this repository must have built it from the release tag. It then signs the metadata,
installs, upgrades, starts and removes the app in clean containers of the three supported systems, and deploys to GitHub
Pages. The site keeps the selected and the previous release, about 614 MB together, and must fit within 900 MB. A daily
`check.yml` is the backup; if GitHub disables its schedule, run `gh workflow enable check.yml -R AndBible/deb`.

**One-time setup (maintainer, on the host):** The empty repository `AndBible/deb`, the DNS record
(`deb.andbible.org` CNAME `andbible.github.io`), GitHub Actions as the Pages source, the custom domain and its certificate
were in place on 2026-12-23. Check with `gh api repos/AndBible/deb/pages`. The whole setup below was
completed that day and the repository is live; the steps are kept for recovery.

1. Push the prepared `main` branch, before storing the secret. The push starts a run that is expected to fail at **Sign and
   assemble the site**, because the secret is missing. With the secret in place it would publish at once.

   ```bash
   git -C .local/repos/deb remote add origin git@github.com:AndBible/deb.git
   git -C .local/repos/deb push -u origin main
   ```

2. Allow the `signing` environment only for `main`:

   ```bash
   gh api -X PUT repos/AndBible/deb/environments/signing --input - <<< '{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}'
   gh api -X POST repos/AndBible/deb/environments/signing/deployment-branch-policies -f name=main
   ```

3. Store the secret (requires the maintainer's YubiKey), then move the encrypted key file to your own backup. It is the
   only readable copy, see [Release secrets](release-secrets.md#apt-repository-signing-key).

   ```bash
   gpg --decrypt .local/release/andbible-apt-signing-key.asc.gpg | gh secret set APT_GPG_PRIVATE_KEY -R AndBible/deb --env signing
   ```

4. Bootstrap with `gh workflow run publish.yml -R AndBible/deb -f force=true`. `force` skips the live version check and
   publishes only the newest release. When it is live, enable **Enforce HTTPS**
   (`gh api -X PUT repos/AndBible/deb/pages -F https_enforced=true`) and compare the published package with the release:

   ```bash
   curl -fsS https://deb.andbible.org/version.txt
   curl -fsSL https://deb.andbible.org/dists/stable/main/binary-amd64/Packages | grep -E '^(Filename|Size|SHA256):'
   curl -fL https://deb.andbible.org/pool/main/a/andbible/andbible_<version>_amd64.deb | sha256sum
   ```

   **Stop here if Pages rejects or truncates the 307 MB file** (the deployment fails, or the size or digest differs).
   Pages served it correctly on 2026-12-23. If that ever changes, move the files to other storage behind the same domain.
5. Publish once more without `force`, so that the site also holds the previous release:
   `gh workflow run publish.yml -R AndBible/deb`. This is also the first run that tests an upgrade.
6. On a real Debian or Ubuntu desktop, follow the setup on <https://deb.andbible.org> and start the app from the menu.
7. Only then run `gh variable set APT_REPO_ENABLED -R AndBible/and-bible --body true` and publish the user docs.

**Rollback.** apt does not downgrade by itself: users who already have the bad version keep it until they run
`sudo apt install andbible=<version>`. A fixed higher release is therefore the normal answer. To stop more users from
getting the bad release meanwhile, withdraw it: add its versionCode to `withdrawn.txt` in `AndBible/deb` and push to
`main`. The push publishes the highest build that is left, and the bad one is never published again, not even as the
previous version. The switches stay on, and the fixed release is published in the normal way. A GitHub release here is
immutable, so its package cannot be deleted instead. Details:
[Roll back](https://github.com/AndBible/deb#roll-back) in the repository's README.

**After a publish.** GitHub Pages serves the previous `InRelease` from its cache for some minutes. The job keeps the
live index files, so `apt update` still works then. After two publishes within minutes, or one with
`force=true`, `apt update` may fail for a few minutes.

**Limits.** apt has no delta updates, so every install and update downloads 307 MB. The soft Pages limit of 100 GB per
month is about 325 downloads. Beyond that, move the files to external storage behind the same domain and keep the key.
The symptom table of the Flatpak repository above applies here too, with the package in place of the tarball.

### Flathub

The parked Flathub manifest uses the freedesktop 25.08 runtime, OpenJDK 17 and Node 24. For its offline source build
and pinned source lists, see [packaging/flatpak/README.md](../packaging/flatpak/README.md).

**Status: parked (decided 2026-12-19).** The maintainer does not submit to Flathub for now. Flathub's [Generative AI policy](https://docs.flathub.org/docs/for-app-authors/requirements#generative-ai-policy) forbids AI-generated or AI-assisted content in manifests, and the first submission, [flathub/flathub#11691](https://github.com/flathub/flathub/pull/11691), was closed. The manifest in `packaging/flatpak/` is AI-assisted and cannot be submitted as is: Flathub needs a human-written manifest. It waits for a policy change or a volunteer. The `flatpak-sources` and `flatpak` build jobs, the `flathub-update` job, `scripts/github-release.sh` approval waiter and result line are all skipped (on every run and tag, not failed) while the repository variable `FLATHUB_ENABLED` is not `true` (the release script then prints "Flathub: disabled (FLATHUB_ENABLED not true)").

**To re-enable:** set the repository variable `FLATHUB_ENABLED` to `true` (Settings > Variables) and the environment secret `FLATHUB_REPO_TOKEN` of "And Bible Builds", after a human-written manifest has been accepted by Flathub.

The first submission to Flathub is manual (`packaging/flatpak/README.md`, "Flathub submission"). After Flathub accepts it and `flathub/org.andbible.AndBible` exists, every `beta-*` and `production-*` tag updates that repository from CI.

**The `flathub-update` job** (`.github/workflows/desktop.yml`, after `flatpak`, so the offline build of exactly this commit passed; pinned test: `FlathubWorkflowTest`) runs in the environment "And Bible Builds" and only for pushed `beta-*` and `production-*` tags, never for `test-*` tags, pull requests or manual runs:

1. clones `flathub/org.andbible.AndBible` on the base branch (`beta` for `beta-*`, `master` for `production-*`);
2. runs `packaging/flatpak/flathub-update.sh`, which copies the manifest, `gradle-sources.json`, `node-sources.json`, `flathub.json` and the `andbible` launcher, pins the application source to `tag: <tag>` plus `commit: <sha>`, and sets the `kotlin-sword` and `kdom` pins to the gitlinks of that commit (it fails when they are missing inside a git work tree; test: `bash packaging/flatpak/test-flathub-update.sh`);
3. ends successfully with "already up to date" when nothing changed, otherwise pushes the branch `update-<tag>` (a re-run replaces it) and opens, or reuses, a pull request against the base branch;
4. asks GitHub to auto-merge it (`gh pr merge --auto --squash`) once Flathub's test build passes. Flathub removed its own `automerge-flathubbot-prs` flag in 2024, so this only works when the repository allows auto-merge for that credential; when it does not, the step prints a warning and the pull request waits for **one merge click**.

**Approval.** The job runs in the approval-gated environment "And Bible Builds" but asks for approval only after the `flatpak` build (up to two hours), long after the Windows jobs were approved. `scripts/github-release.sh` therefore starts a second background waiter, `approve_flathub_deployment`, for `beta-*` and `production-*` tags, which approves the pending deployment when the `flathub-update` job turns to `waiting` (up to 4 hours; it never changes the exit code). If the script was stopped earlier, approve the job by hand in the run's page (Review deployments).

`scripts/github-release.sh` prints `Flathub: <pull request url> (beta|stable)` at the end of a release, plus a hint when the merge click is needed, or a warning when the job failed. Neither changes the exit code: the GitHub release never depends on Flathub, and no other job needs `flathub-update`.

**Token.** Environment secret `FLATHUB_REPO_TOKEN` in "And Bible Builds": a fine-grained personal access token whose only repository is `flathub/org.andbible.AndBible`, with Contents (read and write) and Pull requests (read and write). It is visible only to the last step of the job. Expires: **<expiry date: fill in when the token is created>**; create a new one before that date and replace the secret. If the Flathub organisation refuses fine-grained tokens, use a token on the maintainer's fork and open a cross-fork pull request (`--head <owner>:update-<tag>`); the script is the same.

**Failures and what to do.**

| Symptom | Cause | Action |
| --- | --- | --- |
| Step fails at once: "FLATHUB_REPO_TOKEN is not set" | secret missing or empty | add it to the environment, re-run the job (Actions -> Desktop -> the tag's run -> Re-run failed jobs) |
| `gh repo clone` or `git push` returns 401/403/404 | token expired, revoked, or without access to the repository | create a new token as above, replace the secret, re-run |
| Warning "Auto-merge was not enabled" | repository does not allow auto-merge for this token | merge the pull request by hand after Flathub's test build passes |
| `Remote branch beta not found` at the clone | first run: Flathub has no `beta` branch yet | ask Flathub to create it (or create it in the repository with write access), then re-run the job |
| Script exits 1, "no gitlink for kotlin-sword/kdom" | the tagged commit has no such submodule entry (shallow or wrong checkout) | check the checkout step; the job refuses to keep a stale pin |
| Job waits for approval for hours | the host script was stopped before the Flathub approval | open the run, Review deployments, approve |
| Script exits 1, "exactly one application git source" | the manifest on the tag lost or duplicated the `and-bible.git` source | fix `packaging/flatpak/org.andbible.AndBible.yml` with a new version, release again |
| Flathub's test build fails on the pull request | a dependency changed without updating the source lists, or a Flathub rule changed | fix on `develop` (`bash packaging/flatpak/update-sources.sh`), release a new version; close the pull request |
| `flatpak` job failed, so the job was skipped | the offline build of this commit does not work | fix, release a new version |

`beta-*` tags from a development cycle (suffix `-beta`) go to Flathub's `beta` branch too. A production tag after a public beta of the same commit opens its pull request against `master` with the same pins.

### Snap Store

The `andbible` snap (strict confinement, `packaging/snap/snapcraft.yaml`, written with the app code; local build and smoke checklist in `packaging/snap/README.md`) is built by every Desktop workflow run and published from CI only on the maintainer's switch. Pinned by `SnapWorkflowTest`.

**Jobs** (`.github/workflows/desktop.yml`):

- `snap` (after `linux-packages`; every push, pull request and manual run touching `packaging/snap/**` or the desktop paths): downloads the `andbible-desktop-tarball` artifact to `$RUNNER_TEMP/tarball` (outside the work tree), stages it with `packaging/snap/prepare-snap.sh <tarball> <empty workdir>` (the release kind is baked into the tarball), runs `cd <workdir> && snapcraft pack --destructive-mode` and uploads `andbible-desktop-snap` (14 days). No environment, no secret, no approval. A manual `workflow_dispatch` run of a branch is the build-only test path.
- `snap-publish` (after `snap`): only when the repository variable `SNAP_ENABLED` is `true` **and** the push is a `beta-*` or `production-*` tag. Unset variable = skipped, not failed. It runs in the environment "And Bible Builds" and the last step alone sees the environment secret `SNAPCRAFT_STORE_CREDENTIALS`; a missing secret fails the step. `beta-*` uploads with `--release=beta`. `production-*` uploads the freshly built snap with `--release=stable`, or `--release=stable,beta` when the beta channel holds the same or an older versionCode; there is no promotion of an earlier beta revision. Reason: an empty beta channel follows stable, a filled one does not, so beta users would otherwise stay on the old beta. A newer beta (a 6.0.x hotfix while a 6.1 beta runs) is left alone, and if the channel cannot be read the job warns and releases to stable only. Never for `test-*` tags, pull requests or manual runs. The step prints `Snap published: <channel> revision <n>`. Nothing depends on this job: a store failure leaves the GitHub release intact.

**Approval and report.** The job asks for approval only after the snap build, so `scripts/github-release.sh` starts a background waiter (`approve_flathub_deployment ... snap-publish Snap`, the same function as for Flathub) for `beta-*` and `production-*` tags when `SNAP_ENABLED` is `true`, and prints `Snap: <channel> revision <n>` at the end, a warning when the job failed, or `Snap: disabled (SNAP_ENABLED not true)`. The exit code never changes. If the script was stopped early, approve in the run's page (Review deployments).

**Setup (maintainer, once):**

1. Snapcraft (Ubuntu One) account, `snapcraft register andbible` (name dispute form if reserved).
2. `snapcraft export-login --snaps=andbible --channels=beta,stable --acls=package_access,package_push,package_release -` and store the output as the environment secret `SNAPCRAFT_STORE_CREDENTIALS` in "And Bible Builds".
3. Store listing in the snapcraft.io dashboard. The first upload filled the texts, links and category from the snap; add by hand the
   icon (`website/assets/img/logo-512.png`) (dark theme: `packaging/snap/store/icon-dark.png`), the banner
   (`packaging/snap/store/banner.png`) and the screenshots (`website/media/desktop/*.png`). Later texts follow the snap only
   when the listing's "update metadata on release" setting is on (off by default; stable channel only; API field
   `update_metadata_on_release`). The store has one listing text for all languages.
4. Set the repository variable `SNAP_ENABLED=true`; the next `beta-*`/`production-*` tag publishes. It must be a repository variable (Settings > Secrets and variables > Actions > Repository variables, or `gh variable set SNAP_ENABLED -R AndBible/and-bible --body true` without `--env`): a job-level `if:` is evaluated before the job's environment is applied, so an environment variable of "And Bible Builds" is invisible there and the job is skipped (this happened with production-1295; its snap was uploaded by hand). A skipped job cannot be re-run on its own; upload such a tag's snap by hand with `snapcraft upload --release=<channel>`.

**Credentials expire.** Exported credentials have an expiry (default one year; `export-login --expires` sets it). Expires: **<fill in the date when exported>**. Before that, run step 2 again and replace the secret; an expired credential shows as a failed `snap-publish` step ("macaroon expired" / unauthorized). No other part of the release is affected.

**Review holds.** The first upload and uploads that change permissions can wait in manual review; the job still succeeds (the revision is uploaded, the release to the channel is pending) and the store emails the account. Star Developer status removes most holds. Re-run: Actions -> Desktop -> the tag's run -> Re-run failed jobs.

| Symptom | Cause | Fix |
|---|---|---|
| "SNAPCRAFT_STORE_CREDENTIALS is not set" | secret missing | add it to the environment, re-run the job |
| unauthorized / macaroon expired | credentials expired or lack ACLs | export again (step 2) |
| Job waits for approval for hours | host script stopped before the waiter ran | Review deployments in the run |

## Release train

A push of `test-<build>`, `beta-<build>` or `production-<build>` runs the desktop workflow. Linux and Windows packages receive `-PdesktopReleaseKind=test`, `beta` or `production` from the tag; ordinary builds default to `dev`. Dev builds do not check for updates. Channels are ordered by stability, test < beta < production, and an installation is offered a newer release only on its own channel or a more stable one: test sees test, beta and production; beta sees beta and production; production sees production only. This selection uses the tag, not GitHub's prerelease flag. The parked Flathub build's bundle is a CI artifact, not a GitHub release asset. The official Flatpak repository repackages the Linux tarball listed below, and the apt repository serves the `.deb`.

The desktop release job waits up to 30 minutes for `build-apk.yml` to create the release, then uploads exactly these assets (`<tag>` is the full tag):

- `andbible-desktop-<tag>-amd64.deb`
- `andbible-desktop-<tag>-x86_64.AppImage`
- `andbible-desktop-<tag>-linux-x64.tar.gz`
- `andbible-desktop-<tag>-x64.msi`

The update check is available only to eligible GitHub builds, not Flatpak, snap or MSIX. A production `.deb` install checks only while our apt source, `/etc/apt/sources.list.d/andbible.sources`, is absent; with the source, apt updates the app. A source with `Enabled: no`, which an Ubuntu release upgrade adds, counts as absent. Beta and test `.deb` builds always check, because the apt repository has production releases only. It asks for consent before contacting GitHub, and can be changed in Settings. With consent, it requests GitHub releases at most once per 24 hours; GitHub sees the IP address and `AndBible-Desktop/<version>` user agent. No cookies or device identifier are sent. Failures are silent. A newer release opens a prompt linking to GitHub; installation remains manual.
