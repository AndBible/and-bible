# CLAUDE.md

@docs/superpowers/CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## JailBee container

If `$JAILBEE_BRANCH` is set or `/etc/jailbee` exists, you are in a JailBee container: read and follow
[.jailbee/AGENT-GUIDE.md](.jailbee/AGENT-GUIDE.md) before running builds, tests, adb or git operations.

## Project Overview

AndBible is a powerful offline Bible study app for Android built with Kotlin, featuring a hybrid architecture with Vue.js for Bible text rendering and the kotlin-sword library (derived from JSword) for Bible data handling.

## Architecture

### Core Components
- **Android App** (`app/`): Kotlin/Android application using Room database, Dagger dependency injection
- **BibleView-JS** (`app/bibleview-js/`): Vue.js 3 + TypeScript frontend for Bible text rendering, built with Vite and embedded in WebView
- **kotlin-sword** (`kotlin-sword/`, submodule, module `:kotlin-sword`): Kotlin Multiplatform library for SWORD modules, derived from CrossWire's JSword (packages are still `org.crosswire.*`)

### Key Patterns
- **Workspace-Centric Design**: Multiple workspaces contain windows, each with different Bible versions, commentaries, and display settings
- **Window Management**: Split-screen support with synchronized scrolling, pinning, and cross-references between windows
- **Hybrid Web/Native**: Bible text rendered in Vue.js WebView with native Android UI for navigation and settings
- **Database Architecture**: Multiple Room databases (`WorkspaceDatabase`, `BookmarkDatabase`, etc.) managed by `DatabaseContainer.kt` singleton

### Android ↔ Vue.js Communication
- Android → Vue.js: typed `BibleViewEvents` (`:sharedCore`, `net.bible.sharedcore.bibleview`) sent through `BibleView.emit(...)`
- Vue.js → Android/iOS: `window.android.*`, a Proxy installed by `app/bibleview-js/src/bridge/native-bridge.ts`, routed by the common `BridgeDispatcher` to `BibleBridge` (Android implementation: `BibleJavascriptInterface.kt`). See [docs/bibleview-bridge.md](docs/bibleview-bridge.md).
- Data serialization: Kotlin `asHashMap` properties → TypeScript interfaces in `documents.ts` and `client-objects.ts`

## Build System

### Prerequisites
- Java toolchain 17 (Gradle `jvmToolchain(17)`; a JDK 17 must be installed even if the default JDK is newer)
- Node.js 24.x (tested with v24.20.0)
- npm 11.x (tested with v11.19.0)
- Android SDK 23+ (API levels 23-36)

### Build Flavors
- **Appearance dimension**: `standard` (normal) vs `discrete` (calculator disguise for persecution-sensitive areas)
- **Distribution dimension**: `googleplay`, `fdroid`, `github`, `samsung`, `huawei`, `amazon`, `accrescent`

Release builds are R8-obfuscated (all flavours but `fdroid`): keep rules for reflective code, where each release's
`mapping.txt` goes and how to retrace a crash (`scripts/retrace-crash.sh`) are in [docs/r8-obfuscation.md](docs/r8-obfuscation.md).
To read a crash, ANR or logcat from a release build, use the `android-crash-retrace` skill. An in-app **iOS** crash
report (`AndBible + <offset>` frames) is symbolicated with `scripts/retrace-ios-crash.sh` from the build's dSYMs, kept by
every release: use the `ios-crash-symbolicate` skill ([docs/ios-crash-symbolication.md](docs/ios-crash-symbolication.md)).

### Common Build Commands

**Vue.js Development (works offline after initial setup)**
```bash
cd app/bibleview-js
npm install              # Initial setup (requires internet)
npm run dev              # Development server at http://localhost:5173/
npm run test:ci          # Unit tests (~15 seconds, 700+ tests)
npm run lint             # ESLint checking
npm run lint-fix         # Auto-fix lint issues
npm run type-check       # TypeScript validation
npm run build-debug      # Debug build with source maps
npm run build-production # Production build
```

**Android Gradle Build**
```bash
./gradlew assembleStandardGithubDebug     # Debug build
./gradlew assembleStandardGithubRelease   # Release build
./gradlew testStandardGoogleplayDebug     # Unit tests
./gradlew check                           # Full test suite (includes Vue.js tests)
./gradlew connectedStandardGooglePlayDebugAndroidTest  # Instrumented tests (requires emulator)
```

**Makefile Commands**
```bash
make bump-version           # Bump version + changelog commit (then make release-internal; GitHub: make github-release-beta COMMIT=<sha> on the host)
make instrumented-tests     # Run Android instrumented tests
make accrescent            # Build Accrescent release APK
```

### Gradle Build Cache and Test Gates

Local task-output caching is enabled (`org.gradle.caching=true`). JailBee containers share
`~/.gradle/caches/build-cache-1`, not their module `build/` directories. Tests (JVM and
Native, including the `kdom` composite build) and Roborazzi record/verify/compare tasks
never reuse cached test results or skip as `UP-TO-DATE`; repeating the gate runs tests
again while leaving compilation reusable. For an expensive full rebuild, pass
`--rerun-tasks --no-build-cache`. See `.jailbee/AGENT-GUIDE.md` for retention installation,
cache-policy regression tests, and shared-cache safety. Never delete the shared cache.

### Fast Development Workflow
For rapid iteration, prefer Vue.js development:
```bash
cd app/bibleview-js
npm run test:ci && npm run lint  # Quick validation (~10 seconds)
npm run test:ci && npm run lint && npm run type-check  # Full validation (~16 seconds)
```

Only run Android builds when testing Android-specific integration.

## Testing

**When implementing new features or fixing bugs, always consider adding tests.** Tests should be added whenever reasonably possible — which is almost always. This applies to both Vue.js and Android changes.

**Test quality guidelines:**
- Write tests that genuinely verify logic — not trivial getter/setter tests or tests that just confirm the code compiles
- Use good judgment: think about what could actually break and write tests that catch those cases
- Cover edge cases, boundary conditions, and error paths — not just the happy path
- Unit tests for isolated logic, integration tests when testing component interaction or data flow
- Tests should be meaningful enough that a failing test signals a real problem
- Prefer testing behavior and outcomes over implementation details — tests should survive refactoring
- For bug fixes: write a test that reproduces the bug first (red), then fix it (green)

**IMPORTANT: Only run tests relevant to the changes made.** If only Kotlin/Java files changed, run Android tests. If only Vue.js/TypeScript files changed, run Vue.js tests. Do not run Vue.js tests for Kotlin-only changes or vice versa.

**Vue.js Tests (for Vue.js/TypeScript changes)**
- Test files: `app/bibleview-js/src/__tests__/*.spec.js`
- Run: `cd app/bibleview-js && npm run test:ci`
- Coverage: 700+ tests including DOM manipulation, bookmarks, verse rendering, colors

**Android Tests (for Kotlin/Java changes)**
- Test files: `app/src/test/java/**/*Test.kt`
- Run: `./gradlew testStandardGoogleplayDebugUnitTest`
- For specific tests: `./gradlew testStandardGoogleplayDebugUnitTest --tests "*.BookmarkControlTest"`

**API level check (for changes to Android code, `:app` or a shared module's `androidMain`)**
- Run: `scripts/check-api-level.sh` (Android lint, `NewApi` + `InlinedApi` only; compiles the debug build first)
- Fails when code calls an API newer than `minSdk` (23) without a version check. The unit tests cannot see this: they
  run on `TEST_SDK` 33. To test such a branch, use `@Config(sdk = [23])`, where Robolectric has the real API 23 classes.
- Not covered: pure JVM code (kotlin-sword, kdom, libraries). For those, and always after adding or updating a
  dependency, run `./gradlew :app:checkDexApiLevelStandardGithubRelease`: it builds with R8 and compares the shipped code
  with the SDK's API database ([docs/r8-obfuscation.md](docs/r8-obfuscation.md), "Calls newer than minSdk"). Robolectric
  cannot show such a call: its `java.*` classes are the JDK's, also with `@Config(sdk = [23])`.
- There is no baseline: fix the finding, or suppress it on the smallest scope with the reason beside it.

## Key Files

### Core Application
- `app/src/main/java/net/bible/android/view/activity/nav/NavHostComposeActivity.kt`: The single Android host of the Compose navigation graph
- `sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/ReadingViewScreen.kt`: The shared (Android, iOS, desktop) reading screen with its windows
- `sharedLogic/src/commonMain/kotlin/net/bible/android/control/page/window/WindowRepository.kt`: Core workspace and window state management
- `sharedData/src/commonMain/kotlin/net/bible/android/database/WorkspaceEntities.kt`: Database schema definitions
- `sharedUi/src/commonMain/kotlin/net/bible/sharedui/reading/bridge/ReadingBridge.kt`: Shared BibleView bridge; Android's `@JavascriptInterface` side is `app/src/main/java/net/bible/android/view/activity/page/BibleJavascriptInterface.kt`
- `sharedLogic/src/commonMain/kotlin/net/bible/android/control/bookmark/BookmarkControl.kt`: Manages bookmarks, labels, StudyPads, and MyNotes
- `sharedLogic/src/commonMain/kotlin/net/bible/service/db/DatabaseContainer.kt`: Singleton managing multiple Room databases
- `app/src/main/java/net/bible/service/common/CommonUtils.kt`: Global app preferences and utilities

### Vue.js Frontend
- `app/bibleview-js/src/main.ts`: Vue.js entry point and Android bridge initialization
- `app/bibleview-js/src/components/BibleView.vue`: Root Vue.js component
- `app/bibleview-js/src/components/documents/DocumentBroker.vue`: Routes document types to appropriate renderers
- `app/bibleview-js/src/composables/android.ts`: Vue.js composable wrapping all Android interface calls
- `app/bibleview-js/src/eventbus.ts`: Internal Vue.js event system using mitt

### Build Configuration
- `build.gradle.kts`: Multi-flavor build configuration
- `app/build.gradle.kts`: Android app-specific build configuration with Vue.js integration
- `app/bibleview-js/vite.config.mts`: Vue.js build configuration using Vite
- `app/bibleview-js/package.json`: Vue.js dependencies and build scripts

### Website (andbible.org and user docs)
- `website/sitegen/build.py`: Site build entry point (`make site`)
- `website/zensical.toml`: Docs build configuration and the docs nav (new pages must be listed here)
- `website/content/README.md`: Authoring rules for blog posts, images, docs and translations
- `sharedCore/src/commonMain/kotlin/net/bible/sharedcore/docs/DocsLink.kt`: catalog of app deep-link targets; `DocsLinks.page(DocsLink)` builds their URLs

## Kotlin Multiplatform / Compose structure

- `:sharedCore` holds the shared logic and models.
- `:sharedLogic` holds the service/controller logic (and `DatabaseContainer`) moved out of `:app` in L1b phase 2; layering, port/Koin/test-visibility conventions and the file-ownership table are in [docs/sharedlogic-migration.md](docs/sharedlogic-migration.md).
- `:sharedUi` holds the Compose Multiplatform screens; they read user-facing text through the `Strings` interface (`LocalStrings`).
- `:strings-gen` does not write that interface. `Strings.kt` (`:sharedUi`) and `AndroidStrings.kt` (`:app`) are hand-maintained; `:strings-gen` (task `generateIosStrings`, wired into `:sharedUi`) only derives the iOS string holder from them and the resources. A new string is therefore: the resource in `strings.xml`, a member in `Strings.kt`, and the override in `AndroidStrings.kt`. Check the generator's "N interface members, N mapped overrides" line to see both sides agree.
- Debug builds get an `applicationIdSuffix` so they install beside a release build: `.debug` by default, overridable with `APP_SUFFIX` in `local.properties` (see `app/build.gradle.kts`).
- Golden screenshots are in the submodule described below.

## Test infrastructure traps

- `TEST_SDK` (`app/src/test/java/net/bible/android/TestBibleApplication.kt`) is 33, so code behind API 35+ checks is not exercised by default. A test for such a branch needs `@Config(sdk = [35])`, and should be seen failing before the fix.
- The `:app` unit suite runs in parallel JVM forks (`maxParallelForks` = `min(4, cores / 2)`, override `-PtestForks=N`; `-PtestForks=1` is the old single-JVM run, ~2.5x slower). Which classes share a JVM changes from run to run, so a global-state leak (Koin overrides, library globals, a singleton holding a past test's Application) shows up as a flake, not a stable red. A green `--tests` run can still miss global-state pollution; only the full suite catches it. Restore any global you swap, in `finally`. To localise a leak, pair the suspect with the victim under `-PtestForks=1`.
- Many unit tests need real Sword modules in `~/.sword`. Extract your copy of the test modules there first (`mkdir -p ~/.sword && unzip -o -d ~/.sword <testmods.zip>`); without them hundreds of tests fail with "no module installed" symptoms such as `IndexOutOfBoundsException` from an empty book list. CI downloads them from an encrypted secret. Check the set is exact with `scripts/check-test-sword-modules.sh` (add `--fix` to remove extra modules); run it before any `:app` test run.

## Emulator and WebView debugging

Use the `android-emulator` skill for emulator work. See `docs/emulator-and-webview-debugging.md`
(adb model, AVD, `scripts/andbible-emu.sh`, `scripts/webview-cdp.sh`).
For environment selection and automated-gate boundaries, use `verifying-on-a-runtime`.

## Remote Mac for iOS builds

Use the `ios-mac` skill. A real Mac reachable over SSH (optional mount `mac-ssh`, host alias
`andbible-mac`) runs Xcode and simulator steps without a CI round trip; setup in `docs/ios-remote-mac.md`.
Internal releases (Google Play internal + TestFlight internal, one YubiKey touch; TestFlight only with `PLATFORM=ios` or
`make testflight`): use the `release` skill (`make release-internal`, scripts in `scripts/release/`, secrets in
`docs/release-secrets.md`).

## Desktop runtime verification

- Windows checks run in this container with the `windows-vm` skill (`scripts/windows-vm.sh`,
  `docs/windows-vm.md`), not on the maintainer's checklist. Never run the 6 GiB VM alongside
  the Android emulator in the same container. No token or host-wide lock: the VM is free to use like the
  emulator. Stop it and remove your own overlays/run scratch when done.
- Linux CEF live checks use `desktop-linux-live` (`docs/desktop-linux-live.md`):
  Xvfb + openbox, genuine click/key input, screenshots, isolated profiles and bounded cleanup.
- Use `verifying-on-a-runtime` to choose the environment and distinguish runtime evidence
  from JVM/Robolectric/Roborazzi gates and physical-hardware checks (issue #3946).

## Golden screenshots and process docs (submodules)

- Roborazzi goldens live in `AndBible/and-bible-goldens`, checked out at
  `app/src/test/roborazzi` (`git submodule update --init`). Blessing goldens is two commits:
  record, commit the PNGs **inside** the submodule, then commit the gitlink bump here.
- The video production (pipeline, episode scripts, scenes, storyboards, YouTube tooling, its tests under `tests/`
  and the `making-videos` skill, symlinked from `.claude/skills/making-videos`) lives in the private
  `AndBible/and-bible-videos`, mounted at `website/video` with `update = none`. Fetch it with
  `git submodule update --init --checkout website/video`. The public site reads only `website/data/`.
- The tool that makes Strong's number add-ons lives in the private `AndBible/strongs-tagger`, mounted at
  `tools/strongs-tagger` with `update = none`. Fetch it with
  `git submodule update --init --checkout tools/strongs-tagger`. No build of the app needs it.
- The Bible knowledge graph dataset and its build tool `kgtool` live in the private `AndBible/bible-knowledge-graph`,
  mounted at `tools/knowledge-graph` with `update = none`. Fetch it with
  `git submodule update --init --checkout tools/knowledge-graph`. No build of the app needs it.
- Specs, plans and history live in the private `AndBible/and-bible-superpowers`, mounted at
  `docs/superpowers` with `update = none` (CI and contributors skip it). Fetch it with
  `git submodule update --init --checkout docs/superpowers`.

## Code Documentation

Add KDoc/Javadoc-style documentation to new classes, functions, and methods when it provides value beyond what the name already conveys. If the name is self-explanatory, documentation is unnecessary. However, explanatory documentation is valuable and expected for complex logic, non-obvious behavior, and larger components.

## Translations / Localization

**During development, only English strings are needed.** Do not add translations to other languages — for languages supported by Claude, translations are handled separately using AI translation tools (see the `update-translations` skill). Transifex is used only for review rounds, not as the primary translation method.

However, **all user-facing strings must go through the translation system**:
- **Android**: Add strings to `app/src/main/res/values/strings.xml`
- **Vue.js/BibleView**: Add strings to `app/bibleview-js/src/lang/default.yaml`

Never hardcode user-visible text directly in code.

## Website and user documentation (`website/`)

andbible.org (landing page, blog, docs at `/docs/`, video catalog) is built from `website/` and
deployed to GitHub Pages from `current-stable`. Authoring rules: `website/content/README.md`.

- **User documentation lives in `website/content/en/docs/`.** A user-visible change (UI, setting,
  feature, behavior) updates the matching docs page in the same PR. A new page goes into the
  `website/zensical.toml` nav.
- Docs are edited directly in `website/content/en/docs/*.md`; that Markdown is the source of truth.
  The old RST repository (`AndBible/docs`) is deprecated; it only serves redirect stubs
  (`website/sitegen/docs_stubs.py`, see `website/CUTOVER.md`).
- App deep-link targets are declared once in the `DocsLink` enum catalog
  (`sharedCore/src/commonMain/kotlin/net/bible/sharedcore/docs/DocsLink.kt`), with each entry's
  page literal and optional anchor. Use the catalog entry at app call sites, e.g.
  `DocsLink.AI_SETTING_PERMISSIONS.url`.
  Add new targets to the catalog rather than repeating page/anchor strings at use sites.
  `website/tests/test_app_deep_links.py` reads the catalog, checks targets against the built docs,
  and rejects bypasses across `app`, `sharedCore`, `sharedLogic`, `sharedUi`, and `desktopApp`.
- Before writing a blog post, read `website/content/README.md`. Blog media goes to the
  `website/media` submodule (`AndBible/andbible-website-media`); commit there, then bump the gitlink.
- Validate any `website/` change with `make site site-check` (needs `uv`).
- `docs/` at the repo root is developer documentation, not user documentation.
- A new YouTube video or short that needs a blog post: use the `video-blog-post` skill (`.claude/skills/video-blog-post/`).
- The video catalog is `website/data/videos.yaml` (new entries come from the `video-blog-post` skill).
- Thumbnail changed on YouTube: use the `refresh-video-thumbnails` skill (`.claude/skills/refresh-video-thumbnails/`), i.e. `make site-thumbs THUMBS_ARGS="--refresh <id>"`.
- Making a narrated video (tutorial, "What's new", a Short; pipeline in `website/video/`): `making-videos`.
- Any other blog article: `write-blog-post`. Docs pages and app deep links: `update-user-docs`. Landing-page reviews: `update-website-reviews`. Anything else on the site (catalog, UI strings, languages, redirects, theme): `website-maintenance` (also the index of these skills).
- Landing-page reviews: see "Landing page reviews" in `website/content/README.md` (`uv run python -m sitegen.play_reviews`, curated in `website/data/reviews.yaml`).

## Theme and Display Modes

**Always consider all theme/display variants when making UI changes.** AndBible supports multiple visual modes that must all work correctly:

- **Color themes**: Both **dark** and **light** themes must be supported. Test that colors, contrast, and readability work in both.
- **Monochrome mode**: Designed for **black-and-white e-ink devices**. In this mode, virtually everything should be grayscale — no color hues. This applies especially to the reading screen (`ReadingViewScreen`, Compose) and the BibleView-JS (Vue.js side). Avoid introducing colored elements that would look broken on e-ink.
- **No animations setting**: Users can disable animations. Ensure new animations respect this setting and degrade gracefully when disabled.

When adding or modifying UI elements (buttons, highlights, backgrounds, icons, etc.), verify they look correct across all four combinations: dark, light, monochrome, and no-animations.

Dialogs: follow docs/dialog-guidelines.md

## Code Patterns

### New UI is Compose
New screens and views are Compose Multiplatform code in `:sharedUi`, shared by Android, iOS and desktop. When you have to touch one of the remaining legacy View-based screens, use [View Binding](https://developer.android.com/topic/libraries/view-binding) instead of `findViewById`.

### Kotlin Idioms
Use Kotlin scope functions (`apply`, `let`, `with`, `also`, `run`) to reduce repetition. For example, prefer `binding.apply { ... }` over repeating `binding.` on every line. Apply this consistently whenever it improves readability.

### Settings Management
```kotlin
// Global app preferences
CommonUtils.settings.setBoolean("key", value)

// Window text display setting inheritance
val actualSetting = TextDisplaySettings.actual(windowSettings, workspaceSettings)
```

**Adding a new TextDisplaySetting:** See [docs/adding-text-display-setting.md](docs/adding-text-display-setting.md) for the full checklist (database, migration, XML, strings, Kotlin, Vue.js).

### Database Access
```kotlin
val dao = DatabaseContainer.instance.workspaceDb.workspaceDao()
val bookmarkDao = DatabaseContainer.instance.bookmarkDb.bookmarkDao()
```

### Vue.js Composables
```typescript
// Composables provide reusable logic
const android = useAndroid(globalBookmarks, config)
const scroll = useScroll(config, appSettings, calculatedConfig, verseHighlight, documentPromise)
const globalBookmarks = useGlobalBookmarks(config)

// Provide/inject for global state sharing
provide(androidKey, android)
const android = inject(androidKey)!
```

### FontAwesome Icons in Vue.js
When using `FontAwesomeIcon` in Vue.js components, always import the specific icon object from `@fortawesome/free-solid-svg-icons` and pass it as a bound prop:
```typescript
import {FontAwesomeIcon} from "@fortawesome/vue-fontawesome";
import {faEdit} from "@fortawesome/free-solid-svg-icons";
// Use: <FontAwesomeIcon :icon="faEdit" />
// NOT: <FontAwesomeIcon icon="edit" />  (string form is unreliable)
```

### Android ↔ Vue.js Communication
New bridge method or event: follow [docs/bibleview-bridge.md](docs/bibleview-bridge.md).

```typescript
// Vue.js → Android calls
window.android.scrolledToOrdinal(key, ordinal)
window.android.addBookmark(bookInitials, startOrdinal, endOrdinal, addNote)

// Async operations with deferred responses
async function refChooserDialog(): Promise<string> {
    return await deferredCall((callId) => window.android.refChooserDialog(callId))
}
```

## Database Structure

Multiple specialized databases managed by `DatabaseContainer.kt`:
- `BookmarkDatabase`: Bookmarks, labels, StudyPads, and MyNotes
- `WorkspaceDatabase`: Workspaces, windows, and display settings
- `ReadingPlanDatabase`: Reading plans and progress tracking
- `RepoDatabase`: Document repositories and metadata
- `SettingsDatabase`: Application-level settings
- `TemporaryDatabase`: Temporary data (downloads, document selection)

### Key Entities
- `WorkspaceEntities.Workspace`: Contains windows, settings, and display preferences
- `WorkspaceEntities.Window`: Individual Bible/commentary/dictionary panes with sync settings
- `WorkspaceEntities.PageManager`: Tracks current document and verse for each window
- `BookmarkEntities.*`: Bookmarks, Labels, StudyPads, and MyNotes with complex relationships

All entities use `IdType` (UUID-based) for primary keys.

## Common Development Tasks

### Making Vue.js Changes
1. Make code changes in `app/bibleview-js/src/`
2. Run `npm run test:ci && npm run lint` to validate (~10 seconds)
3. Test in browser with `npm run dev` if needed
4. Build with `npm run build-debug`

### Making Android Changes
1. Make code changes in `app/src/main/java/`
2. For Vue.js integration changes, also rebuild Vue.js: `cd app/bibleview-js && npm run build-debug`
3. Run relevant tests: `./gradlew testStandardGoogleplayDebugUnitTest --tests "*YourTest*"`
4. Build APK: `./gradlew assembleStandardGithubDebug`

### Adding Database Migrations
1. Update entity classes in `WorkspaceEntities.kt` or `BookmarkEntities.kt` (module `:sharedData`,
   `sharedData/src/commonMain/kotlin/net/bible/android/database/`)
2. Increment database version constant (e.g., `WORKSPACE_DATABASE_VERSION`)
3. Create migration class in `sharedData/src/commonMain/kotlin/net/bible/android/database/migrations/`
4. Add the migration to its database's own migrations array (e.g. `bookmarkMigrations` in
   `BookmarkMigrations.kt`, `workspacesMigrations` in `WorkspacesMigrations.kt`) — that array
   is the actual registration point; `DatabaseContainer.kt` just spreads it
   (`.addMigrations(*bookmarkMigrations)`) and needs no edit of its own.
5. Commit the KSP-generated schema export it produces at `sharedData/schemas/<Database class>/<new
   version>.json` (e.g. `sharedData/schemas/net.bible.android.database.BookmarkDatabase/13.json`). It is
   generated on build of `:sharedData` (`room.schemaLocation`, `sharedData/build.gradle.kts`) but is not auto-staged by git —
   forgetting it leaves the new version's schema unfrozen, and any test that reads a schema export by
   path (the migration-test pattern below) or a future migration test spanning this version will not
   find it.
   Then run `./gradlew :sharedData:jvmTest` (`MigrationChainCommonTest` opens every exported version of
   every current database through its migrations). A **new database** also needs `@ConstructedBy`, an
   `expect object <Db>Constructor` in `:sharedData`, and an entry in `CURRENT_DB_SPECS`
   (`sharedData/src/commonTest/.../fixtures/ExportFixtures.kt`).
6. Check whether the table you're changing is **pinned somewhere that names its columns
   explicitly**, not just referenced generically:
   - An **older migration with an explicit column list** — e.g. `deduplicateSpecialLabels` in
     `BookmarkMigrations.kt` names six now-retired `Label` style columns by hand. It stays correct
     unmodified only because it belongs to an earlier version range and runs before your new
     migration in sequence — but any test that exercises it against a *later*-version database (as
     `BookmarkControlTest` does) needs to re-add the columns it expects first.
   - **`and-bible-ios`'s transcription of the Android schema** (e.g.
     `AndroidBookmarkDatabaseContract.swift`) — it pins a specific schema version's DDL/identity hash
     byte-exactly and has no migrator for every database, so a schema change on the Android side can
     silently stop cross-platform sync for that table's category until iOS is updated to match (see
     `docs/superpowers/history/compose-port-03-rounds-8-17.md`'s "Round 9b — Label style schema migration"
     entry for a worked example of this gate).

## Troubleshooting

### Internet Connectivity
- **Vue.js development**: Works offline after initial `npm install`
- **Android development**: Requires internet for all Gradle builds (dependency downloads)
- If Android builds fail with network errors, check internet connectivity

### Build Issues
```bash
# Vue.js TypeScript errors
cd app/bibleview-js && npm run type-check

# Vue.js linting errors
cd app/bibleview-js && npm run lint-fix  # Auto-fix some issues

# Android build cache issues
./gradlew clean  # Clear build cache (requires internet)
```

### Version Mismatches
```bash
# Verify Java version (must be Java 17)
java --version

# Verify Node.js version (must be 24.x)
node --version

# Verify Android SDK
echo $ANDROID_SDK_ROOT
```

## Git Conventions

- When fixing a GitHub issue, start the commit message with `Fixes #NNN (short bug description)`. Additional details go on subsequent lines. Example:
  ```
  Fixes #3626 (popup menu search returning 0 results)

  SearchResults now falls back to SEARCH_DOCUMENT when
  SELECTED_TRANSLATIONS is not provided.
  ```
- `Fixes #NNN` does not close the issue in practice: GitHub auto-closes only when the commit reaches the default
  branch `current-stable`, long after it lands on `develop`/`ios`. Whoever merges the fix into the development
  branch assigns, comments and closes the issue (`issue-management` skill, Flow 4 "Close the loop").
- External contributors' pull requests target `develop` (see `CONTRIBUTING.md`).

## Notes

- `current-stable` is the stable release branch; feature work happens on topic branches
- Never cancel long-running Gradle builds - they can take 10-45 minutes on first run
- Prefer Vue.js tests for rapid development feedback (seconds vs minutes for Android tests)
- Always use the repository's standard testing tools (`npm run test:ci`, `./gradlew check`)
