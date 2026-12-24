# AndBible threat model

AndBible is an offline-first Bible study app for Android, iOS, macOS, Windows and Linux. Users install texts
("modules"), write notes, highlight passages, optionally sync their data through their own cloud account, and optionally
use an AI provider with their own API key.

The app is also used where owning a Bible is punished. An Android build and an iOS/macOS setting (the *discrete* mode)
disguise it as a calculator. For those users a data leak can be a matter of physical safety, so we weigh
confidentiality higher than an ordinary reader app would.

## What we protect

1. Code execution and files on the user's device.
2. Notes, bookmarks, StudyPads, documents, reading history and AI conversations. They reveal religious belief.
3. Credentials: Google Drive tokens, Nextcloud/WebDAV passwords and AI provider API keys.
4. In discrete mode, the fact that the app is a Bible app.
5. Integrity of the user's data: a hostile file or server must not silently destroy or alter it.

## Attackers

- **Author of a file the user installs or opens**: the most important attacker. Users get modules from friends, forums
  and third-party repositories. Installing a module is not consent to run its code or to give it other files.
- **Operator of a third-party module repository**, or anyone able to change its content.
- **Another app on the device** that sends intents, shares files or opens links.
- **A web page** that links to `https://read.andbible.org/`, which the app handles.
- **A network attacker** between the app and any server.
- **Text shown to an AI model** (a module, a note, an imported prompt) that tries to steer the model's tool calls.
- **A hostile or compromised sync server or shared sync folder.** The user chose it, so it can see and change what is
  synced, but it must not gain code execution, other files or other credentials.
- **Someone who briefly handles an unlocked phone** (discrete mode only, see below).

## Untrusted input and where it enters

Paths are relative to the repository root. `SL` stands for `sharedLogic/src/commonMain/kotlin/net/bible`. Most logic is
Kotlin Multiplatform code shared by all platforms, so a defect in a `commonMain` file usually affects every platform.

### Files (highest priority)

- `SL/service/installzip/` recognises and installs zip archives, EPUB, SQLite modules, fonts, CSV and StudyPad exports.
  `SL/service/common/SafeZipPaths.kt` is the shared check for archive entry names; the SWORD installer in
  `kotlin-sword/` (`SwordArchive.kt`) has its own. Look for path traversal, overwriting unrelated files, and confusion between
  file types.
- SWORD module readers in `kotlin-sword/`: binary indexes, compressed blocks and `.conf` files, all attacker-controlled.
- SQLite modules in `SL/service/sword/` (MyBible, MySword, e-Sword): the schema as well as the rows is hostile. Check
  SQL built from names or values, triggers and views.
- EPUB in `SL/service/sword/epub/`, and XML in `kdom/`. Outside its permissive mode, `kdom` rejects DOCTYPE; it must
  never read an external entity.
- Backup and database restore: `SL/android/control/backup/BackupControl.kt`, `SL/service/db/ImportDb.kt`.
- Add-on modules (fonts, styles, reading plans, prompts, labels): `SL/sharedlogic/addons/`. Add-on JavaScript may run
  only when `SL/sharedlogic/security/FeatureSignatureVerifier.kt` accepts its signature. Bypassing that is a serious bug.

### Content shown in the WebView, and the native bridge

Module text, notes and AI answers are rendered by a Vue.js app, `app/bibleview-js/`, inside a WebView. That page can call
native code, so **script execution from module, note, EPUB or AI content is a security boundary violation** and not merely
XSS in a sandbox.

- Rendering and sanitising: `app/bibleview-js/src/composables/slot-html-content.ts` and the components that use `v-html`
  or `innerHTML`.
- Bridge: `sharedCore/src/commonMain/kotlin/net/bible/sharedcore/bibleview/BridgeDispatcher.kt` and the platform
  endpoints (Android `app/src/main/java/net/bible/android/view/activity/page/`; iOS and desktop in `sharedUi/`;
  Windows also in `desktopWebView2/`).
- Files served to the page: `BibleView.kt` on Android, `PageAssetRoutes.kt` in `sharedUi/` elsewhere.
- Leaving the app: `sharedCore/src/commonMain/kotlin/net/bible/sharedcore/links/ExternalLinkPolicy.kt`. AndBible promises
  to work offline, so content that contacts a server without a user action is a privacy bug.

### Other apps and links

- Android manifests under `app/src/*/AndroidManifest.xml`, `StartupActivity`, `InstallZipComposeActivity` and the
  `FileProvider`. The discrete build deliberately accepts no files from other apps.
- iOS incoming files and URLs in `iosApp/iosApp/`.
- Desktop file arguments (`desktopApp/`), the single-instance hand-off socket (`InstanceHandOff.kt` in `sharedCore/`) and
  the loopback OAuth redirect listener (`LoopbackOAuthBrowser.kt` in `sharedLogic/`).

### Network

- Module downloads and custom repositories: `SL/service/download/` and the installers in `kotlin-sword/`.
- Cloud sync (Google Drive, Nextcloud/WebDAV, iCloud): `SL/service/cloudsync/`. It merges downloaded databases into the
  user's own. Certificate pinning for user-accepted WebDAV certificates is in its `webdav/` package
  and, on Android, in `app/src/main/java/net/bible/service/cloudsync/webdav/PinnedTrust.kt`.
- AI: `SL/service/llm/`. Tools can read and change the user's notes and documents. The permission checks in
  `llm/agent/AgentPermissions.kt` and the tools in `llm/tools/` must hold whatever the model asks for.

## Severity

- **Critical**: code execution outside the WebView, or theft of credentials or of the user's data at large, when a user
  only installs, opens or displays hostile content, or without any user action.
- **High**: script execution in the BibleView page from untrusted content; writing or reading files outside the intended
  directory; a signature-check bypass for add-on JavaScript; another app reading user data or credentials; an AI tool
  call that changes or reveals data against the user's permission settings; revealing the app's nature from the locked
  discrete mode to a person holding the phone.
- **Medium**: silent loss or corruption of user data from a hostile file or server; content that contacts a remote server
  without user action; a crash loop that survives a restart; leaks in the discrete mode that need another app or special
  settings to see.
- **Low**: a crash or excessive memory, CPU or disk use that ends when the hostile file is closed or removed; hardening
  without a demonstrated attack.

Memory-safety bugs in third-party native libraries (SQLite, Chromium/CEF, WebView, Skia) belong to their projects unless
our use of them is the fault.

## Known and accepted

Please do not report these by themselves. A way to make one of them worse than described is in scope.

- The discrete mode is a disguise with a PIN, not encryption. Its default PIN, 1234, is documented. It does not protect
  against forensic inspection, a rooted device, the operating system's own list of installed apps, or an attacker with
  the unlocked phone and unlimited time.
- An attacker with root, a debugger, or the user's own operating-system account can read the app's private data.
- The sync server the user chose can read and change the data synced through it.
- An AI provider the user configured receives the text of the requests the user makes.
- OAuth client identifiers and the desktop client "secrets" in `GoogleOAuthClients.kt` are public by design.
- `keystore.properties.gpg` is encrypted to the maintainer. Its presence in the repository is intended.
- `app/src/test/resources/d3/test-https.p12` and similar keys are test fixtures.
- Bug reports are sent only when the user sends them.

## Scope

In scope: `app/`, `sharedCore/`, `sharedData/`, `sharedLogic/`, `sharedUi/`, `desktopApp/`, `desktopWebView2/`,
`iosApp/`, and the `kotlin-sword/` and `kdom/` submodules. We maintain both submodules and ship them in the app. AndBible's
`kotlin-sword` is a Kotlin port that has diverged from CrossWire's original, so report its findings to us. The libraries copied to
`app/bibleview-js/src/lib/` also ship and are in scope.

Out of scope: `website/`, `docs/`, `docker/`, `docker-compose.yml` (a local test server with example passwords),
`store-screenshots/`, `scripts/`, `strings-gen/`, test code, and generated output (`build/`, `node_modules/`).

## Working in the scanner image

The image has the Android SDK, JDK 17, Node.js 24, and the compiled Android app, shared modules and tests. Gradle is
forced offline. There is no emulator and no Apple or Windows toolchain: treat iOS, macOS, Windows and Android-runtime
behaviour as needing confirmation, and prefer a reproduction in shared code on the JVM.

```sh
# Shared code, the quickest way to reproduce most findings
./gradlew :sharedLogic:jvmTest --tests 'fully.qualified.TestClass'
./gradlew :kotlin-sword:jvmTest --tests 'fully.qualified.TestClass'
./gradlew :kdom:jvmTest

# Android code under Robolectric
./gradlew :app:testStandardGithubDebugUnitTest --tests 'net.bible.service.common.SafeZipPathsTest'

# BibleView front end
cd app/bibleview-js && npm run test:ci
```

Many tests in `app/`, `kotlin-sword/` and `sharedLogic/` need Bible modules in `~/.sword` that we may not redistribute. Without
them those tests fail with symptoms such as "no module installed" or `IndexOutOfBoundsException` on an empty book list.
Such a failure is not a finding. An `:app` test run after
a change in shared code recompiles several modules and takes about six minutes on the audit machine. Build small synthetic modules for reproductions.
