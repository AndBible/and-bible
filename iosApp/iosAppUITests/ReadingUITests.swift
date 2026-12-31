import UIKit
import Vision
import XCTest

/// Reading view VoiceOver and WebView re-parenting (I2 phase 2 R2, Task 8). Real app on KJV: the tests launch with the
/// debug-only `-openRef John.3.16` on `-openDocument KJV` (see `IosDebugLaunchArgs.kt`), `-resetDatabases` (fresh
/// one-window workspace, installed modules kept) and `-standardTestFixture` (English UI, no disguise), so no test
/// inherits the windows, document or language another one left. When KJV is not installed (a `-resetData` test ran
/// before: Welcome, or NASB reading), the launch provisions it through the shared local KJV install helper;
/// the suite does not depend on the run order or an Easy start network download. Labels were confirmed against Mac trees.
final class ReadingUITests: RealAppUITestCase {
    /// 'Nicodemus' is a phrase label three times in KJV John 3 (verses 1, 4 and 9), in every pane showing the chapter.
    private let nicodemusPerPane = 3

    // MARK: helpers (launch, element, shot, attachTree, waitUntil, john3Shown, paneIds: RealAppUITestCase)

    private func launchReading(extraArguments: [String] = []) throws -> XCUIApplication {
        // KJV explicitly: a fresh workspace opens the first installed Bible, which other suites' fixtures can shadow.
        // `extraArguments` (e.g. the content size category of the Dynamic Type tests) go after the fixed ones.
        let arguments = ["-standardTestFixture", "-resetDatabases", "-openDocument", "KJV", "-openRef", "John.3.16"] + extraArguments
        var app = launch(arguments)
        let noticeClose = app.buttons["Close"]
        if noticeClose.waitForExistence(timeout: 5) { noticeClose.tap() }
        func dismissReleaseNotice(_ app: XCUIApplication) {
            if app.staticTexts["Your Bible, now on every device"].exists && app.buttons["Close"].exists {
                app.buttons["Close"].tap()
            }
        }
        let welcome = element(app, "welcome-screen"), host = element(app, "reading-host")
        let arrived = waitUntil(timeout: 60) {
            // The first stable launch can cover the reading host with the release notice.
            dismissReleaseNotice(app)
            return welcome.exists || host.exists
        }
        XCTAssertTrue(arrived, "neither Welcome nor reading shown")
        // NASB also renders John 3 with three 'Nicodemus' labels. It is not the KJV fixture: the
        // rail queries and Strong's tests below require KJV, which may not be installed after onboarding.
        if welcome.exists || !kjvJohn3Shown(app, timeout: 30) {
            app.terminate()
            ensureKJVInstalled()
            app = launch(arguments)
        }
        let hostShown = waitUntil(timeout: 60) {
            dismissReleaseNotice(app)
            return element(app, "reading-host").exists
        }
        XCTAssertTrue(hostShown, "reading host not shown")
        let fixtureShown = kjvJohn3Shown(app, timeout: 60)
        if !fixtureShown { attachTree(app, "reading-fixture-not-kjv-john3") }
        XCTAssertTrue(fixtureShown, "KJV John 3 must be active before using KJV rail tabs or Strong's links")
        return app
    }

    private func kjvJohn3Shown(_ app: XCUIApplication, timeout: TimeInterval) -> Bool {
        let module = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'King James Version'")).firstMatch
        return module.waitForExistence(timeout: timeout) && john3Shown(app, timeout: timeout)
    }

    /// All 'Nicodemus' labels in the whole app tree (every pane's web view together). The query returns each element
    /// once, so nested WebView-type elements of one WKWebView do not inflate it: a Mac run counted 3 per pane.
    private func nicodemusInWebViews(_ app: XCUIApplication) -> Int {
        app.webViews.staticTexts.matching(NSPredicate(format: "label == 'Nicodemus'")).count
    }

    /// Same count over `app.staticTexts` (not restricted to web view ancestors), recorded as a cross-check.
    private func nicodemusInApp(_ app: XCUIApplication) -> Int {
        app.staticTexts.matching(NSPredicate(format: "label == 'Nicodemus'")).count
    }

    /// There are `count` distinct panes and exactly `count` x [nicodemusPerPane] 'Nicodemus' labels in the whole tree:
    /// the chapter once per pane. Fails on a pane without text (too low) and on a duplicated pane (too high), unlike a
    /// per-pane `firstMatch` lookup. Both counts are attached; the assertion uses the web view one.
    private func assertTextOncePerPane(_ app: XCUIApplication, panes count: Int, _ step: String) {
        let expected = count * nicodemusPerPane
        let ok = waitUntil(timeout: 30) {
            paneIds(app).count == count && nicodemusInWebViews(app) == expected
        }
        let summary = "panes=\(paneIds(app)) webViewLabels=\(nicodemusInWebViews(app)) appLabels=\(nicodemusInApp(app))"
        let a = XCTAttachment(string: summary); a.name = "text-once-\(step)"; a.lifetime = .keepAlways; add(a)
        if !ok { attachTree(app, step) }
        XCTAssertTrue(ok, "\(step): expected \(count) panes and \(expected) 'Nicodemus' labels (the chapter once per pane), got \(summary)")
    }

    /// The tab-rail buttons that stand for windows (labelled with the module, 'KJV' here).
    private func windowTabs(_ app: XCUIApplication) -> [XCUIElement] {
        app.buttons.matching(NSPredicate(format: "label CONTAINS 'KJV'")).allElementsBoundByIndex
    }

    /// Exact label match only (items that open a dialog carry a trailing " …"), so a "Close" elsewhere is not hit.
    private func tapMenuItem(_ app: XCUIApplication, _ labels: [String], _ step: String) {
        for label in labels {
            let item = app.buttons.matching(NSPredicate(format: "label == %@ OR label == %@", label, label + " …")).firstMatch
            if item.waitForExistence(timeout: 5) { item.tap(); return }
        }
        attachTree(app, "\(step)-no-menu-item")
        XCTFail("\(step): none of the menu items \(labels) exists")
    }

    /// Adds a window: the rail's '+' ("New window") while there is one window, else the long-press menu of a tab.
    private func addWindow(_ app: XCUIApplication, from windows: Int) {
        let plus = app.buttons["New window"]
        if windows == 1, plus.waitForExistence(timeout: 10) {
            plus.tap()
        } else if let tab = windowTabs(app).first {
            tab.press(forDuration: 1.0)
            tapMenuItem(app, ["New window"], "add window to \(windows)")
        } else {
            attachTree(app, "add-window-no-control")
            XCTFail("no control to add a window with \(windows) window(s)")
        }
        assertTextOncePerPane(app, panes: windows + 1, "after adding window \(windows + 1)")
    }

    /// Closes the window of the rail tab at `index` through its long-press menu.
    private func closeWindow(_ app: XCUIApplication, tabIndex index: Int, expectingPanes remaining: Int) {
        let tabs = windowTabs(app)
        guard tabs.count > index else {
            attachTree(app, "close-no-tab")
            XCTFail("rail has \(tabs.count) window tabs, wanted index \(index)")
            return
        }
        tabs[index].press(forDuration: 1.0)
        tapMenuItem(app, ["Close"], "close window")
        assertTextOncePerPane(app, panes: remaining, "after closing the middle window")
    }

    // MARK: tests

    /// Split into three windows, close the middle one, add one again: every pane shows the verse text exactly once in
    /// the accessibility tree (a re-parented WKWebView must neither drop out nor appear twice), the closed window's pane
    /// is gone and the reopened window gets a fresh pane id (its own session and web view).
    func testSplitThreeCloseMiddleReopenKeepsTextOnce() throws {
        // Reproduce the smoke ordering that exposed #3974: no KJV left by an earlier test.
        // The shared launch helper must establish KJV, not accept the bundled NASB's John 3.
        let empty = launch(["-standardTestFixture", "-resetData"])
        XCTAssertTrue(element(empty, "welcome-screen").waitForExistence(timeout: 60), "fresh fixture must show Welcome")
        empty.terminate()
        let app = try launchReading()
        assertTextOncePerPane(app, panes: 1, "single window")
        addWindow(app, from: 1)
        addWindow(app, from: 2)
        let three = paneIds(app)
        XCTAssertEqual(three.count, 3, "three windows expected, got \(three)")
        shot(app, "split-three")

        closeWindow(app, tabIndex: 1, expectingPanes: 2)
        let afterClose = paneIds(app)
        XCTAssertEqual(Set(afterClose).subtracting(three), [], "closing created a pane: \(afterClose)")
        XCTAssertEqual(Set(three).subtracting(afterClose).count, 1, "exactly one pane must be gone: \(three) -> \(afterClose)")

        addWindow(app, from: 2)
        let reopened = paneIds(app)
        XCTAssertEqual(reopened.count, 3, "three panes after reopening, got \(reopened)")
        XCTAssertEqual(Set(reopened).subtracting(afterClose).count, 1, "the reopened window gets its own new pane: \(reopened)")
        shot(app, "split-three-reopened")
    }

    /// WebKit kills the WebContent process of a hidden app (Mac: AndBible on another virtual desktop for a while); the
    /// pages restart on the same native sessions. With the debug-only `-killWebContentOnBackground` the app SIGKILLs its
    /// reading WebViews' content processes when it resigns active (`IosWebContentKillHook.kt`; the app log then shows
    /// `I0-WEBVIEW-KILL` and `I0-WEBVIEW-TERMINATED` per pane). Back in the foreground every pane must show
    /// the chapter again, not stay in its loading state (the restarted page reported client ready, and the session had
    /// considered its document already delivered).
    func testPanesRecoverAfterWebContentKilledInBackground() throws {
        let app = try launchReading(extraArguments: ["-killWebContentOnBackground"])
        addWindow(app, from: 1)
        assertTextOncePerPane(app, panes: 2, "before background")

        sendToBackground(app)
        app.activate()
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 30), "reading host not shown after foreground")
        assertTextOncePerPane(app, panes: 2, "after the WebContent processes were killed in background")
        shot(app, "after-webcontent-kill")

        // A second round: a page that restarted once must survive the next restart too.
        sendToBackground(app)
        app.activate()
        assertTextOncePerPane(app, panes: 2, "after the second kill")
    }

    /// Issue #4004: on the Mac a pane stayed blank after AndBible was hidden on another virtual desktop for a long time,
    /// with no termination for `IosNavDelegate` to recover from. With the debug-only `-stopWebContentOnBackground` the
    /// app SIGSTOPs its reading WebViews' content processes when it resigns active: the pages are alive but hung, WebKit
    /// reports nothing and a reload goes to the same hung process. Back in the foreground the liveness probe
    /// (`IosPaneLiveness`, app log `I0-WEBVIEW-DEAD <windowId>: Unresponsive`) must rebuild each pane with a new web
    /// view. Nothing is queried for the first seconds after activation: an accessibility snapshot of a hung page blocks
    /// XCUITest for a minute.
    func testPanesRecoverAfterWebContentHungInBackground() throws {
        let app = try launchReading(extraArguments: ["-stopWebContentOnBackground"])
        addWindow(app, from: 1)
        assertTextOncePerPane(app, panes: 2, "before background")

        for round in 1...2 {
            sendToBackground(app)
            app.activate()
            sleep(20)
            XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 30), "reading host not shown after foreground")
            assertTextOncePerPane(app, panes: 2, "after the WebContent processes hung in background, round \(round)")
            shot(app, "after-webcontent-hung-\(round)")
        }
    }

    /// Opens a sheet over the reading view and dismisses it: the panes (re-parented by Compose when the sheet host
    /// recomposes) must still expose their text once, and VoiceOver's order (the tree order of the panes) must follow
    /// the visual order (top-to-bottom, then left-to-right).
    func testReparentAfterSheetKeepsVoiceOverOrder() throws {
        let app = try launchReading()
        addWindow(app, from: 1)
        let before = paneIds(app)
        XCTAssertEqual(before.count, 2)

        // A sheet reachable on every device: the toolbar title opens the key chooser quick sheet (the Workspaces and
        // Find buttons only fit the toolbar on wide screens), whose header has a "Close" button.
        guard let title = toolbarTitle(app) else {
            attachTree(app, "no-sheet-opener")
            XCTFail("no toolbar title to open the key chooser sheet from")
            return
        }
        title.tap()
        useSheetForBookChooser(app)
        let sheetUp = quickSheetShown(app, timeout: 15)
        shot(app, "sheet-open")
        if !sheetUp { attachTree(app, "sheet-not-open") }
        XCTAssertTrue(sheetUp, "tapping the title did not open the key chooser sheet")
        closeQuickSheet(app, "key chooser")

        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 15), "reading host not back after the sheet")
        XCTAssertEqual(paneIds(app), before, "panes changed across the sheet (a pane was recreated)")
        assertTextOncePerPane(app, panes: 2, "after the sheet")

        // The tree order of the panes follows the visual order.
        let frames = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
            .allElementsBoundByIndex.map { (id: $0.identifier, frame: $0.frame) }
        var seen = Set<String>(), ordered: [(id: String, frame: CGRect)] = []
        for f in frames where seen.insert(f.id).inserted { ordered.append(f) }
        for (a, b) in zip(ordered, ordered.dropFirst()) {
            let inOrder = a.frame.minY < b.frame.minY - 1 || (abs(a.frame.minY - b.frame.minY) <= 1 && a.frame.minX <= b.frame.minX)
            if !inOrder { attachTree(app, "voiceover-order") }
            XCTAssertTrue(inOrder, "VoiceOver order differs from the visual order: \(a.id) \(a.frame) before \(b.id) \(b.frame)")
        }
    }

    /// iOS 17+ accessibility audit of the reading surfaces (toolbar and window buttons, overflow, drawer, pane menu, a
    /// quick sheet, the speak bar and search-in-place; the selection menu is UIKit-owned and the full-screen overlay has
    /// no stable opener yet, both are not audited). FAILS on any finding: every finding of every surface is collected
    /// first, so one run lists them all, and the failure message (also attached as `a11y-findings`) gives surface,
    /// audit type, element type / label / identifier / frame and the audit's own description. An audit that does not
    /// finish in time is a runner problem and skips.
    func testAccessibilityAuditReading() throws {
        guard #available(iOS 17.0, *) else { throw XCTSkip("performAccessibilityAudit needs iOS 17") }
        try auditReadingSurfaces()
    }

    @available(iOS 17.0, *)
    private func auditReadingSurfaces() throws {
        continueAfterFailure = true
        var findings: [String] = []
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }

        // Surface name; whether it needs landscape on an iPhone (the toolbar fits Find and Speak only there); how many
        // element-less "potentially inaccessible text" detections of a popup / sheet window are tolerated
        // (0 = none, the surface is in the main window); opener.
        let surfaces: [(name: String, landscape: Bool, detectionCap: Int, open: (XCUIApplication) -> Bool)] = [
            ("reading with two panes (toolbar, window buttons)", false, 0, { app in
                self.addWindow(app, from: 1); return true
            }),
            ("overflow menu", false, 9, { app in
                let more = self.byLabel(app, "More options")
                guard more.waitForExistence(timeout: 10) else { return false }
                more.tap()
                return app.buttons["Night mode"].waitForExistence(timeout: 10)
            }),
            ("drawer", false, 0, { app in
                let menu = app.buttons["Menu"]
                guard menu.waitForExistence(timeout: 10) else { return false }
                menu.tap()
                return self.byLabel(app, "History").waitForExistence(timeout: 10)
            }),
            ("pane menu", false, 14, { app in
                self.addWindow(app, from: 1)
                guard let tab = self.windowTabs(app).first else { return false }
                tab.press(forDuration: 1.0)
                return app.buttons.matching(NSPredicate(format: "label == 'Maximise' OR label == 'Maximise …'"))
                    .firstMatch.waitForExistence(timeout: 10)
            }),
            ("key chooser quick sheet", false, 4, { app in
                guard let title = self.toolbarTitle(app) else { return false }
                title.tap()
                useSheetForBookChooser(app)
                return self.quickSheetShown(app, timeout: 15)
            }),
            ("speak bar", true, 0, { app in
                let speak = self.byLabel(app, "Speak")
                guard speak.waitForExistence(timeout: 10) else { return false }
                speak.tap()
                return self.byLabel(app, "Next").waitForExistence(timeout: 15)
            }),
            ("search in place", true, 0, { app in
                let find = self.byLabel(app, "Find")
                guard find.waitForExistence(timeout: 10) else { return false }
                find.tap()
                return self.element(app, "reading-search-field").waitForExistence(timeout: 15)
            }),
        ]

        var app = try launchReading()
        for (index, surface) in surfaces.enumerated() {
            if index > 0 {
                if !isPad { device.orientation = surface.landscape ? .landscapeLeft : .portrait }
                app = try relaunchReading(app)
            }
            guard surface.open(app) else {
                attachTree(app, "audit-\(surface.name)-not-reachable")
                XCTFail("audit: surface '\(surface.name)' could not be opened, so it was not audited")
                continue
            }
            shot(app, "audit-\(surface.name)")
            try audit(app, surface: surface.name, detectionCap: surface.detectionCap, into: &findings)
        }

        let note = XCTAttachment(string: "Not audited: selection menu (UIKit-owned), full-screen overlay (no stable opener)")
        note.name = "a11y-not-audited"; note.lifetime = .keepAlways; add(note)
        let report = "\(findings.count) accessibility finding(s):\n" + findings.joined(separator: "\n")
        let attachment = XCTAttachment(string: report); attachment.name = "a11y-findings"; attachment.lifetime = .keepAlways
        add(attachment)
        XCTAssertTrue(findings.isEmpty, report)
    }

    /// The labels of all static texts under the pane web views, read with ONE snapshot per web view (a snapshot is a
    /// single round trip; resolving each of the 500+ word elements of an iPad pane through its own query took 0.36 s each
    /// and timed the run out). Non-empty labels only; empty when no pane web view is in the tree or a snapshot fails.
    private func bibleWebViewWords(_ app: XCUIApplication) -> Set<String> {
        func collect(_ snapshot: XCUIElementSnapshot, into words: inout Set<String>) {
            if snapshot.elementType == .staticText, !snapshot.label.isEmpty { words.insert(snapshot.label) }
            for child in snapshot.children { collect(child, into: &words) }
        }
        var words = Set<String>()
        let webViews = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
        for webView in webViews.allElementsBoundByIndex {   // a handful of panes, not the words
            if let snapshot = try? webView.snapshot() { collect(snapshot, into: &words) }
        }
        return words
    }

    /// Audits what is on screen and appends one line per finding to `findings`. The handler returns true for every issue
    /// so the audit itself does not stop at the first one; the test fails on the collected list afterwards.
    ///
    /// Filters (R3, each with its reason): Bible text words inside a pane web view (hit area only), and the visual text
    /// detection ("Potentially inaccessible text", no element) on popup / sheet windows, capped at `detectionCap`
    /// (what the Mac run showed: pane menu 14, overflow 9, key chooser sheet 4): a surplus detection is a finding and
    /// fails. Chrome findings are never filtered. Both are T14 status notes.
    @available(iOS 17.0, *)
    private func audit(_ app: XCUIApplication, surface: String, detectionCap: Int, into findings: inout [String]) throws {
        // The words of the Bible text under the pane web views, read once per surface (a per-issue query risks the
        // audit timeout). Empty when a modal window hides the panes from the tree, which is fine: no hit-area findings.
        let webViewWords = bibleWebViewWords(app)
        let knownLimitations: [(reason: String, matches: (XCUIAccessibilityAuditIssue) -> Bool)] = [
            // R3 decision (T14 status): the Bible text runs. WebKit exposes every word / punctuation mark / verse number
            // inside the pane's WKWebView as its own tiny static text (labels ',' '.' 'in' '¶' '17' ...). The text is
            // scaled by the user's own font_size_multiplier, not by chrome, and a word of running text is not a control.
            // The audit reports those elements' frames in the web content's own coordinate space (small or negative
            // values), so frame arithmetic cannot identify them; the hierarchy does: the element must be one of the
            // static texts under a pane web view (same label, tiny size). Only hit area, only static texts.
            ("Bible text word inside a pane web view (hit area of running text; scaled by font_size_multiplier)", { issue in
                guard issue.auditType == .hitRegion, let element = issue.element, element.elementType == .staticText,
                      !element.label.isEmpty, element.frame.width < 60, element.frame.height < 60 else { return false }
                return webViewWords.contains(element.label)
            }),
        ]
        var found: [String] = []
        var detectionFiltered = 0
        do {
            try app.performAccessibilityAudit { issue in
                if let limitation = knownLimitations.first(where: { $0.matches(issue) }) {
                    let a = XCTAttachment(string: "[\(surface)] filtered (\(limitation.reason)): \(issue.compactDescription)")
                    a.name = "a11y-filtered"; a.lifetime = .keepAlways; self.add(a)
                    return true
                }
                // R3 decision (T14 status): "Potentially inaccessible text" (elementDetection) is the audit's visual text
                // detection and reports no element. It fired only on surfaces drawn in their own window (overflow and
                // pane menu popups, the key chooser sheet), never on the drawer (same Compose text, main window). Every
                // row of those popups is found and tapped by label in the Task 9 tests, so the text IS in the tree.
                // Capped per surface: a detection beyond the cap is a new finding and fails.
                if issue.auditType == .elementDetection, issue.element == nil, detectionFiltered < detectionCap {
                    detectionFiltered += 1
                    let a = XCTAttachment(string: "[\(surface)] filtered detection \(detectionFiltered)/\(detectionCap) (popup window text detection): \(issue.compactDescription)")
                    a.name = "a11y-filtered"; a.lifetime = .keepAlways; self.add(a)
                    return true
                }
                let element = issue.element.map {
                    "elementType=\($0.elementType.rawValue) label='\($0.label)' identifier='\($0.identifier)' frame=\($0.frame)"
                } ?? "element=none"
                found.append("[\(surface)] auditType=\(issue.auditType.rawValue) \(element) :: \(issue.compactDescription) | \(issue.detailedDescription)")
                return true   // collected, reported and failed after all surfaces
            }
        } catch let error as NSError where error.domain == "com.apple.xcode.xctest.accessibilityAudit" && error.code == -56 {
            // Keep what was found so far visible before skipping.
            let partial = "audit of '\(surface)' timed out; findings so far:\n" + (findings + found).joined(separator: "\n")
            let a = XCTAttachment(string: partial); a.name = "a11y-findings-partial"; a.lifetime = .keepAlways; add(a)
            throw XCTSkip("Accessibility audit did not complete in time on this runner")
        }
        findings.append(contentsOf: found)
    }

    // MARK: Task 9 helpers (labels from the Kotlin sources: see the notes on each test)

    /// Any element type with exactly this label. Compose icon buttons are merged `Row`s whose label is the icon's
    /// contentDescription; which XCUIElement type they surface as is not known, so the type is not restricted.
    private func byLabel(_ app: XCUIApplication, _ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }


    /// A fresh process on the reading view (the previous one is terminated first), for steps that leave the toolbar in
    /// a state with no way back (the search row, the speak bar).
    private func relaunchReading(_ app: XCUIApplication, extraArguments: [String] = []) throws -> XCUIApplication {
        app.terminate()
        return try launchReading(extraArguments: extraArguments)
    }

    /// The open quick sheet's surface (`AbQuickSheetTag`). Not `ReadingQuickSheetTag`: that tags a zero-size box in the
    /// main window while `ModalBottomSheet` draws in its own window, so XCUITest never sees it.
    private func quickSheet(_ app: XCUIApplication) -> XCUIElement { element(app, "ab-quick-sheet") }

    private func quickSheetShown(_ app: XCUIApplication, timeout: TimeInterval) -> Bool {
        quickSheet(app).waitForExistence(timeout: timeout)
    }

    /// Closes the open quick sheet with the sheet header's close button (`settingsEditorClose` = "Close") and waits
    /// for the sheet to leave the tree. Returns false (tree attached) when it stays.
    @discardableResult
    private func closeQuickSheet(_ app: XCUIApplication, _ step: String) -> Bool {
        let close = app.buttons["Close"]
        guard close.waitForExistence(timeout: 10) else {
            attachTree(app, "\(step)-no-close-button")
            XCTFail("\(step): the sheet has no Close button")
            return false
        }
        close.tap()
        let gone = waitUntil(timeout: 10) { !quickSheet(app).exists }
        if !gone { attachTree(app, "\(step)-sheet-stuck") }
        XCTAssertTrue(gone, "\(step): the sheet is still shown after Close")
        return gone
    }

    /// The pane identifiers whose web view is actually on screen (hittable), as opposed to merely in the tree.
    private func visiblePaneIds(_ app: XCUIApplication) -> [String] {
        let ids = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
            .allElementsBoundByIndex.filter { $0.isHittable }.map(\.identifier)
        return Array(Set(ids)).sorted()
    }

    /// The toolbar's page title ("John 3:16" style): a static text starting with the book name in the top strip of
    /// the screen, so the chapter heading inside a web view is not hit.
    private func toolbarTitle(_ app: XCUIApplication) -> XCUIElement? {
        app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'John'")).allElementsBoundByIndex
            .first { $0.frame.minY < 160 && $0.frame.height > 0 }
    }

    // MARK: Task 9 tests

    /// A bottom sheet sits on the window's bottom edge (Mac report on TestFlight 6.0.1238: the Workspaces sheet floated
    /// about 5 cm above it). Checked on a fresh launch and again after the search field had the keyboard: Compose
    /// shortens a dialog by the keyboard overlap, so a stale keyboard frame would lift the sheet. On the iPad also after
    /// resizing the (iPadOS 26) window, the closest the simulator gets to a Mac window. None of these reproduce the Mac
    /// report; the Mac itself logs SHEET-GEOMETRY / MAC-GEOMETRY / MAC-KEYBOARD lines for it.
    func testQuickSheetSitsOnWindowBottom() throws {
        continueAfterFailure = true
        if !isPad {
            // Portrait iPhone has no room for the Find button (see testToolbarActionsOpenTheirDestinations).
            let device = XCUIDevice.shared
            addTeardownBlock { device.orientation = .portrait }
            device.orientation = .landscapeLeft
        }
        let app = try launchReading()
        if isPad {
            // iPadOS 26 remembers an app's window size across launches: start from, and leave behind, a full-size
            // window so the other suites on this shared simulator are not run in a small one.
            maximizePadWindow(app)
            addTeardownBlock { [self] in maximizePadWindow(XCUIApplication()) }
        }

        func checkWorkspacesSheet(_ step: String) {
            guard let gap = workspacesSheetGap(app, step) else { return }
            // Below the footer: at most the bottom safe area (34 pt home indicator) and the sheet's own padding. The
            // Mac report was a gap of about 5 cm (well over 100 pt).
            XCTAssertLessThanOrEqual(gap, 80, "\(step): the sheet's last row ends \(gap) pt above the window bottom")
            XCTAssertGreaterThanOrEqual(gap, 0, "\(step): the sheet's last row ends below the window")
        }

        checkWorkspacesSheet("fresh")

        let find = byLabel(app, "Find")
        XCTAssertTrue(find.waitForExistence(timeout: 10), "no 'Find' toolbar button: the keyboard step is not tested")
        if find.exists {
            find.tap()
            let field = element(app, "reading-search-field")
            XCTAssertTrue(field.waitForExistence(timeout: 15), "the search field did not open")
            if field.exists {
                field.tap()
                field.typeText("love")
                _ = waitUntil(timeout: 2) { false }
                shot(app, "search-keyboard")
                // Leave the search the way a user does: back to the reading view.
                let close = byLabel(app, "Close search")   // search_close: the search bar's back arrow
                XCTAssertTrue(close.waitForExistence(timeout: 5), "no 'Close search' button")
                if close.exists { close.tap() }
                _ = waitUntil(timeout: 3) { false }
            }
        }
        checkWorkspacesSheet("after-keyboard")

        // iPadOS 26 windows are resizable (the grabber in the bottom-trailing corner), as the app's window on a Mac is:
        // shrink the window after a sheet has been shown once, then show it again.
        if isPad {
            let before = app.windows.firstMatch.frame
            let corner = screenPoint(before.maxX - 4, before.maxY - 4)
            corner.press(forDuration: 0.6, thenDragTo: corner.withOffset(CGVector(dx: -250, dy: -350)))
            _ = waitUntil(timeout: 3) { false }
            let after = app.windows.firstMatch.frame
            NSLog("%@", "SHEET-GEOMETRY-TEST resize: window \(before) -> \(after)")
            XCTAssertNotEqual(before, after, "the corner drag did not resize the window")
            shot(app, "resized-window")
            checkWorkspacesSheet("resized")
        }
    }

    /// Opens the Workspaces quick sheet (toolbar button where it fits, else the overflow row), measures how far its
    /// last row (the "Manage workspaces" footer) ends above the window's bottom edge, and closes it again. Nil (with a
    /// recorded failure) when the sheet could not be opened or measured.
    private func workspacesSheetGap(_ app: XCUIApplication, _ step: String) -> CGFloat? {
        let ws = byLabel(app, "Workspaces")
        if ws.waitForExistence(timeout: 5) && ws.isHittable {
            ws.tap()
        } else {
            let more = byLabel(app, "More options")
            guard more.waitForExistence(timeout: 10) else {
                attachTree(app, "\(step)-no-overflow"); XCTFail("\(step): no 'More options' toolbar button"); return nil
            }
            more.tap()
            let row = app.descendants(matching: .any)
                .matching(NSPredicate(format: "label == 'Workspaces' OR label == 'Workspaces …'")).firstMatch
            guard row.waitForExistence(timeout: 10) else {
                attachTree(app, "\(step)-no-row"); XCTFail("\(step): no 'Workspaces' overflow row"); return nil
            }
            row.tap()
        }
        guard quickSheetShown(app, timeout: 15) else {
            attachTree(app, "\(step)-sheet-not-shown"); XCTFail("\(step): the workspaces sheet did not open"); return nil
        }
        // Let the slide-in settle before measuring.
        _ = waitUntil(timeout: 3) { false }
        // The sheet surface's own accessibility frame is not its drawn frame (Compose reports it unoffset), so
        // measure the sheet's last row, the "Manage workspaces" footer.
        let footer = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Manage workspaces'")).firstMatch
        guard footer.waitForExistence(timeout: 10) else {
            attachTree(app, "\(step)-no-footer"); XCTFail("\(step): the sheet has no 'Manage workspaces' row"); return nil
        }
        let window = app.windows.firstMatch.frame
        let gap = window.maxY - footer.frame.maxY
        NSLog("%@", "SHEET-GEOMETRY-TEST \(step): window=\(window) footer=\(footer.frame) gap=\(gap)")
        shot(app, "\(step)-workspaces-sheet")
        closeQuickSheet(app, step)
        return gap
    }

    /// The keyboard overlap that every Compose dialog and sheet is shortened by, with and without the iOS-app-on-Mac
    /// correction (`IosAppOnMacInsets.kt`). The Mac has no software keyboard, yet Compose computed an overlap there that
    /// floated sheets ~5 cm above the window bottom; the correction silences Compose's keyboard listener. The simulator
    /// keyboard is real, so it shows both sides with the "New workspace name" dialog (a Compose dialog with a text field):
    /// - normally the dialog moves up when its field takes the keyboard, and the field ends above the keyboard;
    /// - launched with `-simulateMacInsets` (the Mac path, debug builds only) the dialog stays where it was: the listener
    ///   really is silenced (a renamed Compose class would leave it lifted, and this red).
    func testMacInsetsKeepDialogOffTheKeyboard() throws {
        continueAfterFailure = false
        func measure(_ extra: [String], _ step: String) -> (shift: CGFloat, field: CGRect, keyboard: CGRect)? {
            let app: XCUIApplication
            do { app = try launchReading(extraArguments: extra) } catch { XCTFail("\(step): launch failed: \(error)"); return nil }
            if isPad { maximizePadWindow(app) }
            guard openWorkspaceSelector(app, step) else { return nil }
            byLabel(app, "New").tap()
            let field = app.textViews.firstMatch
            guard field.waitForExistence(timeout: 10) else {
                attachTree(app, "\(step)-no-field"); XCTFail("\(step): the name dialog has no text field"); return nil
            }
            _ = waitUntil(timeout: 5) { !app.keyboards.firstMatch.exists }
            guard !app.keyboards.firstMatch.exists else {
                XCTFail("\(step): the keyboard is already up before the field is tapped; nothing to compare"); return nil
            }
            _ = waitUntil(timeout: 1) { false }
            let before = field.frame
            field.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            let keyboard = app.keyboards.firstMatch
            guard keyboard.waitForExistence(timeout: 10), keyboard.frame.height > 150 else {
                attachTree(app, "\(step)-no-keyboard")
                XCTFail("\(step): no software keyboard (simulator hardware keyboard connected?)"); return nil
            }
            _ = waitUntil(timeout: 2) { false }
            let after = field.frame
            shot(app, "\(step)-dialog-keyboard")
            NSLog("%@", "MAC-INSETS-TEST \(step): field \(before) -> \(after) keyboard=\(keyboard.frame)")
            if isPad { maximizePadWindow(app) }
            return (before.midY - after.midY, after, keyboard.frame)
        }

        guard let normal = measure([], "normal") else { return }
        XCTAssertGreaterThan(normal.shift, 60, "the dialog did not move up with the keyboard (shift \(normal.shift) pt)")
        XCTAssertLessThanOrEqual(normal.field.maxY, normal.keyboard.minY + 1, "the dialog's field stays under the keyboard")

        guard let mac = measure(["-simulateMacInsets"], "mac-path") else { return }
        XCTAssertLessThan(abs(mac.shift), 20, "on the Mac path the dialog still moves with the keyboard (shift \(mac.shift) pt)")
    }

    /// A point in screen coordinates (SpringBoard's frame is the whole screen; the app's is its window).
    private func screenPoint(_ x: CGFloat, _ y: CGFloat) -> XCUICoordinate {
        XCUIApplication(bundleIdentifier: "com.apple.springboard").coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: x, dy: y))
    }

    /// Makes the app's iPadOS 26 window full size: drags it by its top edge to the top-leading corner, then drags its
    /// bottom-trailing resize grabber to the screen's corner. No-op when the window already fills the screen.
    private func maximizePadWindow(_ app: XCUIApplication) {
        let screen = XCUIApplication(bundleIdentifier: "com.apple.springboard").frame
        var window = app.windows.firstMatch.frame
        guard window.width < screen.width - 1 || window.height < screen.height - 1 else { return }
        if window.minX > 1 || window.minY > 30 {
            // The strip above the toolbar, clear of the window controls at its leading end.
            let grab = screenPoint(window.midX + 60, window.minY + 8)
            grab.press(forDuration: 0.6, thenDragTo: screenPoint(window.width / 2 + 60, 8))
            _ = waitUntil(timeout: 2) { false }
            window = app.windows.firstMatch.frame
        }
        screenPoint(window.maxX - 4, window.maxY - 4).press(forDuration: 0.6, thenDragTo: screenPoint(screen.maxX - 1, screen.maxY - 1))
        _ = waitUntil(timeout: 2) { false }
        NSLog("%@", "SHEET-GEOMETRY-TEST maximize: window \(app.windows.firstMatch.frame) screen \(screen)")
    }

    /// Toolbar actions and where they lead. Labels are the toolbar's contentDescriptions (strings.xml): search is
    /// "Find" (NOT "Search"), speak "Speak", the workspace button "Workspaces", the overflow "More options".
    /// Each action runs in a fresh process and records its own failure (`continueAfterFailure` on), so one dead
    /// toolbar button does not hide the others.
    ///
    /// The toolbar shows as many quick buttons as fit half its width and leave the title its minimum
    /// (`fitToolbarButtons`): an iPhone in portrait fits only Bible, Commentary and Strong's, so the iPhone runs this
    /// test in landscape, where all fit.
    func testToolbarActionsOpenTheirDestinations() throws {
        continueAfterFailure = true
        if !isPad {
            let device = XCUIDevice.shared
            addTeardownBlock { device.orientation = .portrait }
            device.orientation = .landscapeLeft
        }
        var app = try launchReading()

        XCTContext.runActivity(named: "search opens the search field") { _ in
            let find = byLabel(app, "Find")
            guard find.waitForExistence(timeout: 10) else {
                attachTree(app, "toolbar-no-find"); XCTFail("no 'Find' toolbar button"); return
            }
            find.tap()
            let field = element(app, "reading-search-field")   // SEARCH_FIELD_TAG
            let shown = field.waitForExistence(timeout: 15)
            if !shown { attachTree(app, "search-not-shown") }
            XCTAssertTrue(shown, "tapping Find did not open the search field")
            shot(app, "toolbar-search")
        }

        XCTContext.runActivity(named: "speak shows the transport bar") { _ in
            app = (try? relaunchReading(app)) ?? app
            let speak = byLabel(app, "Speak")
            guard speak.waitForExistence(timeout: 10) else {
                attachTree(app, "toolbar-no-speak"); XCTFail("no 'Speak' toolbar button"); return
            }
            speak.tap()
            // The transport bar has Previous / Next (speak_previous, speak_next) next to play-pause.
            let next = byLabel(app, "Next")
            let shown = next.waitForExistence(timeout: 15)
            if !shown { attachTree(app, "speak-bar-not-shown") }
            XCTAssertTrue(shown, "tapping Speak did not show the speak transport bar (no 'Next' control)")
            shot(app, "toolbar-speak")
        }

        XCTContext.runActivity(named: "workspace opens the workspaces sheet") { _ in
            app = (try? relaunchReading(app)) ?? app
            let ws = byLabel(app, "Workspaces")
            guard ws.waitForExistence(timeout: 10) else {
                attachTree(app, "toolbar-no-workspaces"); XCTFail("no 'Workspaces' toolbar button"); return
            }
            ws.tap()
            let shown = quickSheet(app).waitForExistence(timeout: 15)
            if !shown { attachTree(app, "workspace-sheet-not-shown") }
            XCTAssertTrue(shown, "tapping Workspaces did not open the workspaces quick sheet")
            if shown { closeQuickSheet(app, "workspaces") }
        }

        XCTContext.runActivity(named: "overflow opens a menu") { _ in
            app = (try? relaunchReading(app)) ?? app
            let more = byLabel(app, "More options")
            guard more.waitForExistence(timeout: 10) else {
                attachTree(app, "toolbar-no-overflow"); XCTFail("no 'More options' toolbar button"); return
            }
            more.tap()
            // The rows always present in `ReadingOverflowController.build()`. Not an element-count check: the modal
            // popup hides the reading view from the tree, so the count drops when the menu opens.
            let shown = ["Night mode", "All text options …"].allSatisfy { app.buttons[$0].waitForExistence(timeout: 10) }
            if !shown { attachTree(app, "overflow-not-shown") }
            XCTAssertTrue(shown, "tapping More options did not show the overflow menu (Night mode, All text options …)")
            shot(app, "toolbar-overflow")
        }
    }

    /// Split, maximise, minimise: the window pane menu rows are "Maximise" and "Minimise" (strings windowMaximise /
    /// windowMinimise; "Minimise" is disabled when the window is not minimisable) and the rail's leading control while a
    /// window is maximised is "Restore all windows" (window_unmaximise). Pane visibility is measured with isHittable
    /// on the `bible-webview-<id>` elements, not tree presence.
    func testSplitMaximiseMinimiseWindows() throws {
        let app = try launchReading()
        addWindow(app, from: 1)
        XCTAssertEqual(visiblePaneIds(app).count, 2, "two panes must both be visible after the split: \(visiblePaneIds(app))")

        // Maximise the first window.
        guard let tab = windowTabs(app).first else {
            attachTree(app, "maximise-no-tab"); XCTFail("no window tab to open the pane menu from"); return
        }
        tab.press(forDuration: 1.0)
        tapMenuItem(app, ["Maximise"], "maximise")
        let restore = byLabel(app, "Restore all windows")
        let maximised = restore.waitForExistence(timeout: 15)
        if !maximised { attachTree(app, "maximise-no-restore-control") }
        XCTAssertTrue(maximised, "maximising did not show the 'Restore all windows' rail control")
        XCTAssertTrue(waitUntil(timeout: 15) { visiblePaneIds(app).count == 1 },
                      "exactly one pane must be visible while maximised, got \(visiblePaneIds(app))")
        shot(app, "maximised")

        // Restore: both panes back, and the text still appears once per pane.
        if maximised { restore.tap() }
        XCTAssertTrue(waitUntil(timeout: 15) { visiblePaneIds(app).count == 2 },
                      "restoring did not bring both panes back, got \(visiblePaneIds(app))")
        assertTextOncePerPane(app, panes: 2, "after restore")

        // Minimise one window: its pane leaves the screen, the other stays.
        guard let tab2 = windowTabs(app).last else {
            attachTree(app, "minimise-no-tab"); XCTFail("no window tab for the minimise step"); return
        }
        tab2.press(forDuration: 1.0)
        tapMenuItem(app, ["Minimise"], "minimise")
        XCTAssertTrue(waitUntil(timeout: 15) { visiblePaneIds(app).count == 1 },
                      "minimising one of two windows must leave one visible pane, got \(visiblePaneIds(app))")
        shot(app, "minimised")

        // Bring it back through its rail tab (a minimised window's tab restores it).
        if let minimisedTab = windowTabs(app).last {
            minimisedTab.tap()
            if !waitUntil(timeout: 15, { visiblePaneIds(app).count == 2 }) { attachTree(app, "minimise-restore-failed") }
            XCTAssertEqual(visiblePaneIds(app).count, 2, "tapping the minimised window's tab did not restore its pane")
        }
    }

    /// Establishes the landscape fixture for #3981 and records the rail in both states. The WebView frames do not
    /// expose the page's CSS bottom offset, and the transparent rail has no accessible full-width frame.
    func testIPadLandscapeRailWithMinimisedWindow() throws {
        guard isPad else { throw XCTSkip("iPad landscape rail fixture") }
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }
        device.orientation = .portrait
        let app = try launchReading()
        maximizePadWindow(app)
        // Rotate the running app, not SpringBoard before launch: iPadOS can restore a narrow saved window
        // on launch, and SpringBoard's frame is still portrait while the app uses landscape coordinates.
        device.orientation = .landscapeLeft
        addTeardownBlock { [self] in
            device.orientation = .portrait
            maximizePadWindow(XCUIApplication())
        }
        guard waitUntil(timeout: 15, { app.windows.firstMatch.frame.width > app.windows.firstMatch.frame.height }) else {
            attachTree(app, "rail-window-not-landscape")
            shot(app, "rail-window-not-landscape")
            XCTFail("iPad window did not become landscape: \(app.windows.firstMatch.frame)"); return
        }
        addWindow(app, from: 1)
        addWindow(app, from: 2)
        addWindow(app, from: 3)
        guard let tab = windowTabs(app).last else {
            attachTree(app, "rail-no-fourth-tab"); XCTFail("fourth window tab missing"); return
        }
        tab.press(forDuration: 1)
        tapMenuItem(app, ["Minimise"], "rail minimise fourth window")
        guard waitUntil(timeout: 15, { self.visiblePaneIds(app).count == 3 && self.windowTabs(app).count == 4 }) else {
            attachTree(app, "rail-three-visible-setup"); XCTFail("expected three visible panes and four window tabs"); return
        }
        let ids = visiblePaneIds(app)
        let panes = ids.map { app.webViews.matching(identifier: $0).firstMatch }
        func assertPaneText(_ step: String) {
            let rendered = waitUntil(timeout: 30) {
                panes.allSatisfy {
                    $0.staticTexts.matching(NSPredicate(format: "label == 'Nicodemus'")).count == self.nicodemusPerPane
                }
            }
            if !rendered { attachTree(app, "rail-\(step)-text-missing") }
            XCTAssertTrue(rendered, "\(step): every visible pane must render KJV John 3 exactly once")
        }
        let frames = panes.map(\.frame).sorted { $0.minX < $1.minX }
        for frame in frames {
            XCTAssertGreaterThan(frame.width, 0)
            XCTAssertGreaterThan(frame.height, 0)
            XCTAssertEqual(frame.minY, frames[0].minY, accuracy: 2, "panes must be side by side")
            XCTAssertEqual(frame.maxY, frames[0].maxY, accuracy: 2, "panes must share a bottom edge")
        }
        for (left, right) in zip(frames, frames.dropFirst()) {
            XCTAssertLessThanOrEqual(left.maxX, right.minX + 2, "pane frames must not overlap")
        }
        let toggle = byLabel(app, "Expand/collapse")
        guard toggle.waitForExistence(timeout: 10), toggle.isHittable else {
            attachTree(app, "rail-no-collapse"); XCTFail("rail collapse control missing"); return
        }
        assertPaneText("expanded")
        _ = waitUntil(timeout: 2) { false } // let the rail animation settle for the screenshot
        let expandedShot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        expandedShot.name = "rail-three-panes-expanded"
        expandedShot.lifetime = .keepAlways
        add(expandedShot)
        toggle.tap()
        guard waitUntil(timeout: 15, { self.windowTabs(app).isEmpty }) else {
            attachTree(app, "rail-not-collapsed"); XCTFail("rail tabs did not collapse"); return
        }
        XCTAssertEqual(Set(visiblePaneIds(app)), Set(ids), "collapse must not hide or replace a pane")
        assertPaneText("collapsed")
        _ = waitUntil(timeout: 2) { false } // capture after the exit animation
        let collapsedShot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        collapsedShot.name = "rail-three-panes-collapsed"
        collapsedShot.lifetime = .keepAlways
        add(collapsedShot)
        XCTAssertTrue(toggle.isHittable, "collapsed rail must retain its expand control")
        toggle.tap()
        XCTAssertTrue(waitUntil(timeout: 15) { self.windowTabs(app).count == 4 }, "rail tabs did not reappear")
        XCTAssertEqual(Set(visiblePaneIds(app)), Set(ids), "re-expansion must keep all three panes")
        assertPaneText("re-expanded")
    }

    /// iPad only: rotate with a quick sheet open and back. The sheet must reflow (stay inside the window, keep its
    /// close control reachable) and must not stay stuck at a half-height or stale size: after rotating back to portrait
    /// its frame and the close button's frame equal those from before the rotation (same content, same orientation).
    /// The reading host and panes must survive, and the sheet must still close.
    func testIPadRotationWithSheetOpenReflows() throws {
        guard isPad else { throw XCTSkip("iPad rotation test (sheets are full-width on iPhone)") }
        continueAfterFailure = true
        let app = try launchReading()
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }
        device.orientation = .portrait
        XCTAssertTrue(waitUntil(timeout: 10) { app.windows.firstMatch.frame.height > app.windows.firstMatch.frame.width },
                      "could not start in portrait")
        addWindow(app, from: 1)
        let originalPanes = Set(paneIds(app))
        XCTAssertEqual(originalPanes.count, 2)

        func checkPanes(_ step: String) {
            assertTextOncePerPane(app, panes: 2, step)
            XCTAssertEqual(Set(paneIds(app)), originalPanes, "\(step): pane identities changed")
            XCTAssertTrue(waitUntil(timeout: 15) { Set(visiblePaneIds(app)) == originalPanes },
                          "\(step): both panes must be visible")
            let window = app.windows.firstMatch.frame.insetBy(dx: -1, dy: -1)
            let panes = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
                .allElementsBoundByIndex
            for pane in panes where originalPanes.contains(pane.identifier) {
                XCTAssertGreaterThan(pane.frame.width, 0, "\(step): empty pane \(pane.identifier)")
                XCTAssertGreaterThan(pane.frame.height, 0, "\(step): empty pane \(pane.identifier)")
                XCTAssertTrue(window.contains(pane.frame), "\(step): pane \(pane.identifier) \(pane.frame) outside \(window)")
            }
        }
        checkPanes("portrait before rotation")

        // Open the key chooser, so reopening in landscape uses the same content.
        if let title = toolbarTitle(app) { title.tap() }
        guard quickSheet(app).waitForExistence(timeout: 15) else {
            attachTree(app, "rotation-no-sheet"); XCTFail("no quick sheet could be opened for the rotation test"); return
        }
        let close = byLabel(app, "Close")
        XCTAssertTrue(close.waitForExistence(timeout: 10), "sheet has no Close button")
        let portraitSheet = quickSheet(app).frame
        let portraitClose = close.frame
        shot(app, "rotation-portrait-before")

        // Landscape.
        device.orientation = .landscapeLeft
        XCTAssertTrue(waitUntil(timeout: 15) { app.windows.firstMatch.frame.width > app.windows.firstMatch.frame.height },
                      "window did not become landscape")
        usleep(1_500_000)   // let the sheet re-measure
        let win = app.windows.firstMatch.frame
        let landscapeSheet = quickSheet(app).frame
        shot(app, "rotation-landscape")
        XCTAssertTrue(quickSheet(app).exists, "the sheet vanished on rotation (it must reflow, not close)")
        XCTAssertTrue(win.insetBy(dx: -1, dy: -1).contains(landscapeSheet),
                      "sheet \(landscapeSheet) is not inside the landscape window \(win)")
        XCTAssertGreaterThan(landscapeSheet.height, 100, "sheet collapsed in landscape: \(landscapeSheet)")
        XCTAssertTrue(close.exists && close.isHittable, "Close not reachable in landscape")
        XCTAssertTrue(win.insetBy(dx: -1, dy: -1).contains(close.frame), "Close \(close.frame) outside window \(win)")
        XCTAssertEqual(app.descendants(matching: .any).matching(identifier: "ab-quick-sheet").count, 1,
                       "landscape must have exactly one quick sheet host")
        guard closeQuickSheet(app, "landscape rotation") else { return }
        checkPanes("landscape after rotation")
        guard let landscapeTitle = toolbarTitle(app) else {
            attachTree(app, "rotation-landscape-no-title")
            XCTFail("no title to reopen the key chooser in landscape")
            return
        }
        landscapeTitle.tap()
        guard quickSheetShown(app, timeout: 15) else {
            attachTree(app, "rotation-landscape-no-sheet")
            XCTFail("could not reopen the key chooser in landscape")
            return
        }

        // Back to portrait: not stuck at the landscape (or a half) height.
        device.orientation = .portrait
        XCTAssertTrue(waitUntil(timeout: 15) { app.windows.firstMatch.frame.height > app.windows.firstMatch.frame.width },
                      "window did not return to portrait")
        usleep(1_500_000)
        let backSheet = quickSheet(app).frame
        let backClose = close.frame
        shot(app, "rotation-portrait-after")
        XCTAssertEqual(backSheet.height, portraitSheet.height, accuracy: 4,
                       "sheet height after rotating back (\(backSheet)) differs from before (\(portraitSheet)): stuck sheet size")
        XCTAssertEqual(backSheet.width, portraitSheet.width, accuracy: 4, "sheet width after rotating back differs")
        XCTAssertEqual(backClose.minY, portraitClose.minY, accuracy: 4, "Close moved: sheet did not return to its place")
        XCTAssertTrue(app.windows.firstMatch.frame.insetBy(dx: -1, dy: -1).contains(backSheet), "sheet outside window in portrait")

        XCTAssertEqual(app.descendants(matching: .any).matching(identifier: "ab-quick-sheet").count, 1,
                       "portrait must have exactly one quick sheet host")
        if closeQuickSheet(app, "rotation") {
            XCTAssertTrue(element(app, "reading-host").exists, "reading host missing after rotation")
            checkPanes("portrait after rotation")
        }
    }

    // MARK: Task 10: Dynamic Type

    /// AX5 (`AccessibilityXXXL`): every control must stay reachable; fixed-height bars may cap their scale.
    func testReadingChromeAtAX5() throws {
        try checkReadingChrome(category: "UICTContentSizeCategoryAccessibilityXXXL", name: "AX5")
    }

    /// A control that exists, is hittable (not clipped away or covered) and lies inside the window. Failures are recorded
    /// (`continueAfterFailure` is on) so one bad control does not hide the others; returns whether the control is fine.
    @discardableResult
    private func expectReachable(_ app: XCUIApplication, _ control: XCUIElement, _ what: String, _ level: String) -> Bool {
        guard control.waitForExistence(timeout: 10) else {
            attachTree(app, "\(level)-\(what)-missing")
            XCTFail("\(level): \(what) does not exist")
            return false
        }
        let window = app.windows.firstMatch.frame.insetBy(dx: -1, dy: -1)
        var ok = true
        if !control.isHittable { XCTFail("\(level): \(what) is not hittable (clipped or covered), frame \(control.frame)"); ok = false }
        if !window.contains(control.frame) { XCTFail("\(level): \(what) frame \(control.frame) is not inside the window \(window)"); ok = false }
        if !ok { attachTree(app, "\(level)-\(what)-unreachable") }
        return ok
    }

    /// One bounded drawer drag over about a third of the screen height, left of the DEBUG overlay: `down` reveals
    /// content above (towards the top of the list), otherwise content below.
    private func drawerDrag(_ app: XCUIApplication, down: Bool) {
        let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.40))
        let low = app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.73))
        (down ? high : low).press(forDuration: 0.1, thenDragTo: down ? low : high)
        usleep(500_000)
    }

    private func checkReadingChrome(category: String, name level: String) throws {
        continueAfterFailure = true
        let sizeArguments = ["-UIPreferredContentSizeCategoryName", category]
        var app = try launchReading(extraArguments: sizeArguments)
        shot(app, "\(level)-reading")

        // Shared Ax5ReachabilityTest pins toolbar layout/non-overlap. Keep the UIKit trait ->
        // accessibility/hit-testing boundary in the real host (including native window insets).
        let title = toolbarTitle(app)
        let menu = app.buttons["Menu"], more = byLabel(app, "More options")
        if let title = title {
            expectReachable(app, title, "toolbar title", level)
        } else {
            attachTree(app, "\(level)-no-toolbar-title")
            XCTFail("\(level): no toolbar title found (a static text starting with 'John' in the top strip)")
        }
        expectReachable(app, menu, "Menu button", level)
        expectReachable(app, more, "More options button", level)

        // Drawer: the home button opens it; History, and the Task 4-6 rows (Study Pads, Backup & Restore, Device
        // synchronization), are reachable by label, scrolling the drawer if needed.
        app = try relaunchReading(app, extraArguments: sizeArguments)
        if expectReachable(app, app.buttons["Menu"], "Menu button (drawer opener)", level) {
            app.buttons["Menu"].tap()
            for row in ["History", "Study Pads", "Backup & Restore", "Device synchronization"] {
                // The drawer is a scrollable list: rows below the fold are in the tree without a label until they
                // scroll into view, so scroll (up to 8 swipes) until the row exists by label AND is hittable.
                // Rewind to the top first (rows above an earlier hit are unreachable by scrolling down only), then scroll
                // down in small steps (about a third of the drawer) so no AX5 row is skipped.
                let element = byLabel(app, row)
                let first = byLabel(app, "Choose Document") // first row of the drawer (ReadingDrawerMenu)
                var rewinds = 0
                while !(first.exists && first.isHittable) && rewinds < 10 { drawerDrag(app, down: true); rewinds += 1 }
                var swipes = 0
                while !(element.exists && element.isHittable) && swipes < 12 { drawerDrag(app, down: false); swipes += 1 }
                if !element.exists {
                    attachTree(app, "\(level)-drawer-no-\(row)")
                    XCTFail("\(level): drawer row '\(row)' does not exist after scrolling the drawer")
                    continue
                }
                expectReachable(app, element, "drawer row '\(row)'", level)
            }
            shot(app, "\(level)-drawer")
        }

        // Pane menu: long-press a window tab (needs two windows for Maximise to be offered).
        app = try relaunchReading(app, extraArguments: sizeArguments)
        addWindow(app, from: 1)
        if let tab = windowTabs(app).first {
            expectReachable(app, tab, "window tab", level)
            tab.press(forDuration: 1.0)
            let maximise = app.buttons.matching(NSPredicate(format: "label == 'Maximise' OR label == 'Maximise …'")).firstMatch
            expectReachable(app, maximise, "pane menu row 'Maximise'", level)
            shot(app, "\(level)-pane-menu")
        } else {
            attachTree(app, "\(level)-no-window-tab")
            XCTFail("\(level): no window tab to open the pane menu from")
        }

        // One quick sheet (the key chooser, opened by the title): its surface and Close button are reachable.
        app = try relaunchReading(app, extraArguments: sizeArguments)
        if let sheetTitle = toolbarTitle(app) {
            sheetTitle.tap()
            useSheetForBookChooser(app)
            if quickSheetShown(app, timeout: 15) {
                expectReachable(app, quickSheet(app), "quick sheet", level)
                expectReachable(app, app.buttons["Close"], "quick sheet Close button", level)
                shot(app, "\(level)-quick-sheet")
                closeQuickSheet(app, "\(level) key chooser")
            } else {
                attachTree(app, "\(level)-sheet-not-open")
                XCTFail("\(level): tapping the title did not open the key chooser quick sheet")
            }
        } else {
            XCTFail("\(level): no toolbar title to open a quick sheet from")
        }

        // Overflow rows added in Tasks 4-6 are recorded, not asserted: they are conditional on the host (AI Actions,
        // Label settings), so absence is information for the controller, not a failure.
        app = try relaunchReading(app, extraArguments: sizeArguments)
        let overflow = byLabel(app, "More options")
        if overflow.waitForExistence(timeout: 10) {
            overflow.tap()
            _ = app.buttons["Night mode"].waitForExistence(timeout: 10)
            let present = ["AI Actions", "Label settings", "Export"].map { label -> String in
                let found = app.descendants(matching: .any)
                    .matching(NSPredicate(format: "label BEGINSWITH %@", label)).firstMatch.exists
                return "\(label)=\(found ? "present" : "absent")"
            }
            let a = XCTAttachment(string: present.joined(separator: " ")); a.name = "\(level)-overflow-rows"; a.lifetime = .keepAlways
            add(a)
            shot(app, "\(level)-overflow")
        }
    }

    // MARK: Task 11: reading completeness (R3)

    /// First element of any type whose label starts with `prefix` (labels that carry a trailing ellipsis or a count).
    private func labelStarting(_ app: XCUIApplication, _ prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    /// The first pane's web view (`bible-webview-<windowId>`).
    private func firstPane(_ app: XCUIApplication) -> XCUIElement {
        app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'")).firstMatch
    }

    /// A point at the right edge of the pane, clear of the verse text (no word selection, no link).
    private func paneMargin(_ app: XCUIApplication) -> XCUICoordinate {
        firstPane(app).coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5))
    }

    /// True while the toolbar (its home button and the overflow button) is on screen. Compose drops the toolbar from the
    /// tree in full screen (`ReadingViewScreen`: `if (!fullScreen)`), it is not merely hidden.
    private func toolbarShown(_ app: XCUIApplication) -> Bool {
        app.buttons["Menu"].exists && byLabel(app, "More options").exists
    }

    /// Opens the drawer with the home ("Menu") button and taps the row labelled `label`, scrolling the drawer when the
    /// row is below the fold. Returns false (tree attached, failure recorded) when the row cannot be reached.
    @discardableResult
    private func openDrawerRow(_ app: XCUIApplication, _ label: String) -> Bool {
        let menu = app.buttons["Menu"]
        guard menu.waitForExistence(timeout: 15) else {
            attachTree(app, "drawer-\(label)-no-menu"); XCTFail("home (Menu) button not found"); return false
        }
        menu.tap()
        let row = byLabel(app, label)
        // Rows below the fold are in the tree without a label until they scroll into view (Mac tree: the Information
        // entries and "Application preferences" were unlabeled on the unscrolled drawer), so scroll before giving up.
        var found = row.waitForExistence(timeout: 10)
        var searchSwipes = 0
        while !found && searchSwipes < 6 { app.swipeUp(); searchSwipes += 1; usleep(1_200_000); found = row.exists }
        guard found else {
            attachTree(app, "drawer-no-\(label)"); XCTFail("the drawer shows no '\(label)' row"); return false
        }
        // The drawer is still opening right after the tap on Menu; give the row time to become hittable before
        // scrolling (a swipe that was not needed leaves the list moving, and a tap on a moving list only stops it).
        _ = waitUntil(timeout: 4) { row.isHittable }
        var swipes = 0
        while !row.isHittable && swipes < 8 { app.swipeUp(); swipes += 1; usleep(1_200_000) }
        guard row.isHittable else {
            attachTree(app, "drawer-\(label)-not-hittable"); XCTFail("drawer row '\(label)' is not reachable"); return false
        }
        // Tap only when the row has stopped moving: the same frame on two reads in a row.
        var last = CGRect.null
        _ = waitUntil(timeout: 5) { let f = row.frame; defer { last = f }; return f == last }
        row.tap()
        return true
    }

    /// Replaces the text of the single-line field of the dialog on screen (a Compose `OutlinedTextField`, exported as a
    /// text view) with `text`: tap at the right end of the field (caret after the text), wait for keyboard focus (typing
    /// right after a focus switch drops the first key), delete what is there, type, read the field back.
    private func replaceDialogText(_ app: XCUIApplication, with text: String, _ step: String) -> Bool {
        let field = app.textViews.firstMatch
        guard field.waitForExistence(timeout: 10) else {
            attachTree(app, "\(step)-no-field"); XCTFail("\(step): the dialog has no text field"); return false
        }
        let original = field.value as? String ?? ""
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
        guard waitUntil(timeout: 5, { field.debugDescription.contains("Keyboard Focused") }) else {
            attachTree(app, "\(step)-no-focus"); XCTFail("\(step): the dialog field did not get keyboard focus"); return false
        }
        // Deleting in one burst dropped keys on the Mac run ('Workspace 2' left 'Wo'): delete in chunks until empty.
        var clears = 0
        while !((field.value as? String) ?? "").isEmpty && clears < 8 {
            let current = (field.value as? String) ?? ""
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: min(current.count, 4)))
            clears += 1
        }
        _ = original
        field.typeText(text)
        let typed = waitUntil(timeout: 5) { (field.value as? String) == text }
        if !typed { attachTree(app, "\(step)-readback") }
        XCTAssertTrue(typed, "\(step): the field reads '\(field.value as? String ?? "nil")', expected '\(text)'")
        return typed
    }

    /// The single-line dialog's confirm button ("OK", `okay`).
    private func confirmDialog(_ app: XCUIApplication, _ step: String) -> Bool {
        let ok = app.buttons.matching(NSPredicate(format: "label == 'OK'")).firstMatch
        guard ok.waitForExistence(timeout: 10) else {
            attachTree(app, "\(step)-no-ok"); XCTFail("\(step): no OK button"); return false
        }
        ok.tap()
        return true
    }

    /// The chapter number heading the web view renders ("— 3 —", with em dashes) is on screen. Read from the web view so it
    /// works while the toolbar is replaced (search mode) or covered.
    private func chapterMarkerShown(_ app: XCUIApplication, _ chapter: Int) -> Bool {
        app.webViews.staticTexts.matching(NSPredicate(format: "label == %@", "\u{2014} \(chapter) \u{2014}")).firstMatch.exists
    }

    /// 'Nicodemus' labels whose frame is on screen. The web view keeps the neighbouring chapters it has loaded in the
    /// accessibility tree (the iPad trees hold John 2, 3 and 4 with the off-screen words at negative y), so after a move to
    /// John 4 the John 3 words are still in the tree but not on screen.
    private func nicodemusOnScreen(_ app: XCUIApplication) -> Int {
        let screen = app.windows.firstMatch.frame
        return app.webViews.staticTexts.matching(NSPredicate(format: "label == 'Nicodemus'")).allElementsBoundByIndex
            .filter { $0.frame.height > 0 && $0.frame.intersects(screen) && $0.frame.minY >= screen.minY }.count
    }

    // MARK: Task 11: full screen

    func testFullScreenExitButtonAndHint() throws {
        let app = try launchReading()
        byLabel(app, "More options").tap()
        let fullscreen = app.buttons.matching(NSPredicate(format: "label == 'Fullscreen'")).firstMatch
        XCTAssertTrue(fullscreen.waitForExistence(timeout: 10))
        fullscreen.tap()
        let exit = byLabel(app, "Exit fullscreen")
        XCTAssertTrue(exit.waitForExistence(timeout: 10), "the exit button must be visible")
        let hint = byLabel(app, "Double-tap or tap the button to exit full screen.")
        XCTAssertTrue(hint.waitForExistence(timeout: 2), "the hint must be visible")
        shot(app, "fullscreen-exit-hint")
        if !isPad { XCTAssertGreaterThanOrEqual(exit.frame.minY, 40, "the exit button must clear the notch") }
        exit.tap()
        XCTAssertTrue(waitUntil(timeout: 15) { toolbarShown(app) }, "the exit button must restore the toolbar")
        XCTAssertFalse(exit.exists)
    }

    /// Overflow "Fullscreen" (`toggle_fullscreen`) removes the toolbar; scrolling shows the Bible reference overlay with
    /// Android's real short-name form `KJV:Joh 3:16` (`bibleOverlayText`: "<abbreviation>:<title>" with short book names;
    /// ruling R5). A double tap on the pane leaves full screen (the chrome returns, the overlay goes), a second one
    /// enters it again by double tap (the locked path) and a third leaves.
    func testOverflowFullScreenHidesChromeAndShowsOverlay() throws {
        let app = try launchReading()
        XCTAssertTrue(toolbarShown(app), "the toolbar must be shown before full screen")
        let more = byLabel(app, "More options")
        XCTAssertTrue(more.waitForExistence(timeout: 15), "no 'More options' button")
        more.tap()
        let fullscreen = app.buttons.matching(NSPredicate(format: "label == 'Fullscreen'")).firstMatch
        guard fullscreen.waitForExistence(timeout: 10) else {
            attachTree(app, "fullscreen-no-row"); XCTFail("the overflow menu has no 'Fullscreen' row"); return
        }
        fullscreen.tap()

        let chromeGone = waitUntil(timeout: 15) { !app.buttons["Menu"].exists && !byLabel(app, "More options").exists }
        if !chromeGone { attachTree(app, "fullscreen-chrome-still-shown") }
        XCTAssertTrue(chromeGone, "the toolbar is still shown in full screen")

        // Since #2848 (1bb9e2fbfe) only SCROLLING reveals the overlay (taps keep the separate window-button timer), and it
        // hides 2 s after the last scroll (`ReadingChromeHideDelayMillis`). So: a short drag on the pane, then a tight poll of
        // snapshots with 0.1 s sleeps for at most 1.8 s; a miss drags again, three tries in all.
        // The overlay shows the CURRENT verse (it follows the scroll position, as on Android), so any verse of John 3.
        let overlay = labelStarting(app, "KJV:Joh 3:")
        // Capture existence and text in ONE immutable snapshot. `exists`, screenshot, then `label` races the
        // two-second hide timer: XCTest re-resolves the label query after the overlay has disappeared.
        func referenceLabel(in node: XCUIElementSnapshot) -> String? {
            if node.label.hasPrefix("KJV:Joh 3:") { return node.label }
            for child in node.children {
                if let label = referenceLabel(in: child) { return label }
            }
            return nil
        }
        var overlayLabel: String?
        for attempt in 0..<3 where overlayLabel == nil {
            let from = firstPane(app).coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: attempt % 2 == 0 ? 0.6 : 0.45))
            let to = firstPane(app).coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: attempt % 2 == 0 ? 0.45 : 0.6))
            from.press(forDuration: 0.05, thenDragTo: to)
            let deadline = Date().addingTimeInterval(1.8)
            while Date() < deadline {
                if let snapshot = try? app.snapshot(), let label = referenceLabel(in: snapshot) {
                    overlayLabel = label
                    break
                }
                usleep(100_000)
            }
        }
        shot(app, "fullscreen-overlay")
        guard let overlayLabel else {
            attachTree(app, "fullscreen-no-overlay")
            XCTFail("the Bible reference overlay 'KJV:Joh 3:<verse>' is not shown right after a scroll in full screen")
            return
        }
        XCTAssertNotNil(overlayLabel.range(of: "^KJV:Joh 3:[0-9]+$", options: .regularExpression),
                        "the overlay text '\(overlayLabel)' is not of the form 'KJV:Joh 3:<verse>'")

        // iOS replaces the pane buttons with a persistent fullscreen exit control. Its top edge must
        // remain below the iPhone status bar / Dynamic Island; iPad gets a nonnegative sanity check.
        paneMargin(app).tap()
        let exitButton = byLabel(app, "Exit fullscreen")
        if exitButton.waitForExistence(timeout: 3) {
            let minY = exitButton.frame.minY
            shot(app, "fullscreen-safe-area")
            if isPad {
                XCTAssertGreaterThanOrEqual(minY, 0, "the fullscreen exit button is above the screen: \(exitButton.frame)")
            } else {
                XCTAssertGreaterThanOrEqual(minY, 40, "the fullscreen exit button (frame \(exitButton.frame)) is inside the top safe area")
                // The web view's own frame starts at 0 by design; the content offset below the safe area is applied inside the
                // page and is covered by `ReadingSessionSupportTest.topOffsetIsTheSafeAreaOnlyWhenReported`.
            }
        } else {
            attachTree(app, "fullscreen-safe-area-no-exit-button"); shot(app, "fullscreen-safe-area")
            XCTFail("no 'Exit fullscreen' button to check the safe area with")
        }
        XCTAssertFalse(toolbarShown(app), "a single tap left full screen")

        // Double tap leaves full screen.
        paneMargin(app).doubleTap()
        let back = waitUntil(timeout: 15) { toolbarShown(app) }
        if !back { attachTree(app, "fullscreen-double-tap-no-exit") }
        XCTAssertTrue(back, "a double tap did not bring the toolbar back")
        XCTAssertTrue(waitUntil(timeout: 10) { !overlay.exists }, "the overlay stays after leaving full screen")

        // Double tap enters (double_tap_to_fullscreen defaults on), the next one leaves again.
        paneMargin(app).doubleTap()
        let entered = waitUntil(timeout: 15) { !app.buttons["Menu"].exists && !byLabel(app, "More options").exists }
        if !entered { attachTree(app, "fullscreen-double-tap-no-enter") }
        XCTAssertTrue(entered, "a double tap did not enter full screen")
        paneMargin(app).doubleTap()
        XCTAssertTrue(waitUntil(timeout: 15) { toolbarShown(app) }, "the second double tap did not leave full screen")
    }

    /// Pixel-only pane witness. OCR cannot see cached/offscreen AX paragraphs.
    private func paintedLines(_ pane: XCUIElement) throws -> [(text: String, top: CGFloat)] {
        guard let image = pane.screenshot().image.cgImage else { throw NSError(domain: "3959PaneOCR", code: 1) }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.recognitionLanguages = ["en-US"]
        request.usesLanguageCorrection = false
        try VNImageRequestHandler(cgImage: image).perform([request])
        return (request.results ?? []).compactMap { observation in
            guard let text = observation.topCandidates(1).first?.string else { return nil }
            return (text, 1 - observation.boundingBox.maxY)
        }.sorted { $0.top < $1.top }
    }

    private func john44Top(_ lines: [(text: String, top: CGFloat)]) -> CGFloat? {
        for index in lines.indices {
            let next = index + 1 < lines.count ? lines[index + 1].text : ""
            if (lines[index].text + " " + next).localizedCaseInsensitiveContains("must needs go through Samaria") {
                return lines[index].top
            }
        }
        return nil
    }

    func testIPadIndependentPanePaintSurvivesCleanRelaunch() throws {
        guard isPad else { throw XCTSkip("iPad independent pane persistence") }
        var app = try launchReading()
        defer { app.terminate() }
        addWindow(app, from: 1)
        guard let tab = windowTabs(app).last else { XCTFail("second window tab missing"); return }
        tab.press(forDuration: 1)
        tapMenuItem(app, ["Synchronise"], "second-pane-sync-menu")
        tapMenuItem(app, ["Disable synchronize"], "second-pane-disable-sync")
        let ids = paneIds(app)
        XCTAssertEqual(ids.count, 2)
        let panes = ids.map { app.webViews.matching(identifier: $0).firstMatch }
        guard panes.count == 2 else { return }
        // A text tap opens the bookmark popup, which paints over the independent OCR witness.
        panes[1].swipeLeft()
        usleep(2_000_000)
        let before = try panes.map { try paintedLines($0) }
        let transcript = before.enumerated().map { "pane \($0.offset): \($0.element)" }.joined(separator: "\n")
        let evidence = XCTAttachment(string: transcript); evidence.name = "independent-pane-before"; evidence.lifetime = .keepAlways; add(evidence)
        let firstJohn3 = before[0].first { $0.text.localizedCaseInsensitiveContains("loved the world") }
        let secondJohn4 = john44Top(before[1])
        XCTAssertNotNil(firstJohn3, "First viewport must visibly show John 3:16")
        XCTAssertNotNil(secondJohn4, "Second viewport must visibly show John 4:4 Samaria")
        guard let firstJohn3, let secondJohn4 else { shot(app, "independent-pane-setup-failed"); return }
        shot(app, "independent-pane-before")
        sendToBackground(app)
        app.terminate()
        // No reset, openDocument or openRef: only persisted state can select these two passages.
        app = launch(["-standardTestFixture"])
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 60))
        XCTAssertTrue(waitUntil(timeout: 30) { self.paneIds(app) == ids }, "Both persisted pane identities must return")
        let after = try ids.map { try paintedLines(app.webViews.matching(identifier: $0).firstMatch) }
        let firstAfter = after[0].first { $0.text.localizedCaseInsensitiveContains("loved the world") }
        let secondAfter = john44Top(after[1])
        XCTAssertNotNil(firstAfter, "First visible verse John 3:16 did not persist")
        XCTAssertNotNil(secondAfter, "Second visible verse John 4:4 did not persist")
        if let firstAfter { XCTAssertEqual(firstAfter.top, firstJohn3.top, accuracy: 0.04) }
        if let secondAfter { XCTAssertEqual(secondAfter, secondJohn4, accuracy: 0.04) }
        shot(app, "independent-pane-after")
        sendToBackground(app)
    }

    // MARK: Task 11: swipe

    /// A swipe from right to left reads on: in chapter mode (`bible_view_swipe_mode`, default CHAPTER) John 3
    /// becomes John 4 (no 'Nicodemus' in it any more), a swipe back returns to John 3.
    func testSwipeLeftOpensNextChapter() throws {
        // No launch argument for `bible_view_swipe_mode`: the setting is read from the DB-backed app settings, which a launch
        // argument does not reach. The test relies on the default, which `IosReadingGestures.onSwipe` resolves to CHAPTER
        // when nothing is stored (`-resetDatabases` starts without stored settings).
        let app = try launchReading()
        XCTAssertTrue(waitUntil(timeout: 20) { nicodemusInWebViews(app) == nicodemusPerPane }, "John 3 must be shown before the swipe")
        let pane = firstPane(app)
        XCTAssertTrue(pane.waitForExistence(timeout: 15), "no pane")
        pane.swipeLeft()
        let title = { self.toolbarTitle(app)?.label ?? "" }
        let next = waitUntil(timeout: 30) { title().hasPrefix("John 4") && chapterMarkerShown(app, 4) && nicodemusOnScreen(app) == 0 }
        if !next { attachTree(app, "swipe-left-not-john-4") }
        shot(app, "swipe-left")
        XCTAssertTrue(next, "after a left swipe the title is '\(title())' and 'Nicodemus' is on screen \(nicodemusOnScreen(app)) times; expected John 4 without Nicodemus on screen")

        pane.swipeRight()
        let backAgain = waitUntil(timeout: 30) { title().hasPrefix("John 3") && nicodemusInWebViews(app) == nicodemusPerPane }
        if !backAgain { attachTree(app, "swipe-right-not-john-3") }
        XCTAssertTrue(backAgain, "after a right swipe the title is '\(title())'; expected John 3 again")
    }

    // MARK: #4074: leading-edge swipe over the text

    /// #4074 on iOS: a drag that starts in the leading 20 pt edge strip OVER THE BIBLE TEXT (the WKWebView interop view,
    /// not the toolbar) opens the main menu drawer, at several speeds, without turning the chapter. The same launch then
    /// proves the web view still owns its gestures outside the strip: a horizontal swipe mid-text changes the chapter, a
    /// vertical swipe scrolls, and a long-press on a word shows the selection menu.
    func testLeftEdgeSwipeOverTextOpensDrawer() throws {
        XCUIDevice.shared.orientation = .portrait
        let app = try launchReading()
        XCTAssertTrue(waitUntil(timeout: 20) { nicodemusInWebViews(app) == nicodemusPerPane }, "John 3 must be shown first")
        let window = app.windows.firstMatch.frame
        let menuRow = byLabel(app, "Choose Document") // first row of the drawer (ReadingDrawerMenu)
        let title = { self.toolbarTitle(app)?.label ?? "" }
        let origin = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
        // (name, start x in pt, start y as a fraction of the window, press time, velocity in pt/s)
        let swipes: [(String, CGFloat, CGFloat, TimeInterval, XCUIGestureVelocity)] = [
            ("slow", 4, 0.5, 0.05, XCUIGestureVelocity(250)),
            ("default", 2, 0.6, 0.05, .default),
            ("fast", 8, 0.45, 0.01, .fast),
            ("held", 4, 0.55, 0.4, .default),
        ]
        for (name, x, y, press, velocity) in swipes {
            let start = origin.withOffset(CGVector(dx: x, dy: window.height * y))
            let end = origin.withOffset(CGVector(dx: window.width * 0.75, dy: window.height * y))
            start.press(forDuration: press, thenDragTo: end, withVelocity: velocity, thenHoldForDuration: 0)
            let opened = waitUntil(timeout: 5) { menuRow.exists && menuRow.isHittable }
            shot(app, "edge-swipe-\(name)")
            if !opened { attachTree(app, "edge-swipe-\(name)-closed") }
            XCTAssertTrue(opened, "edge swipe '\(name)' over the text did not open the drawer (title '\(title())')")
            XCTAssertTrue(title().hasPrefix("John 3"), "edge swipe '\(name)' turned the chapter: title '\(title())'")
            // Close it with a tap on the scrim right of the sheet.
            origin.withOffset(CGVector(dx: window.width * 0.95, dy: window.height * 0.5)).tap()
            XCTAssertTrue(waitUntil(timeout: 5) { !(menuRow.exists && menuRow.isHittable) }, "drawer did not close after '\(name)'")
        }

        // Outside the strip the web view keeps its horizontal swipe: John 3 -> John 4.
        let pane = firstPane(app)
        pane.swipeLeft()
        let next = waitUntil(timeout: 30) { title().hasPrefix("John 4") && chapterMarkerShown(app, 4) }
        shot(app, "edge-swipe-mid-text-chapter")
        if !next { attachTree(app, "edge-swipe-mid-text-not-john-4") }
        XCTAssertTrue(next, "a swipe mid-text did not turn the chapter: title '\(title())'")
        XCTAssertFalse(menuRow.exists && menuRow.isHittable, "a swipe mid-text opened the drawer")

        // Vertical scrolling still moves the text.
        let before = title()
        pane.swipeUp(velocity: .fast)
        let scrolled = waitUntil(timeout: 10) { title() != before }
        shot(app, "edge-swipe-vertical-scroll")
        XCTAssertTrue(scrolled, "a vertical swipe did not scroll (title stayed '\(before)')")

        // Long-press selection still reaches the web view.
        XCTAssertTrue(longPressVisibleWord(app), "no word to long-press")
        let menu = editMenuItem(app, "Bookmark")
        shot(app, "edge-swipe-selection-menu")
        if menu == nil { attachTree(app, "edge-swipe-no-selection-menu") }
        XCTAssertNotNil(menu, "a long-press on a word showed no selection menu")
    }

    // MARK: Task 11: workspaces

    /// Stable A/B fixture for frame-by-frame workspace-switch measurements (#3955). The recording is taken outside
    /// XCTest with simctl, so polling the accessibility tree cannot hide a blank interval from the evidence.
    func testWorkspaceSwitchMeasurement() throws {
        var app = try launchReading()
        guard openWorkspaceSelector(app, "measurement-create") else { return }
        guard createWorkspace(app, named: "Switch measurement") else { return }
        sendToBackground(app)
        app.terminate()
        app = launch(["-standardTestFixture", "-openDocument", "KJV", "-openRef", "John.3.16"])
        XCTAssertTrue(john3Shown(app), "measurement workspace must show KJV John 3")
        guard let title = toolbarTitle(app) else {
            XCTFail("no toolbar title for workspace fling")
            return
        }
        let titleFrame = title.frame
        // The other default workspace may show Genesis rather than John. Keep the toolbar coordinates, not a
        // reference to the outgoing title element, and require real page text regardless of the selected chapter.
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let start = origin.withOffset(CGVector(dx: titleFrame.maxX - 2, dy: titleFrame.midY))
        let end = origin.withOffset(CGVector(dx: titleFrame.minX + 2, dy: titleFrame.midY))
        for index in 0..<6 {
            NSLog("WORKSPACE-SWITCH-MEASURE %d", index)
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: .fast, thenHoldForDuration: 0)
            _ = waitUntil(timeout: 4) { false }
            XCTAssertGreaterThan(app.webViews.staticTexts.count, 10, "switch \(index) must restore reading text")
        }
        shot(app, "workspace-switch-measured")
    }

    /// Overflow "Workspaces" -> "Manage workspaces…" opens the selector (title bar "New" action, per-row "Menu").
    private func openWorkspaceSelector(_ app: XCUIApplication, _ step: String) -> Bool {
        let more = byLabel(app, "More options")
        guard more.waitForExistence(timeout: 15) else {
            attachTree(app, "\(step)-no-overflow"); XCTFail("\(step): no 'More options' button"); return false
        }
        more.tap()
        let row = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label == 'Workspaces' OR label == 'Workspaces …'")).firstMatch
        guard row.waitForExistence(timeout: 10) else {
            attachTree(app, "\(step)-no-workspaces-row"); XCTFail("\(step): no 'Workspaces' overflow row"); return false
        }
        row.tap()
        let manage = labelStarting(app, "Manage workspaces")
        guard manage.waitForExistence(timeout: 15) else {
            attachTree(app, "\(step)-no-manage"); XCTFail("\(step): the workspaces sheet has no 'Manage workspaces' row"); return false
        }
        manage.tap()
        guard byLabel(app, "New").waitForExistence(timeout: 15) else {
            attachTree(app, "\(step)-selector-not-shown"); XCTFail("\(step): the workspace selector did not open (no 'New' action)"); return false
        }
        return true
    }

    /// Creates a workspace in the selector; the selector then leaves with the new workspace current
    /// (`WorkspaceSelectorController.createNew` ends in `selectWorkspace`, as Android's `goToWorkspace`).
    private func createWorkspace(_ app: XCUIApplication, named name: String) -> Bool {
        byLabel(app, "New").tap()
        guard app.staticTexts.matching(NSPredicate(format: "label == 'New workspace name'")).firstMatch
            .waitForExistence(timeout: 10) else {
            attachTree(app, "create-\(name)-no-dialog"); XCTFail("no 'New workspace name' dialog"); return false
        }
        guard replaceDialogText(app, with: name, "create \(name)"), confirmDialog(app, "create \(name)") else { return false }
        let left = element(app, "reading-host").waitForExistence(timeout: 30) && !byLabel(app, "New").exists
        if !left { attachTree(app, "create-\(name)-selector-stays") }
        XCTAssertTrue(left, "creating '\(name)' did not return to the reading view")
        return left
    }

    // MARK: Task 11: reading progress

    /// Drawer "Read/Memory Progress" opens the screen (Reading / Memorization tabs, the Old and New Testament book
    /// grids); the "Joh" cell opens John's chapter grid and chapter "4" returns to the reading view on John 4 (the chapter
    /// answer opens in the asking window). Labels: `reading_progress_title`, `memorize_tab_*`,
    /// `reading_progress_old_testament`, `reading_progress_new_testament`; the cell labels are the books' short names.
    func testReadingProgressFromDrawer() throws {
        let app = try launchReading()
        guard openDrawerRow(app, "Read/Memory Progress") else { return }
        for expected in ["Old Testament", "New Testament"] {
            let shown = app.staticTexts.matching(NSPredicate(format: "label == %@", expected)).firstMatch.waitForExistence(timeout: 20)
            if !shown { attachTree(app, "progress-no-\(expected)") }
            XCTAssertTrue(shown, "the progress screen shows no '\(expected)' heading")
        }
        XCTAssertTrue(labelStarting(app, "Memorization").exists, "no Memorization tab")
        shot(app, "reading-progress")

        // John's cell (NT grid): scroll it into view if needed.
        let john = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Joh'")).firstMatch
        var swipes = 0
        while !(john.exists && john.isHittable) && swipes < 6 { app.swipeUp(); swipes += 1 }
        guard john.exists && john.isHittable else {
            attachTree(app, "progress-no-john-cell"); XCTFail("no hittable 'Joh' book cell in the New Testament grid"); return
        }
        john.tap()

        // The chapter grid: the lowest cell labelled "4" (the grid sits above the calendar, whose day numbers come after).
        // The grid is below the fold; its cells are buttons (the "4" static texts above them are the read-count legend,
        // not hittable and not cells), labelled only once scrolled into view.
        let chapter4 = { () -> XCUIElement? in
            app.buttons.matching(NSPredicate(format: "label == '4'")).allElementsBoundByIndex
                .first { $0.frame.height > 0 && $0.isHittable }
        }
        var scrolls = 0
        while chapter4() == nil && scrolls < 6 { app.swipeUp(); scrolls += 1; usleep(1_200_000) }
        guard let cell = chapter4() else {
            attachTree(app, "progress-no-chapter-4"); XCTFail("John's chapter grid shows no hittable chapter '4'"); return
        }
        cell.tap()
        let reading = element(app, "reading-host").waitForExistence(timeout: 30)
        if !reading { attachTree(app, "progress-chapter-no-reading") }
        XCTAssertTrue(reading, "tapping chapter 4 did not return to the reading view")
        let onFour = waitUntil(timeout: 30) { chapterMarkerShown(app, 4) && nicodemusOnScreen(app) == 0 }
        if !onFour { attachTree(app, "progress-chapter-not-john-4") }
        XCTAssertTrue(onFour, "the reading view does not show the chapter marker of John 4")
    }

    // MARK: Task 11: in-place search

    /// A real Control+F event follows the iOS native chord route to the page's single shortcut dispatcher.
    func testControlFOpensInPlaceSearch() throws {
        let app = try launchReading()
        let field = element(app, "reading-search-field")
        guard !field.exists else {
            XCTFail("search must be closed before Ctrl+F")
            return
        }
        let pane = firstPane(app)
        guard pane.waitForExistence(timeout: 15) else {
            attachTree(app, "control-f-no-pane")
            XCTFail("no reading WebView to receive Ctrl+F")
            return
        }
        // The right margin is a production page-jump target, not a neutral focus target.
        pane.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        shot(app, "control-f-before-event")
        pane.typeKey("f", modifierFlags: .control)
        let opened = field.waitForExistence(timeout: 15)
        shot(app, "control-f-after-event")
        // Release the hardware modifier before leaving this test: XCTest/iOS can retain it across app relaunches.
        pane.typeKey("f", modifierFlags: [])
        if !opened { attachTree(app, "control-f-search-not-shown") }
        XCTAssertTrue(opened, "Ctrl+F did not open the in-place search field")
    }

    /// Real Command events exercise UIKit -> shared mapping -> page bridge, not a synthetic JS command.
    func testCommandFAndBUseReadingShortcuts() throws {
        let app = try launchReading()
        let pane = firstPane(app)
        XCTAssertTrue(pane.waitForExistence(timeout: 15))
        // A verse tap opens the page's selection menu, whose Ctrl+B correctly bookmarks instead of opening the chooser.
        // Sending to the pane itself focuses it without that unrelated selection action.
        pane.typeKey("b", modifierFlags: .command)
        app.typeKey("b", modifierFlags: [])
        let back = app.buttons["Back"]
        XCTAssertTrue(back.waitForExistence(timeout: 15), "Cmd+B must open the same chooser as Ctrl+B")
        back.tap()
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 15))
        XCTAssertFalse(back.exists, "one Cmd+B must not open two choosers")
        firstPane(app).typeKey("f", modifierFlags: .command)
        app.typeKey("f", modifierFlags: [])
        // #3989: UIKit does not deliver Cmd+F to pressesBegan yet; remove this expectation when it does.
        XCTExpectFailure("Cmd+F is not delivered natively yet (#3989)", strict: false) {
            XCTAssertTrue(element(app, "reading-search-field").waitForExistence(timeout: 15), "Cmd+F must open Find")
        }
        shot(app, "command-f-search")
    }

    private func historySheetTitle(_ app: XCUIApplication) -> XCUIElement {
        app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'History ('")).firstMatch
    }

    /// #4204: Cmd+Y (Safari's History key) on the reading pane opens the History sheet. Run it in its own xcodebuild
    /// invocation when possible: after another class's chord tests the simulator can drop the Command flag (the press
    /// then arrives as a plain "y", seen 2026-11-22; see #3980 / #3989).
    func testCommandYOpensHistory() throws {
        let app = try launchReading()
        let pane = firstPane(app)
        XCTAssertTrue(pane.waitForExistence(timeout: 15))
        pane.typeKey("y", modifierFlags: .command)
        app.typeKey("y", modifierFlags: [])
        let opened = historySheetTitle(app).waitForExistence(timeout: 15)
        shot(app, "command-y-history")
        if !opened { attachTree(app, "command-y-no-history") }
        XCTAssertTrue(opened, "Cmd+Y must open the History sheet")
    }

    /// #4204: the focused Find field keeps Cmd+Y; it is no reading shortcut there.
    func testCommandYInFindFieldStaysWithTheField() throws {
        let app = try launchReading()
        guard let field = openFind(app, "command-y-field") else { return }
        field.tap()
        XCTAssertTrue(waitUntil(timeout: 5) { field.debugDescription.contains("Keyboard Focused") }, "the Find field has no keyboard focus")
        field.typeKey("y", modifierFlags: .command)
        usleep(2_000_000)
        shot(app, "command-y-in-field")
        XCTAssertFalse(historySheetTitle(app).exists, "Cmd+Y in the Find field must not open History")
        XCTAssertTrue(field.debugDescription.contains("Keyboard Focused"), "the field must keep the keyboard focus")
        field.typeKey("y", modifierFlags: [])
    }

    /// Repeating Cmd+F over results replaces the previous query, without a manual field tap or clear.
    func testCommandFSelectsAnExistingSearchQuery() throws {
        throw XCTSkip("Cmd+F is not delivered natively yet (#3989); the shared select-all path is covered by Compose tests")
        let app = try launchReading()
        firstPane(app).typeKey("f", modifierFlags: .command)
        let field = element(app, "reading-search-field")
        XCTAssertTrue(field.waitForExistence(timeout: 15))
        field.typeText("light\n")
        // Search submission releases the field. Another shortcut must reacquire it and select the query.
        app.typeKey("f", modifierFlags: .command)
        XCTAssertTrue(waitUntil(timeout: 10) { field.debugDescription.contains("Keyboard Focused") })
        app.typeText("hope")
        XCTAssertTrue(waitUntil(timeout: 10) { (field.value as? String) == "hope" }, "typing must replace the selected query")
        shot(app, "command-f-query-replaced")
        app.typeKey("f", modifierFlags: [])
    }

    /// Ctrl+B must push exactly one chooser: one Back must return to reading, not uncover a second chooser.
    func testControlBOpensExactlyOneChooser() throws {
        let app = try launchReading()
        firstPane(app).typeKey("b", modifierFlags: .control)
        app.typeKey("b", modifierFlags: [])
        let back = app.buttons["Back"]
        XCTAssertTrue(back.waitForExistence(timeout: 15), "Ctrl+B must open the passage chooser")
        back.tap()
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 15),
                      "one chord must push only one chooser; one Back must restore reading")
        XCTAssertFalse(back.exists, "a duplicate chooser remains after one Back")
        shot(app, "control-b-one-back")
    }

    private func openNoteEditor(_ app: XCUIApplication) -> XCUIElement? {
        let number = app.webViews.staticTexts.matching(NSPredicate(format: "label == '16'")).firstMatch
        guard number.waitForExistence(timeout: 30), waitUntil(timeout: 10, { number.isHittable }) else {
            attachTree(app, "note-keyboard-no-verse"); XCTFail("John 3:16 is not hittable"); return nil
        }
        number.tap()
        let action = app.webViews.descendants(matching: .any).matching(NSPredicate(format:
            "label == 'Note' OR label == 'Write a note'")).firstMatch
        guard action.waitForExistence(timeout: 20), action.isHittable else {
            attachTree(app, "note-keyboard-no-action"); XCTFail("no note action"); return nil
        }
        action.tap()
        let editor = app.webViews.textViews.firstMatch
        guard editor.waitForExistence(timeout: 30) else {
            attachTree(app, "note-keyboard-no-editor"); XCTFail("no WebKit note editor"); return nil
        }
        editor.tap()
        return editor
    }

    /// The software keyboard's frame once it has stopped moving, or nil (with a failure recorded).
    private func settledKeyboard(_ app: XCUIApplication, _ step: String) -> CGRect? {
        let keyboard = app.keyboards.firstMatch
        guard keyboard.waitForExistence(timeout: 10), keyboard.frame.height > 150 else {
            attachTree(app, "\(step)-no-keyboard")
            XCTFail("\(step): no software keyboard (simulator hardware keyboard connected?)"); return nil
        }
        _ = waitUntil(timeout: 2) { false }
        return keyboard.frame
    }

    /// Two windows, the second one minimised: its button in the rail is what the keyboard used to cover.
    private func minimiseSecondWindow(_ app: XCUIApplication) -> Bool {
        addWindow(app, from: 1)
        guard let tab = windowTabs(app).last else {
            attachTree(app, "keyboard-no-tab"); XCTFail("no window tab to minimise"); return false
        }
        tab.press(forDuration: 1.0)
        tapMenuItem(app, ["Minimise"], "keyboard minimise")
        guard waitUntil(timeout: 15, { self.visiblePaneIds(app).count == 1 }) else {
            attachTree(app, "keyboard-not-minimised"); XCTFail("the second window was not minimised"); return false
        }
        return true
    }

    /// #4436: the reading view ends at the top of the on-screen keyboard, as on Android: the buttons of the minimised
    /// windows and the whole note stay visible, and scrolling the text behind the note does not move the note.
    func testKeyboardShrinksTheReadingView() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        continueAfterFailure = true
        guard minimiseSecondWindow(app) else { return }
        let paneBefore = readingPaneFrame(app), verseBefore = verse16Number(app)?.frame
        guard let editor = openNoteEditor(app) else { return }
        guard let keyboard = settledKeyboard(app, "keyboard-note") else { return }
        editor.typeText("alpha beta")
        _ = waitUntil(timeout: 1) { false }
        shot(app, "keyboard-note-open")
        attachTree(app, "keyboard-note-open")
        let pane = readingPaneFrame(app), note = editor.frame
        let button = windowTabs(app).last?.frame ?? .null
        NSLog("%@", "KEYBOARD-INSET note: pane \(paneBefore) -> \(pane) note=\(note) button=\(button) keyboard=\(keyboard)")
        XCTAssertLessThanOrEqual(pane.maxY, keyboard.minY + 1, "the pane reaches under the keyboard")
        XCTAssertLessThanOrEqual(button.maxY, keyboard.minY + 1, "the minimised window's button is under the keyboard")
        XCTAssertLessThanOrEqual(note.maxY, keyboard.minY + 1, "the note's bottom is under the keyboard")
        XCTAssertEqual(pane.minY, paneBefore.minY, accuracy: 1, "the keyboard lifted the whole reading view")

        // Scroll the text that is still visible between the toolbar and the keyboard (or the note), in the margin beside
        // the note's box.
        let x = pane.maxX - 8, bottom = min(keyboard.minY - 130, note.minY - 60)
        guard let lineBefore = verse16Number(app)?.frame else { XCTFail("verse 16 left the view when the note opened"); return }
        // WebKit scrolls to the focused editor on some openings only; ReadingWkWebViewScrollTest covers that directly.
        XCTAssertEqual(lineBefore.minY, verseBefore?.minY ?? .nan, accuracy: 2, "opening the note moved the text")
        screenPoint(x, bottom).press(forDuration: 0.05, thenDragTo: screenPoint(x, pane.minY + 40))
        _ = waitUntil(timeout: 2) { false }
        shot(app, "keyboard-note-scrolled")
        NSLog("%@", "KEYBOARD-INSET scrolled: note \(note) -> \(editor.frame) verse \(lineBefore) -> \(verse16Number(app)?.frame ?? .null) pane=\(readingPaneFrame(app))")
        XCTAssertEqual(editor.frame.minY, note.minY, accuracy: 2, "scrolling the text moved the note")
        XCTAssertNotEqual(verse16Number(app)?.frame.minY ?? -.infinity, lineBefore.minY, "the drag did not scroll the text: nothing was tested")

        // A tap on the note's own toolbar (Bold, its first button) still reaches it: the editing goes on.
        screenPoint(note.minX + 14, note.maxY + 32).tap()
        editor.typeText(" gamma")
        shot(app, "keyboard-note-bold")
        XCTAssertTrue(waitUntil(timeout: 10) { (editor.value as? String ?? "").contains("gamma") }, "typing after Bold: \(editor.value ?? "nil")")

        // A tap outside the note ends the editing; the keyboard goes and the view gets its height back.
        screenPoint(pane.midX, pane.minY + 40).tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !app.keyboards.firstMatch.exists }, "the keyboard did not close")
        XCTAssertTrue(waitUntil(timeout: 5) { self.readingPaneFrame(app) == paneBefore },
                      "after the keyboard closed: \(readingPaneFrame(app)), before it opened: \(paneBefore)")
        shot(app, "keyboard-closed")
    }

    /// #4436: turning the device with the keyboard up leaves no empty band. On an iPhone the turn ends the editing and
    /// closes the keyboard (also without the shrink); UIKit then announces a landscape keyboard that never stays.
    func testKeyboardShrinkFollowsRotation() throws {
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        continueAfterFailure = true
        let paneBefore = readingPaneFrame(app), verseBefore = verse16Number(app)?.frame
        guard openNoteEditor(app) != nil, settledKeyboard(app, "keyboard-rotation") != nil else { return }
        for (orientation, step) in [(UIDeviceOrientation.landscapeLeft, "landscape"), (.portrait, "portrait")] {
            device.orientation = orientation
            _ = waitUntil(timeout: 4) { false }
            shot(app, "keyboard-rotation-\(step)")
            let pane = readingPaneFrame(app), keyboard = app.keyboards.firstMatch
            NSLog("%@", "KEYBOARD-INSET \(step): pane=\(pane) keyboard=\(keyboard.exists ? keyboard.frame : .null)")
            // Without a keyboard the pane reaches the bottom edge of the app.
            let limit = keyboard.exists ? keyboard.frame.minY : app.frame.maxY
            XCTAssertLessThanOrEqual(pane.maxY, limit + 1, "\(step): the pane reaches under the keyboard")
            if !keyboard.exists { XCTAssertEqual(pane.maxY, limit, accuracy: 1, "\(step): an empty band without a keyboard") }
        }
        XCTAssertEqual(verse16Number(app)?.frame.minY ?? .nan, verseBefore?.minY ?? .infinity, accuracy: 30,
                       "the rotations moved the text away from the verse")
        let pane = readingPaneFrame(app)
        screenPoint(pane.midX, pane.minY + 40).tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !app.keyboards.firstMatch.exists }, "the keyboard did not close")
        XCTAssertTrue(waitUntil(timeout: 5) { self.readingPaneFrame(app) == paneBefore },
                      "after the rotations: \(readingPaneFrame(app)), at the start: \(paneBefore)")
    }

    /// #4436: the keyboard of the toolbar's search field only covers the text, as on Android.
    func testKeyboardOfTheFindFieldShrinksNothing() throws {
        let app = try launchReading()
        let paneBefore = readingPaneFrame(app)
        guard let field = openFind(app, "keyboard-find") else { return }
        field.tap()
        guard settledKeyboard(app, "keyboard-find") != nil else { return }
        shot(app, "keyboard-find")
        XCTAssertEqual(readingPaneFrame(app), paneBefore)
    }

    /// #4436: on a Mac there is no on-screen keyboard; the inset Compose computes there must not shrink the view.
    func testKeyboardShrinksNothingOnTheMacPath() throws {
        let app = try launchReading(extraArguments: ["-simulateMacInsets"])
        let paneBefore = readingPaneFrame(app)
        guard openNoteEditor(app) != nil, settledKeyboard(app, "keyboard-mac") != nil else { return }
        shot(app, "keyboard-mac")
        XCTAssertEqual(readingPaneFrame(app), paneBefore)
    }

    private func verse16Number(_ app: XCUIApplication) -> XCUIElement? {
        let e = app.webViews.staticTexts.matching(NSPredicate(format: "label == '16'")).firstMatch
        return e.exists ? e : nil
    }

    // EVIDENCE-BEGIN
    func testEvidenceRotationVariants() throws {
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }
        for round in 1...3 { for v in ["plain", "noshrink", "shrink"] {
            device.orientation = .portrait
            let app = try launchReading(extraArguments: v == "noshrink" ? ["-simulateMacInsets"] : [])
            if v == "plain" { _ = verse16Number(app)?.waitForExistence(timeout: 20) }
            else { guard openNoteEditor(app) != nil, app.keyboards.firstMatch.waitForExistence(timeout: 10) else { return } }
            _ = waitUntil(timeout: 1.5) { false }
            NSLog("%@", "K4436 TURN \(round) \(v)")
            device.orientation = .landscapeLeft
            Thread.sleep(forTimeInterval: 4)
            NSLog("%@", "K4436 TURNED \(round) \(v)")
            app.terminate()
        } }
    }

    func testEvidenceRepeatOpen() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        continueAfterFailure = true
        for i in 1...10 {
            let before = verse16Number(app)?.frame ?? .null
            guard openNoteEditor(app) != nil else { return }
            _ = waitUntil(timeout: 1.5) { false }
            let after = verse16Number(app)?.frame ?? .null
            NSLog("%@", "K4436 UITEST opened \(i) verse=\(before) -> \(after)")
            if after.isNull || abs(after.minY - before.minY) > 2 { XCTFail("jump at \(i): \(before) -> \(after)"); return }
            let pane = readingPaneFrame(app)
            screenPoint(pane.midX, pane.minY + 40).tap()
            guard waitUntil(timeout: 10, { !app.keyboards.firstMatch.exists }) else { XCTFail("keyboard stays"); return }
            _ = waitUntil(timeout: 1) { false }
        }
    }

    private func evidence(_ app: XCUIApplication, _ step: String) {
        _ = waitUntil(timeout: 2) { false }
        shot(app, "ev-\(step)")
        let panes = app.webViews.allElementsBoundByIndex.map { "\($0.identifier.suffix(6)) \($0.frame)" }
        let editors = app.webViews.textViews.allElementsBoundByIndex.map(\.frame)
        NSLog("%@", "KEYBOARD-EVIDENCE \(step): panes=\(panes) editors=\(editors) keyboard=\(app.keyboards.firstMatch.exists ? app.keyboards.firstMatch.frame : .null)")
    }

    func testEvidenceDarkSplit() throws {
        let app = try launchReading(extraArguments: ["-night_mode_pref3", "manual", "-night_mode_pref", "YES"])
        if isPad { maximizePadWindow(app) }
        addWindow(app, from: 1)
        guard openNoteEditor(app) != nil else { return }
        evidence(app, "split-note-dark")
    }

    func testEvidenceMyNotes() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        let number = app.webViews.staticTexts.matching(NSPredicate(format: "label == '16'")).firstMatch
        number.tap()
        let action = app.webViews.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'My Notes'")).firstMatch
        guard action.waitForExistence(timeout: 15) else { attachTree(app, "ev-mynotes-no-action"); XCTFail("no My Notes action"); return }
        action.tap()
        _ = waitUntil(timeout: 6) { false }
        shot(app, "ev-mynotes-opened"); attachTree(app, "ev-mynotes-opened")
        let text = app.webViews.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Lorem'")).firstMatch
        if text.exists { screenPoint(text.frame.minX + 60, text.frame.minY + 12).tap() }
        evidence(app, "mynotes-edit")
        app.typeText("typed ")
        evidence(app, "mynotes-typed"); attachTree(app, "ev-mynotes-edit")
    }

    func testEvidenceStudyPad() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        guard openDrawerRow(app, "Study Pads") else { return }
        let salvation = byLabel(app, "Salvation")
        guard salvation.waitForExistence(timeout: 20) else { attachTree(app, "ev-studypad-none"); XCTFail("no StudyPad"); return }
        salvation.tap()
        _ = waitUntil(timeout: 6) { false }
        shot(app, "ev-studypad-opened"); attachTree(app, "ev-studypad-opened")
        let link = app.webViews.links.matching(NSPredicate(format: "label BEGINSWITH 'Exo 20'")).firstMatch
        let p = readingPaneFrame(app)
        screenPoint(p.maxX - (isPad ? 122 : 46), link.exists ? link.frame.midY : p.minY + 92).tap()
        _ = waitUntil(timeout: 2) { false }
        shot(app, "ev-studypad-menu"); attachTree(app, "ev-studypad-menu")
        // The menu's first icon (add a text entry) has no label: found by its place.
        screenPoint(p.minX + (isPad ? 385 : 40), (link.exists ? link.frame.midY : p.minY + 92)).tap()
        _ = waitUntil(timeout: 3) { false }
        evidence(app, "studypad-edit"); attachTree(app, "ev-studypad-edit")
    }

    func testEvidenceMarkdownNote() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        guard openDrawerRow(app, "Application preferences"), waitForSettingsRoot(app) else { return }
        revealSettingsRow(app, "notes_content_type").tap()
        let md = byLabel(app, "Markdown")
        guard md.waitForExistence(timeout: 10) else { attachTree(app, "ev-md"); XCTFail("no Markdown choice"); return }
        md.tap()
        _ = waitUntil(timeout: 2) { false }
        app.buttons["Back"].firstMatch.tap()
        _ = waitUntil(timeout: 3) { false }
        guard let editor = openNoteEditor(app) else { return }
        editor.typeText("alpha")
        evidence(app, "markdown-note"); attachTree(app, "ev-markdown-note")
    }

    func testEvidenceSearchField() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        guard let field = openFind(app, "ev-find") else { return }
        field.tap()
        evidence(app, "find-field")
    }

    func testEvidenceDialog() throws {
        let app = try launchReading()
        if isPad { maximizePadWindow(app) }
        guard openWorkspaceSelector(app, "ev-dialog") else { return }
        byLabel(app, "New").tap()
        let field = app.textViews.firstMatch
        if field.waitForExistence(timeout: 10) { field.tap() }
        evidence(app, "dialog-field")
    }
    // EVIDENCE-END

    func testNoteEditorOptionLeftControl() throws {
        let app = try launchReading()
        guard let editor = openNoteEditor(app) else { return }
        editor.typeText("alpha beta")
        guard waitUntil(timeout: 10, { (editor.value as? String) == "alpha beta" }) else {
            XCTFail("note editor initial value incorrect: \(editor.value ?? "nil")"); return
        }
        guard waitUntil(timeout: 5, { editor.debugDescription.contains("Keyboard Focused") }) else {
            XCTFail("note editor is not keyboard focused"); return
        }
        editor.typeKey(XCUIKeyboardKey.leftArrow, modifierFlags: .option)
        editor.typeText("X")
        guard waitUntil(timeout: 10, {
            guard let value = editor.value as? String else { return false }
            return value.filter { $0 == "X" }.count == 1 && value.replacingOccurrences(of: "X", with: "") == "alpha beta"
        }) else {
            XCTFail("note editor did not insert exactly one X: \(editor.value ?? "nil")"); return
        }
        // Issue #3980: XCTest's Option+arrow chord intermittently loses the arrow inside UIKit/WebKit, also in a bare
        // WKWebView without SwiftUI, Compose or app code (WebKitChordProbeUITests); strict again once that passes.
        XCTExpectFailure("System loss of XCTest Option+arrow chords in WebKit editors (#3980)", options: .nonStrict()) {
            XCTAssertTrue(waitUntil(timeout: 10) { (editor.value as? String) == "alpha Xbeta" },
                          "Option+Left should move to the previous word: \(editor.value ?? "nil")")
        }
        XCTAssertFalse(element(app, "reading-search-field").exists)
        XCTAssertFalse(app.buttons["Back"].exists)
    }

    /// Option+Right stays in the real WebKit note editor rather than triggering a reading action.
    func testNoteEditorKeepsHardwareNavigationChords() throws {
        let app = try launchReading()
        guard let editor = openNoteEditor(app) else { return }
        editor.typeText("alpha beta")
        guard waitUntil(timeout: 10, { (editor.value as? String) == "alpha beta" }) else {
            XCTFail("note editor initial value incorrect: \(editor.value ?? "nil")"); return
        }
        editor.coordinate(withNormalizedOffset: CGVector(dx: 0.01, dy: 0.5)).tap()
        guard waitUntil(timeout: 5, { editor.debugDescription.contains("Keyboard Focused") }) else {
            XCTFail("note editor is not keyboard focused"); return
        }
        editor.typeKey(XCUIKeyboardKey.rightArrow, modifierFlags: .option)
        editor.typeText("X")
        guard waitUntil(timeout: 10, {
            guard let value = editor.value as? String else { return false }
            return value.filter { $0 == "X" }.count == 1 && value.replacingOccurrences(of: "X", with: "") == "alpha beta"
        }) else {
            XCTFail("note editor did not insert exactly one X: \(editor.value ?? "nil")"); return
        }
        // Issue #3980: XCTest's Option+arrow chord intermittently loses the arrow inside UIKit/WebKit, also in a bare
        // WKWebView without SwiftUI, Compose or app code (WebKitChordProbeUITests); strict again once that passes.
        XCTExpectFailure("System loss of XCTest Option+arrow chords in WebKit editors (#3980)", options: .nonStrict()) {
            XCTAssertTrue(waitUntil(timeout: 10) { (editor.value as? String) == "alphaX beta" },
                          "Option+Right should move by a word before insertion: \(editor.value ?? "nil")")
        }
        XCTAssertFalse(element(app, "reading-search-field").exists, "editor chord opened reading search")
        XCTAssertFalse(app.buttons["Back"].exists, "editor chord opened the passage chooser")
    }

    func testNoteEditorControlBMovesCaret() throws {
        let app = try launchReading()
        guard let editor = openNoteEditor(app) else { return }
        editor.typeText("alpha beta")
        guard waitUntil(timeout: 10, { (editor.value as? String) == "alpha beta" }) else {
            XCTFail("note editor initial value incorrect: \(editor.value ?? "nil")"); return
        }
        guard waitUntil(timeout: 5, { editor.debugDescription.contains("Keyboard Focused") }) else {
            XCTFail("note editor is not keyboard focused"); return
        }
        editor.typeKey("b", modifierFlags: .control)
        editor.typeText("X")
        XCTAssertTrue(waitUntil(timeout: 10) { (editor.value as? String) == "alpha betXa" },
                      "Control+B did not move the editor caret: \(editor.value ?? "nil")")
        XCTAssertFalse(element(app, "reading-search-field").exists, "editor chord opened reading search")
        XCTAssertFalse(app.buttons["Back"].exists, "editor chord opened the passage chooser")
    }

    /// Unconsumed editing chords must not bubble into the reading host.
    func testSearchFieldKeepsItsKeyboardChords() throws {
        let app = try launchReading()
        guard openDrawerRow(app, "Find") else { return }
        let field = element(app, "reading-search-field")
        XCTAssertTrue(field.waitForExistence(timeout: 15))
        field.tap()
        XCTAssertTrue(waitUntil(timeout: 5) { field.debugDescription.contains("Keyboard Focused") })
        field.typeText("love")
        XCTAssertTrue(waitUntil(timeout: 5) { (field.value as? String) == "love" })
        field.typeKey("b", modifierFlags: .control)
        XCTAssertTrue(field.exists, "Ctrl+B in the field must not open a Bible chooser")
        XCTAssertFalse(app.buttons["Back"].exists, "editing chord escaped to reading navigation")
        XCTAssertTrue(field.debugDescription.contains("Keyboard Focused"), "the field must keep keyboard focus")
        // Whether UIKit/Compose inserts 'b' for Control+B is the editor's policy, not a reading action.
    }

    // MARK: #4003: Back (hardware Esc, edge swipe) on the reading view
    //
    // XCTest cannot press a hardware Esc here: on Xcode 26.6 / iOS 26.5 simulators `typeKey(.escape)` never reaches the
    // app (not even `UIWindow.sendEvent`, while letters, Tab, Shift and Control do; probed in a bare WKWebView window, see
    // docs/superpowers/status/2026-11-06-issue-4003-escape-back.md). The left-edge swipe is the other UIKit input of the
    // same route (UIKitNavigationEventInput -> the scene's back dispatcher -> the reading view's back chain), so these
    // tests drive back with it; Esc itself needs a real keyboard (maintainer check on a Mac).

    /// A fast drag from the very left screen edge to the right, as a back swipe.
    private func leftEdgeSwipe(_ app: XCUIApplication) {
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.0, dy: 0.55))
        start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.55)),
                    withVelocity: .fast, thenHoldForDuration: 0)
    }

    /// Opens Find from the drawer and returns its field, or nil (with a failure recorded).
    private func openFind(_ app: XCUIApplication, _ step: String) -> XCUIElement? {
        guard openDrawerRow(app, "Find") else { return nil }
        let field = element(app, "reading-search-field")
        guard field.waitForExistence(timeout: 15) else {
            attachTree(app, "\(step)-no-find-field"); XCTFail("Find did not open"); return nil
        }
        return field
    }

    /// #4196 regression guard: leaving the app with the Find field focused and coming back leaves the keyboard focus in
    /// the field (the pane's resume claim, #3968, must not take it). The defect itself (Find open, field not focused, e.g.
    /// with the results sheet up: the claim handed first responder to the WKWebView, which swallows a hardware Esc) is
    /// not visible to XCTest, which neither sees a WKContentView first responder nor can press Esc on the simulator
    /// (#4003 below); `SelectionFirstResponderTest` covers that gate.
    func testFindFieldKeepsKeyboardFocusAfterAppRoundTrip() throws {
        let app = try launchReading()
        guard let field = openFind(app, "round-trip") else { return }
        field.tap()
        XCTAssertTrue(waitUntil(timeout: 5) { field.debugDescription.contains("Keyboard Focused") }, "the Find field has no keyboard focus")
        field.typeText("love")
        XCTAssertTrue(waitUntil(timeout: 5) { (field.value as? String) == "love" })
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackgroundSuspended, timeout: 10) || app.wait(for: .runningBackground, timeout: 5))
        app.activate()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 15))
        // The pane's claim runs two frames after RESUMED; give it time before reading the focus.
        usleep(2_000_000)
        shot(app, "round-trip-after-activate")
        XCTAssertTrue(field.exists, "Find must still be open after the round trip")
        let focused = field.debugDescription.contains("Keyboard Focused")
        if !focused { attachTree(app, "round-trip-field-not-focused") }
        XCTAssertTrue(focused, "after the app round trip the Find field must keep the keyboard focus (#4196)")
        // The field still takes typed text.
        field.typeText("x")
        XCTAssertTrue(waitUntil(timeout: 5) { (field.value as? String) == "lovex" }, "typing after the round trip: \(field.value ?? "nil")")
    }

    /// Back from the reading view's chain: with Find open (and the index prompt or results sheet over it, when a search
    /// ran), a left-edge back swipe closes the topmost layer only, then Find, and stays on reading. Before #4003 the
    /// iOS reading destination registered no back handler, so the swipe did nothing in Find.
    func testEdgeSwipeBackClosesSearchSheetThenFind() throws {
        let app = try launchReading()
        guard let field = openFind(app, "edge-back") else { return }
        field.tap()
        XCTAssertTrue(waitUntil(timeout: 5) { field.debugDescription.contains("Keyboard Focused") }, "the Find field has no keyboard focus")
        field.typeText("Nicodemus\n")
        let countLabel = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label MATCHES %@", "[0-9]+ verses in [0-9]+ translations")).firstMatch
        let create = app.buttons.matching(NSPredicate(format: "label == 'Create'")).firstMatch
        let sheetShown = waitUntil(timeout: 60) { countLabel.exists || create.exists }
        shot(app, "edge-back-sheet-before")
        guard sheetShown else { attachTree(app, "edge-back-no-sheet"); XCTFail("no search sheet after Return"); return }
        XCTAssertEqual(nicodemusInWebViews(app), nicodemusPerPane, "John 3 must be shown before the back swipes")
        leftEdgeSwipe(app)
        let sheetClosed = waitUntil(timeout: 10) { !countLabel.exists && !create.exists }
        shot(app, "edge-back-after-first")
        if !sheetClosed { attachTree(app, "edge-back-sheet-still-open") }
        XCTAssertTrue(sheetClosed, "the first back swipe must close the search sheet")
        XCTAssertTrue(field.exists, "the first back swipe must keep Find open behind the sheet")
        leftEdgeSwipe(app)
        let findClosed = waitUntil(timeout: 10) { !field.exists }
        shot(app, "edge-back-after-second")
        if !findClosed { attachTree(app, "edge-back-find-still-open") }
        XCTAssertTrue(findClosed, "the second back swipe must close Find")
        // The same drags must not also turn the chapter (the pane's chapter swipe waits for the back swipe to fail).
        usleep(1_500_000)
        let title = toolbarTitle(app)?.label ?? ""
        XCTAssertTrue(title.hasPrefix("John 3"), "a back swipe also turned the chapter: the title is '\(title)', expected John 3")
        XCTAssertTrue(element(app, "reading-host").exists, "back left the reading view")
        XCTAssertFalse(app.buttons["Back"].exists, "back opened a pushed screen")
    }

    /// A drag that starts at the left screen edge of the plain reading view stays with the Bible text (#4003 review): the
    /// back edge-swipe recognizer is enabled only while the reading view's back chain has something to close. Right to
    /// left first so the left-edge swipe has a previous chapter to return to.
    func testLeftEdgeSwipeOnReadingTurnsChapter() throws {
        let app = try launchReading()
        XCTAssertTrue(waitUntil(timeout: 20) { nicodemusInWebViews(app) == nicodemusPerPane }, "John 3 must be shown first")
        let pane = firstPane(app)
        XCTAssertTrue(pane.waitForExistence(timeout: 15), "no pane")
        let title = { self.toolbarTitle(app)?.label ?? "" }
        pane.swipeLeft()
        XCTAssertTrue(waitUntil(timeout: 30) { title().hasPrefix("John 4") }, "the left swipe did not open John 4: '\(title())'")
        leftEdgeSwipe(app)
        let back = waitUntil(timeout: 30) { title().hasPrefix("John 3") }
        shot(app, "edge-swipe-reading")
        if !back { attachTree(app, "edge-swipe-reading-not-john-3") }
        XCTAssertTrue(back, "a left-edge swipe on reading must turn back to John 3, got '\(title())'")
        XCTAssertTrue(element(app, "reading-host").exists && !app.buttons["Back"].exists, "the edge swipe navigated away")
    }

    /// #4003 review: only the LEADING edge is the back edge-swipe (Compose's end-edge back gesture is off), so a drag from
    /// the trailing (right) edge while Find is open is still a chapter swipe. Before the fix the pane ignored chapter
    /// swipes that started at either edge whenever back had something to close, and this drag did nothing.
    func testRightEdgeSwipeWithFindOpenTurnsChapter() throws {
        let app = try launchReading()
        XCTAssertTrue(waitUntil(timeout: 20) { nicodemusInWebViews(app) == nicodemusPerPane }, "John 3 must be shown first")
        guard let field = openFind(app, "right-edge") else { return }
        // Find replaces the toolbar title, so the chapter is read from the page: John 4:5 names Sychar, John 3 does not.
        let john4 = { app.webViews.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Sychar'")).count > 0
            && self.nicodemusInWebViews(app) == 0 }
        XCTAssertFalse(john4(), "John 4 shown before the swipe")
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 1.0, dy: 0.55)).withOffset(CGVector(dx: -2, dy: 0))
        start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: 0.55)),
                    withVelocity: .fast, thenHoldForDuration: 0)
        let turned = waitUntil(timeout: 30) { john4() }
        shot(app, "right-edge-swipe-find-open")
        if !turned { attachTree(app, "right-edge-swipe-not-john-4") }
        XCTAssertTrue(turned, "a right-edge drag with Find open must turn to John 4")
        XCTAssertTrue(field.exists, "the right-edge drag must not act as back and close Find")
    }

    /// #4005 checklist 1 on iOS: with the Bible pane (a WKWebView) holding focus, the drawer's Device synchronization ->
    /// Server URL sheet takes keyboard focus itself, and typed letters plus Backspace reach the field, not the pane.
    func testTextSheetFocusFromReadingPane() throws {
        let app = try launchReading()
        let pane = firstPane(app)
        XCTAssertTrue(pane.waitForExistence(timeout: 15), "no pane")
        pane.tap()
        guard openDrawerRow(app, "Device synchronization") else { return }
        let adapter = element(app, "settings-row-sync_adapter")
        XCTAssertTrue(adapter.waitForExistence(timeout: 30), "Device synchronization did not open")
        if !adapter.label.contains("Nextcloud") {
            adapter.tap()
            let choice = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Nextcloud")).firstMatch
            XCTAssertTrue(choice.waitForExistence(timeout: 10), "NextCloud choice missing")
            choice.tap()
            XCTAssertTrue(waitUntil(timeout: 15) { adapter.label.contains("Nextcloud") }, "Nextcloud not chosen")
        }
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Server URL")).firstMatch
        var swipes = 0
        while !(row.exists && row.isHittable) && swipes < 8 { app.swipeUp(); swipes += 1; usleep(800_000) }
        XCTAssertTrue(row.isHittable, "Server URL row not reachable")
        row.tap()
        let field = app.textViews.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10), "Server URL editor missing")
        let focused = XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: NSPredicate(format: "hasKeyboardFocus == true"),
                                                                     object: field)], timeout: 10) == .completed
        shot(app, "focus-from-reading-opened")
        if !focused { attachTree(app, "focus-from-reading-not-focused") }
        XCTAssertTrue(focused, "the Server URL editor did not take focus from the Bible pane")
        app.typeText("https://from-reading.examplex")
        app.typeText(XCUIKeyboardKey.delete.rawValue)
        XCTAssertTrue(waitUntil(timeout: 5) { (field.value as? String) == "https://from-reading.example" },
                      "typed text reads '\(field.value as? String ?? "nil")'")
        shot(app, "focus-from-reading-typed")
        app.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !field.exists }, "the sheet did not close after Cancel")
    }

    /// Drawer "Find" opens the in-place search field; "Nicodemus" + Return runs the search (creating the KJV index first
    /// when the prompt "An index is required to search" appears: "Create"), the sheet shows "<n> verses in 1
    /// translations" with n > 0 and result cards; the card of John 7:50 (or 19:39) opens that chapter (a chapter with
    /// one 'Nicodemus', unlike John 3 with three).
    func testInPlaceSearchShowsResults() throws {
        let app = try launchReading()
        guard openDrawerRow(app, "Find") else { return }
        let field = element(app, "reading-search-field")
        guard field.waitForExistence(timeout: 15) else {
            attachTree(app, "search-no-field"); XCTFail("the in-place search field did not open"); return
        }
        field.tap()
        XCTAssertTrue(waitUntil(timeout: 5) { field.debugDescription.contains("Keyboard Focused") }, "the search field has no keyboard focus")
        field.typeText("Nicodemus")
        XCTAssertTrue(waitUntil(timeout: 5) { (field.value as? String) == "Nicodemus" }, "the search field reads '\(field.value as? String ?? "nil")'")
        field.typeText("\n")

        let countLabel = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label MATCHES %@", "[0-9]+ verses in [0-9]+ translations")).firstMatch
        let create = app.buttons.matching(NSPredicate(format: "label == 'Create'")).firstMatch
        // Either the results arrive, or the index prompt comes first (a fresh simulator has no KJV index).
        _ = waitUntil(timeout: 60) { countLabel.exists || create.exists }
        if !countLabel.exists && create.exists {
            shot(app, "search-index-prompt")
            create.tap()
        }
        let results = countLabel.waitForExistence(timeout: 300)
        if !results { attachTree(app, "search-no-results"); shot(app, "search-no-results") }
        XCTAssertTrue(results, "no result count ('<n> verses in <m> translations') after searching 'Nicodemus'")
        guard results else { return }
        let total = Int(countLabel.label.split(separator: " ").first ?? "") ?? 0
        XCTAssertGreaterThan(total, 0, "the search found no verse: '\(countLabel.label)'")
        shot(app, "search-results")

        // A result card that leads away from John 3: John 7:50 or John 19:39 (each card is a clickable card whose
        // label starts with its reference).
        var target: XCUIElement?
        for _ in 0..<8 where target == nil {
            for ref in ["7:50", "19:39"] {
                let card = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS 'Nicodemus'", ref)).firstMatch
                if card.exists && card.isHittable { target = card; break }
            }
            if target == nil { nudgeSheetList(app) }
        }
        guard let card = target else {
            attachTree(app, "search-no-john-7-50-card"); XCTFail("no result card for John 7:50 or John 19:39 (total \(total))"); return
        }
        // The toolbar is the search bar now (no title), so the chapter is read from the web view's chapter marker.
        let expectedChapter = card.label.contains("7:50") ? 7 : 19
        card.tap()
        let opened = waitUntil(timeout: 30) { chapterMarkerShown(app, expectedChapter) }
        if !opened { attachTree(app, "search-card-did-not-open"); shot(app, "search-card-did-not-open") }
        XCTAssertTrue(opened, "tapping the card did not open John \(expectedChapter) (no chapter marker, Nicodemus x\(nicodemusInWebViews(app)))")
    }

    // MARK: Task 11: selection menu

    /// Long-presses a word that is on screen: the page selects it and UIKit shows the edit menu with the AndBible rows
    /// ahead of the system ones. The reader may be scrolled (the Mac tree showed the title at John 3:11), so 'Nicodemus'
    /// (verse 1) can be above the fold; the word is picked from ONE snapshot of the pane web view: the first plain word of
    /// five letters or more whose frame lies well inside the visible text area.
    private func longPressVisibleWord(_ app: XCUIApplication) -> Bool {
        let pane = firstPane(app)
        guard pane.waitForExistence(timeout: 20) else { attachTree(app, "selection-no-pane"); XCTFail("no pane web view"); return false }
        _ = waitUntil(timeout: 20) { nicodemusInWebViews(app) > 0 || !bibleWebViewWords(app).isEmpty }
        let visible = app.windows.firstMatch.frame
        var target: CGRect?
        func find(_ snapshot: XCUIElementSnapshot) {
            if target == nil, snapshot.elementType == .staticText, snapshot.label.count >= 5,
               snapshot.label.allSatisfy({ $0.isLetter }),
               snapshot.frame.minY > visible.minY + 220, snapshot.frame.maxY < visible.maxY - 160,
               snapshot.frame.minX > 20, snapshot.frame.maxX < visible.maxX - 20, snapshot.frame.width > 30 {
                target = snapshot.frame
            }
            for child in snapshot.children { find(child) }
        }
        if let snapshot = try? pane.snapshot() { find(snapshot) }
        guard let frame = target else {
            attachTree(app, "selection-no-word"); XCTFail("no visible plain word in the pane to select"); return false
        }
        app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0))
            .withOffset(CGVector(dx: frame.midX, dy: frame.midY)).press(forDuration: 1.2)
        return true
    }

    /// An item of the edit menu by exact label. The menu is paged on a narrow screen, so the next-page chevron is tried
    /// when the item is not on the first page.
    private func editMenuItem(_ app: XCUIApplication, _ label: String, timeout: TimeInterval = 12) -> XCUIElement? {
        let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
        let next = app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier == 'show.next.items.menu.button' OR label == 'Show more items'")).firstMatch
        let deadline = Date().addingTimeInterval(timeout)
        var pages = 0
        while Date() < deadline {
            if item.exists { return item }
            if next.exists && next.isHittable && pages < 4 { next.tap(); pages += 1 }
            usleep(500_000)
        }
        return item.exists ? item : nil
    }

    /// Two-step bookmarking (`disable_two_step_bookmarking` off, the default): the menu of a verse selection on a Bible
    /// has the single "Bookmark" row (`add_bookmark1`), not the step-two rows; choosing it shows "Selection"
    /// (`add_bookmark3`) and "Verses" (`add_bookmark_whole_verse1`). With the setting on both rows are in the first menu
    /// and "Bookmark" is not. The UIKit edit menu is driven by a long press on a word and read through the accessibility
    /// tree; if the Mac run shows the rows are not exposed, this test records the tree.
    func testTwoStepBookmarkFromSelection() throws {
        continueAfterFailure = true
        let app = try launchReading()
        // The setting survives `-resetDatabases`; a run that failed before the final reset left it on (#3949). Start from the
        // default (two-step) explicitly.
        _ = XCTContext.runActivity(named: "One-step bookmarking off (default)") { _ in setOneStepBookmarking(app, on: false) }
        XCTContext.runActivity(named: "two-step (default)") { _ in
            guard longPressVisibleWord(app) else { return }
            guard let bookmark = editMenuItem(app, "Bookmark") else {
                attachTree(app, "two-step-no-bookmark-row"); shot(app, "two-step-no-bookmark-row")
                XCTFail("the selection menu has no 'Bookmark' row"); return
            }
            shot(app, "two-step-first-menu")
            XCTAssertFalse(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Selection'")).firstMatch.exists,
                           "step-two row 'Selection' is shown before 'Bookmark' was chosen")
            XCTAssertFalse(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Verses'")).firstMatch.exists,
                           "step-two row 'Verses' is shown before 'Bookmark' was chosen")
            bookmark.tap()
            let selection = editMenuItem(app, "Selection"), verses = editMenuItem(app, "Verses")
            if selection == nil || verses == nil { attachTree(app, "two-step-no-step-two"); shot(app, "two-step-no-step-two") }
            XCTAssertNotNil(selection, "step two has no 'Selection' row")
            XCTAssertNotNil(verses, "step two has no 'Verses' row")
            shot(app, "two-step-second-menu")
        }

        // `disable_two_step_bookmarking` lives in the app settings store, not in NSUserDefaults, so a launch argument does
        // not reach it (the Mac run showed the two-step menu with the argument given): switch it on in the Application
        // preferences ("One-step bookmarking", `prefs_disable_two_step_bookmarking_title`), then go back to reading.
        paneMargin(app).tap()   // dismiss the edit menu and the selection
        _ = XCTContext.runActivity(named: "switch One-step bookmarking on") { _ in setOneStepBookmarking(app, on: true) }
        XCTContext.runActivity(named: "one-step (disable_two_step_bookmarking)") { _ in
            guard longPressVisibleWord(app) else { return }
            let selection = editMenuItem(app, "Selection"), verses = editMenuItem(app, "Verses")
            if selection == nil || verses == nil { attachTree(app, "one-step-no-rows"); shot(app, "one-step-no-rows") }
            XCTAssertNotNil(selection, "with two-step bookmarking off the first menu has no 'Selection' row")
            XCTAssertNotNil(verses, "with two-step bookmarking off the first menu has no 'Verses' row")
            XCTAssertFalse(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Bookmark'")).firstMatch.exists,
                           "the single 'Bookmark' row is shown although two-step bookmarking is off")
            shot(app, "one-step-menu")
        }
        // Put the setting back so it cannot leak into later tests (the settings store may survive `-resetDatabases`).
        paneMargin(app).tap()
        _ = XCTContext.runActivity(named: "switch One-step bookmarking off again") { _ in setOneStepBookmarking(app, on: false) }
    }

    /// Sets "One-step bookmarking" (`disable_two_step_bookmarking`) in the Application preferences to [on] (tapping only
    /// when it differs) and returns to the reading view (drawer closed). Returns false, failure recorded, when a step
    /// cannot be done.
    @discardableResult
    private func setOneStepBookmarking(_ app: XCUIApplication, on: Bool) -> Bool {
        guard openDrawerRow(app, "Application preferences") else { return false }
        let toggle = app.switches.matching(NSPredicate(format: "label CONTAINS 'One-step bookmarking'")).firstMatch
        var scrolls = 0
        while !(toggle.exists && toggle.isHittable) && scrolls < 15 { app.swipeUp(); scrolls += 1; usleep(800_000) }
        guard toggle.exists && toggle.isHittable else {
            attachTree(app, "settings-no-one-step-switch"); XCTFail("no 'One-step bookmarking' switch in the Application preferences"); return false
        }
        // A Compose switch is exposed as a Switch whose state is its `value` ("0"/"1"); `isSelected` did not move on the
        // Mac run, so both are read. If the tap in the row's middle does not toggle, tap the thumb at the trailing end.
        let state = { "\(toggle.value as? String ?? "nil")|\(toggle.isSelected)" }
        let before = state()
        attachTree(app, "settings-one-step-before (\(before))")
        let isOn = { (toggle.value as? String) == "1" || toggle.isSelected }
        if isOn() != on {
            toggle.tap()
            var changed = waitUntil(timeout: 4) { state() != before }
            if !changed {
                toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
                changed = waitUntil(timeout: 6) { state() != before }
            }
            if !changed { attachTree(app, "settings-one-step-unchanged (\(state()))"); shot(app, "settings-one-step-unchanged") }
            XCTAssertTrue(changed, "the 'One-step bookmarking' switch stays '\(before)' (value|selected) after tapping it")
        }
        let back = app.buttons["Back"]
        guard back.waitForExistence(timeout: 10) else { attachTree(app, "settings-no-back"); XCTFail("no 'Back' button in the settings"); return false }
        back.tap()
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 20), "did not return to the reading view")
        // Back returns to the reading view with the drawer still open over it (Mac tree): close it so the page is reachable.
        let scrim = app.buttons.matching(NSPredicate(format: "label == 'Close navigation menu'")).firstMatch
        if scrim.waitForExistence(timeout: 5) {
            scrim.tap()
            XCTAssertTrue(waitUntil(timeout: 10) { !scrim.exists }, "the drawer did not close")
        }
        XCTAssertTrue(waitUntil(timeout: 20) { toolbarShown(app) }, "the reading toolbar is not back after the preferences")

        return true
    }

    // MARK: New pane background

    /// Samples immediately after a split is opened, before waiting for Bible text. Native tests separately pin
    /// the background before attachment: XCTest screenshots alone cannot guarantee capture of every display frame.
    /// A link in the Bible text opens the link window (2026-11-03: no link opened on iOS or desktop). BibleView-JS opens
    /// every link with `window.location.assign` (`ab-w://` for a Strong's word, `osis://` for a cross-reference);
    /// `IosNavDelegate` must cancel that navigation and hand it to the window's `ReadingLinkHandler`. The provisioned
    /// KJV has Strong's numbers but no cross-references, so the link here is a Strong's word: the toolbar's Strong's
    /// button turns them on, a tap on "loved" (John 3:16) opens the links window as a second pane.
    func testStrongsWordLinkOpensTheLinkWindow() throws {
        // Portrait: the iPhone toolbar fits Bible, Commentary and Strong's (see testToolbarActionsOpenTheirDestinations).
        let app = try launchReading()
        defer { app.terminate() }
        XCTAssertEqual(paneIds(app).count, 1, "one window before the link tap")
        let strongs = byLabel(app, "Strong's numbers")
        guard strongs.waitForExistence(timeout: 10) else {
            attachTree(app, "link-no-strongs-button"); XCTFail("no 'Strong's numbers' toolbar button"); return
        }
        strongs.tap()
        // A word of the shown verse 16 ("For God so loved the world"; 'Nicodemus' is in verses 1-9, scrolled off
        // screen above, where a coordinate tap lands on the toolbar). The page re-renders with the words as links.
        let word = app.webViews.staticTexts.matching(NSPredicate(format: "label == 'loved'")).firstMatch
        let hittable = waitUntil(timeout: 30) { word.exists && word.isHittable }
        if !hittable { attachTree(app, "link-word-not-hittable") }
        XCTAssertTrue(hittable, "John 3:16 'loved' not on screen after turning Strong's on")
        sleep(2)
        word.tap()
        // A word with more than one action (the fixture bookmarks verse 16) opens the ambiguous-selection modal first;
        // its "Definition & Morphology" row is the Strong's link itself.
        let definition = app.descendants(matching: .any)
            .matching(NSPredicate(format: "label CONTAINS 'Definition & Morphology'")).firstMatch
        if definition.waitForExistence(timeout: 5) { definition.tap() }
        let opened = waitUntil(timeout: 30) { self.paneIds(app).count == 2 }
        shot(app, "strongs-link-window")
        if !opened { attachTree(app, "link-window-not-opened") }
        XCTAssertTrue(opened, "tapping a Strong's word did not open the link window (panes: \(paneIds(app)))")
    }

    func testNewSplitPaneStartsWithDayBackground() throws {
        let app = try launchReading(extraArguments: ["-night_mode_pref3", "manual", "-night_mode_pref", "NO"])
        let previousPanes = Set(paneIds(app))
        let plus = app.buttons["New window"]
        XCTAssertTrue(plus.waitForExistence(timeout: 10))
        plus.tap()
        let panes = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
        var newPane: XCUIElement?
        XCTAssertTrue(waitUntil(timeout: 10) {
            newPane = panes.allElementsBoundByIndex.first(where: { !previousPanes.contains($0.identifier) })
            return newPane != nil
        }, "the new split pane is missing")
        guard let newPane = newPane else { return }
        var samples: [Double] = []
        for index in 0..<8 {
            let f = newPane.frame
            XCTAssertGreaterThan(f.width, 40); XCTAssertGreaterThan(f.height, 80)
            let area = CGRect(x: f.minX + f.width * 0.03, y: f.minY + f.height * 0.25,
                              width: f.width * 0.03, height: f.height * 0.5)
            guard let brightness = screenLuminance(app, area) else { return XCTFail("cannot sample new pane") }
            samples.append(brightness)
            shot(app, "new-pane-day-\(index)")
            XCTAssertGreaterThan(brightness, 0.65, "black backing in new day pane, sample \(index): \(samples)")
        }
        assertTextOncePerPane(app, panes: 2, "day split background")
        let note = XCTAttachment(string: "new day split luminance: \(samples)")
        note.name = "new-pane-day-luminance"; note.lifetime = .keepAlways; add(note)
    }

    // MARK: Night mode live switch (close-out Review Focus 2 probe)

    /// With the night preference on manual, the overflow 'Night mode' toggle must darken the PAGE (the WebView), not
    /// only the native chrome, and switching back must make it light again. No restore is involved: this separates
    /// "a live night switch never reaches the iOS page" from "the page goes stale after a database restore".
    func testNightModeLiveSwitchReachesPage() throws {
        let app = try launchReading(extraArguments: ["-night_mode_pref3", "manual"])
        guard let before = readingPageLuminance(app) else { return XCTFail("the page could not be sampled before the switch") }
        let chromeBefore = readingChromeLuminance(app)
        tapNightModeRow(app)
        var after: Double?
        let changed = waitUntil(timeout: 20) {
            after = self.readingPageLuminance(app)
            return after.map { abs($0 - before) > 0.2 } ?? false
        }
        let chromeAfter = readingChromeLuminance(app)
        shot(app, "night-live-switched")
        let note = XCTAttachment(string: "page \(before) -> \(after.map { "\($0)" } ?? "nil"); chrome \(chromeBefore.map { "\($0)" } ?? "nil") -> \(chromeAfter.map { "\($0)" } ?? "nil")")
        note.name = "night-live-luminance"; note.lifetime = .keepAlways; add(note)
        // The chrome is the control: if it did not change either, the toggle itself did not happen.
        XCTAssertTrue(abs((chromeAfter ?? 0) - (chromeBefore ?? 0)) > 0.2, "the night toggle did not change the native chrome (tap missed?)")
        XCTAssertTrue(changed, "the night toggle changed the chrome but not the page: page \(before) -> \(after.map { "\($0)" } ?? "nil")")
        guard changed else { return }
        tapNightModeRow(app)
        let back = waitUntil(timeout: 20) { (self.readingPageLuminance(app)).map { abs($0 - before) < 0.1 } ?? false }
        shot(app, "night-live-switched-back")
        XCTAssertTrue(back, "switching night mode back did not restore the page brightness \(before)")
    }

    /// Opens the overflow menu and taps its hittable 'Night mode' row (the tree can hold a second, off-screen copy).
    private func tapNightModeRow(_ app: XCUIApplication) {
        let rows = app.buttons.matching(NSPredicate(format: "label == 'Night mode'"))
        // A night toggle leaves the overflow menu open by design (ReadingOverflowController returns true for toggles).
        if !(rows.allElementsBoundByIndex.contains { $0.isHittable }) {
            let more = byLabel(app, "More options")
            XCTAssertTrue(more.waitForExistence(timeout: 10), "no 'More options'")
            more.tap()
        }
        XCTAssertTrue(rows.firstMatch.waitForExistence(timeout: 10), "no 'Night mode' row")
        guard let row = rows.allElementsBoundByIndex.first(where: { $0.isHittable && $0.isEnabled }) else {
            attachTree(app, "night-row-not-hittable"); return XCTFail("no hittable, enabled 'Night mode' row")
        }
        row.tap()
        _ = waitUntil(timeout: 10) { !rows.firstMatch.exists }
        usleep(2_000_000)
    }

    /// Mean brightness of the inner page area of the first pane (16 x 16 downsample of a screenshot crop), or nil.
    // Left 35 % only: the open overflow popup covers the right half of a phone page.
    private func readingPageLuminance(_ app: XCUIApplication) -> Double? {
        let f = readingPaneFrame(app)
        guard f.width > 40, f.height > 80 else { return nil }
        return screenLuminance(app, CGRect(x: f.minX + f.width * 0.05, y: f.minY + f.height * 0.25, width: f.width * 0.35, height: f.height * 0.5))
    }

    /// The pane's frame while it is in the accessibility tree, else the last one seen: after a night switch the open
    /// overflow popup takes the pane out of the tree although the page is still on screen.
    private var lastReadingPaneFrame = CGRect.zero
    private func readingPaneFrame(_ app: XCUIApplication) -> CGRect {
        let pane = firstPane(app)
        if pane.exists, pane.frame.width > 40, pane.frame.height > 80 { lastReadingPaneFrame = pane.frame }
        return lastReadingPaneFrame
    }

    /// Mean brightness of the toolbar strip above the pane, or nil.
    private func readingChromeLuminance(_ app: XCUIApplication) -> Double? {
        let paneFrame = readingPaneFrame(app)
        guard paneFrame.minY > 40 else { return nil }
        return screenLuminance(app, CGRect(x: 0, y: paneFrame.minY - 30, width: app.frame.width * 0.4, height: 20))
    }

    private func screenLuminance(_ app: XCUIApplication, _ area: CGRect) -> Double? {
        let window = app.frame
        guard window.width > 0, let full = app.screenshot().image.cgImage, full.width > 40 else { return nil }
        let scale = CGFloat(full.width) / window.width
        let crop = CGRect(x: area.minX * scale, y: area.minY * scale, width: area.width * scale, height: area.height * scale)
            .integral.intersection(CGRect(x: 0, y: 0, width: full.width, height: full.height))
        guard crop.width > 8, crop.height > 8, let cg = full.cropping(to: crop) else { return nil }
        let side = 16
        var pixels = [UInt8](repeating: 0, count: side * side * 4)
        let drawn = pixels.withUnsafeMutableBytes { buffer -> Bool in
            guard let context = CGContext(data: buffer.baseAddress, width: side, height: side, bitsPerComponent: 8,
                                          bytesPerRow: side * 4, space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return false }
            context.draw(cg, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard drawn else { return nil }
        var sum = 0.0
        for i in stride(from: 0, to: pixels.count, by: 4) {
            sum += (0.299 * Double(pixels[i]) + 0.587 * Double(pixels[i + 1]) + 0.114 * Double(pixels[i + 2])) / 255
        }
        return sum / Double(side * side)
    }
}
