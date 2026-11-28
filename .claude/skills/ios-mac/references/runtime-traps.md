# iOS and Mac runtime traps

Read when an iOS or Mac-only symptom does not reproduce in the container, or before merging parallel iOS branches.
Commands: `SKILL.md`. UI-test authoring: `xcuitest-traps.md`.

## Designed-for-iPad app on a Mac: layout bands

The Mac build cannot be launched by the build Mac (unsigned Designed-for-iPad build: `open` gives LaunchServices
-10668) and simulators never reproduce these, so Mac-window behaviour is checked by the maintainer. Read the Mac's
`MAC-IME`, `MAC-SCREEN-SPACE`, `MAC-INSETS raw` and `WINDOW-CONTROLS` lines (Console.app).

- **Empty strip above the toolbar.** The windowed app reports a top safe-area inset for the traffic lights (gone in full
  screen); anything padding `WindowInsets.statusBars`/`systemBars`/`safeDrawing` top shows it. `MacWindowControlsHost`
  (`iosApp/iosApp/iOSApp.swift`) and `IosWindowControls` move the band out of the Compose controller's safe area,
  `MacWindowInsets` (`IosAppOnMacInsets.kt`) subtracts it from every top inset of the main scene (CMP also unions in the
  SwiftUI hosting view's corner-adapted region, which `additionalSafeAreaInsets` does not reach). Top bars pad the controls
  sideways (`windowControlsSides()`); a top-anchored surface without a top bar needs `windowControlsBand()`
  (`WindowControls.kt`).
- **Bottom band under scaffolds, floating bottom sheets.** CMP's phantom keyboard overlap, from two sources: UIKeyboard
  notifications (silenced by `ProvideIosAppOnMacInsets`) and `ComposeSceneKeyboardOffsetManager.start()` computing
  `overlap = kbHeight - (screen.bounds.height - viewBottomInScreen)`, which is positive without a keyboard when the Mac window
  is taller than `UIScreen.bounds` (clamped by `CmpScreenSpaceFix.swift`; only the first open layer gets it, a nested one starts
  with a zero frame). Material3 sheets are CMP Dialogs shortened by it and provide their own insets, so no CompositionLocal
  override reaches them. `-simulateMacInsets` and `-simulateTallMacWindow` reproduce both on a simulator.
- In shared UI pad top/IME insets only through `WindowInsets.*`, never `imePadding()`/`statusBarsPadding()`
  (`InsetModifierGuardTest`). In XCUITest measure a row inside a sheet (the sheet surface's accessibility frame is not its
  drawn frame); iPadOS 26 keeps an app's window size across launches.

## Kotlin/Native and ObjC export

- **Framework link fails only on the Mac** with `AssertionError at ObjCExportMapperKt.bridgeReturnType` (stack names no
  class; the container's `compileKotlinIos*` klib compiles stay green). Cause: ObjC export translates every public
  `:sharedUi` declaration plus the classes they reference, and new public API exposing controller types breaks it. Fix: annotate
  each new public declaration Swift never calls with `@kotlin.native.HiddenFromObjC` (needs
  `@file:OptIn(kotlin.experimental.ExperimentalObjCRefinement::class)`; not file-targetable; a visible subtype of a hidden type
  is an error, so hide implementers too). `ObjcExportHiddenGuardTest` covers the reading-stream directories. Run
  `scripts/mac-remote.sh gradle :sharedUi:linkDebugFrameworkIosSimulatorArm64` (~1 min warm) after adding public API.
  Bisect: copy the tree to a scratch dir, overlay `git archive <commit>`, delete files added since (use
  `git diff --no-renames --diff-filter=A`, renames hide added files), link from the copy.
- **Kotlin subclasses of ObjC classes have unpredictable runtime names.** Some are anonymous `<module>_kobjc<N>`
  (`SharedUi_kobjc15`), others keep their FQN (`SharedUiandroidx.compose.ui.window.OverlayInputView9`), so
  `objc_getClass("KotlinName")` or a name search fails. Log `NSStringFromClass(object_getClass(x))` first and match by shape
  (implemented selectors, `_kobjc` mark).
- **Scanning `objc_copyClassList`:** never index it as `ObjCClass` values. Converting a root class that is not an `NSObject`
  messages it (`NSForwarding ... does not implement methodSignatureForSelector`) and SIGTRAPs the whole test binary. Read the
  list as `COpaquePointerVar`, call `class_getName`/`class_getInstanceMethod` through `dlsym((-2L).toCPointer(), ...)`
  function pointers, and convert only the match (`interpretObjCPointerOrNull`). Example: `CmpKeyboardOverlap` in
  `IosAppOnMacInsets.kt`.

## WKWebView page background

The BibleView-JS page paints no background. On iOS, colouring `webView.backgroundColor` and `scrollView.backgroundColor` is not
enough (chrome dark, page still white: an opaque WKWebView paints its own white behind the page). Set the colour on the view,
the scroll view AND `underPageBackgroundColor`, with `opaque = false` (`IosReadingWebViews.applyBackground`). Only the Mac run
shows it; JVM tests cannot.

## Merging parallel iOS stream branches

A textually green merge still breaks tests no conflict marker points to: each stream passed its gates against its own base.

- Removed or changed APIs (e.g. `start()` made a suspend `ensureStarted`, `openDatabases()` made Main-dependent) leave other
  streams' tests uncompilable, or hung for ~3000 s on the Mac inside `runBlocking`.
- Test classes that were only ever compiled (never run on Native) show real test bugs on their first run.
- A fire-and-forget read before startup plus `resetForTest` closing Koin under a running coroutine kills the whole test
  process (signal 11 or 5). A crash that names a different test each run is a leaked background coroutine, not that test.
- Recipe: run the iOS test compiles first, then `native-tests sharedUi` from a clean result
  (`mac-remote.sh run "rm -rf sharedUi/build/test-results/iosSimulatorArm64Test"`) at least three times
  (`native-tests --force`). Never use the plain `gradle` step for `iosSimulatorArm64Test`: it boots no simulator, so UIKit
  window tests crash.
