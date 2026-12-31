import XCTest

/// Real-app flows (I2 phase 2 join): fresh install -> Welcome -> Easy start download -> reading; relaunch; iPad.
/// Uses explicit DEBUG-only device settings and finite real-feature routes. Reset deletes app data,
/// not UserDefaults. Each lifecycle test provisions its own recommended bundle and chooses KJV through the UI.
class RealAppUITestCase: XCTestCase {
    override func setUp() { continueAfterFailure = false }

    var isPad: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    var usesReadingDomProbe: Bool { false }

    func launch(_ arguments: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments += ["-task6ResetCrashState", "-discrete_mode", "NO", "-show_calculator", "NO"]
        app.launchArguments += arguments
        if usesReadingDomProbe { app.launchArguments += ["-readingAccessibilityProbe"] }
        app.launch()
        return app
    }

    /// Any element type with this accessibility identifier (a Compose test tag surfaces on whichever element
    /// type the node maps to).
    func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: id).firstMatch
    }

    func shot(_ app: XCUIApplication, _ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a)
    }

    func attachTree(_ app: XCUIApplication, _ step: String) {
        let a = XCTAttachment(string: app.debugDescription); a.name = "tree-\(step)"; a.lifetime = .keepAlways; add(a)
    }

    /// The first download asks 'Do you want to proceed to download documents?' (the persecuted-country warning, same
    /// as Android). Taps the exact 'Yes' button (not 'Yes, do not ask again'); tolerates the dialog not appearing.
    func confirmDownloadIfAsked(_ app: XCUIApplication) {
        let yes = app.buttons.matching(NSPredicate(format: "label == 'Yes'")).firstMatch
        if yes.waitForExistence(timeout: 15) {
            shot(app, "download-confirmation")
            yes.tap()
        }
    }

    /// In first-download mode the Download Documents screen is gated by an 'OK' button that enables once a Bible
    /// install has finished (same as Android: the user presses OK). Waits for it to exist AND be enabled, then taps.
    func waitForEnabledOkAndTap(_ app: XCUIApplication, timeout: TimeInterval = 180) -> Bool {
        let ok = app.buttons.matching(NSPredicate(format: "label == 'OK'")).firstMatch
        let enabled = waitUntil(timeout: timeout) { ok.exists && ok.isEnabled }
        guard enabled else { return false }
        ok.tap()
        // The OK press can be lost while the screen recomposes (a download-error update was observed). Progress is the
        // OK button leaving or the real consent dialog appearing; allow exactly ONE recorded re-tap, never a loop.
        let yes = app.buttons.matching(NSPredicate(format: "label == 'Yes'")).firstMatch
        let progressed = { !ok.exists || yes.exists }
        if !waitUntil(timeout: 10, progressed) {
            shot(app, "ok-tap-lost-retapping-once")
            attachTree(app, "ok-tap-lost-retapping-once")
            if ok.exists && ok.isEnabled { ok.tap() }
            if !waitUntil(timeout: 15, progressed) {
                shot(app, "ok-tap-lost-twice")
                attachTree(app, "ok-tap-lost-twice")
                XCTFail("Download Documents OK produced no transition after one recorded re-tap")
                return false
            }
        }
        return true
    }

    /// Polls until `condition` holds or `timeout` elapses; returns the final result.
    func waitUntil(timeout: TimeInterval, _ condition: () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            usleep(200_000)   // each poll re-snapshots the accessibility tree; 0.2 s keeps the latency low without spinning
        }
        return condition()
    }

    /// One bounded scroll nudge (roughly 20% of the screen) that stays left of the DEBUG overlay; `up` reveals lower content.
    func nudgeList(_ app: XCUIApplication, up: Bool) {
        let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.4))
        let low = app.coordinate(withNormalizedOffset: CGVector(dx: 0.4, dy: 0.65))
        (up ? low : high).press(forDuration: 0.1, thenDragTo: up ? high : low)
        usleep(700_000)
    }

    /// Upward content drag (reveals lower rows) inside a bottom sheet's list. Only upward drags are provided on purpose:
    /// a downward drag that starts in the sheet's header band (drag handle and title/Close row) dismisses the sheet, and
    /// near the list top a downward drag from inside the list is also turned into a dismiss drag. Both were observed on
    /// iPhone and on iPad (a centered 640 pt modal whose list starts at y 744 of 1180). To restart from the top, close the
    /// sheet with its Close button and reopen it. The geometry is computed from the Close button so both the start and
    /// the end stay strictly below the header (at least 60 pt under Close's bottom edge) on every device.
    func nudgeSheetList(_ app: XCUIApplication) {
        let view = app.frame
        let close = app.buttons.matching(NSPredicate(format: "label == 'Close'")).firstMatch
        let listTop = close.exists ? close.frame.maxY + 60 : view.height * 0.62
        let span = max(view.maxY - listTop, 120)
        let startY = listTop + span * 0.85
        let endY = listTop + span * 0.35
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: startY / view.height))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: endY / view.height))
        start.press(forDuration: 0.1, thenDragTo: end)
        usleep(700_000)
    }

    /// Moves a lazily scrolled target fully inside the vertical band (fractions of the screen height), reversing when
    /// it was seen and then lost (overshoot), and requires an unchanged frame on consecutive reads before returning.
    /// Never relaxes hittability: false means the real target could not be brought to a settled, hittable position.
    func bringIntoBand(_ app: XCUIApplication, _ target: XCUIElement, band: ClosedRange<CGFloat>, maxSteps: Int = 60) -> Bool {
        let view = app.frame
        let minY = view.minY + view.height * band.lowerBound
        let maxY = view.minY + view.height * band.upperBound
        var up = true
        var seen = false
        var everSeen = false
        var unseenSteps = 0
        var previous = CGRect.null
        var stable = 0
        for _ in 0..<maxSteps {
            guard target.exists else {
                stable = 0; previous = .null
                unseenSteps += 1
                if seen { up.toggle(); seen = false }
                // Never found while scrolling one way: half the budget the other way before giving up.
                else if !everSeen && unseenSteps == maxSteps / 2 { up.toggle() }
                nudgeList(app, up: up)
                continue
            }
            everSeen = true
            seen = true
            let frame = target.frame
            let inside = frame.minY >= minY && frame.maxY <= maxY && frame.minX >= view.minX && frame.maxX <= view.maxX
            if inside && target.isHittable {
                stable = frame == previous ? stable + 1 : 0
                previous = frame
                if stable >= 2 { return true }
                usleep(500_000)
                continue
            }
            stable = 0; previous = .null
            // Deterministic: past the band bottom reveal lower content, above the band top reveal upper content.
            // Vertically inside but not hittable/horizontally off: wait for the list to settle instead of moving it.
            if frame.maxY > maxY { nudgeList(app, up: true) }
            else if frame.minY < minY { nudgeList(app, up: false) }
            else { usleep(500_000) }
        }
        return false
    }

    /// A target fully on screen, hittable and unchanged for three consecutive reads (for a last row that cannot reach a band).
    func waitForStableOnScreen(_ app: XCUIApplication, _ target: XCUIElement, timeout: TimeInterval = 10) -> Bool {
        let view = app.frame
        var previous = CGRect.null
        var stable = 0
        return waitUntil(timeout: timeout) {
            guard target.exists && target.isHittable else { stable = 0; previous = .null; return false }
            let frame = target.frame
            guard frame.minY >= view.minY && frame.maxY <= view.maxY && frame.minX >= view.minX && frame.maxX <= view.maxX else {
                stable = 0; previous = .null; return false
            }
            stable = frame == previous ? stable + 1 : 0
            previous = frame
            return stable >= 3
        }
    }

    /// John 3 is shown in a web view: the chapter-opening 'Nicodemus' phrase label exists (WebKit splits the text
    /// into phrase-level StaticTexts).
    func john3Shown(_ app: XCUIApplication, timeout: TimeInterval = 60) -> Bool {
        app.webViews.staticTexts.matching(NSPredicate(format: "label == 'Nicodemus'")).firstMatch
            .waitForExistence(timeout: timeout)
    }

    /// The distinct pane identifiers (`bible-webview-<windowId>`) among the WebView elements.
    func paneIds(_ app: XCUIApplication) -> [String] {
        let ids = app.webViews.matching(NSPredicate(format: "identifier BEGINSWITH 'bible-webview-'"))
            .allElementsBoundByIndex.map(\.identifier)
        return Array(Set(ids)).sorted()
    }

    /// What a real user does before the app goes away: press Home so the app saves the workspace (it persists the
    /// passage when it resigns active / enters the background, like Android's onPause), then wait for the background
    /// state and give the asynchronous save a moment (1 s; it was 3 s before #3949). XCTest terminates the app abruptly at the end of a test.
    func sendToBackground(_ app: XCUIApplication) {
        XCUIDevice.shared.press(.home)
        _ = waitUntil(timeout: 15) { app.state != .runningForeground }
        // The save (HostApp's lifecycle observer) runs in a UIKit background task and takes milliseconds; 1 s is margin.
        sleep(1)
    }

    /// Accept only the known verse-16 wording, tolerating NASB's captured cross-reference marker.
    func hasJohn316Text(_ labels: [String]) -> Bool {
        guard let start = labels.firstIndex(of: "16"),
              let end = labels[(start + 1)...].firstIndex(of: "17") else { return false }
        let verse = labels[(start + 1)..<end].joined(separator: " ")
        return verse.range(of: #"\bFor God\s+so\s+(?:A\s+)?loved\s+the world\b"#,
                           options: .regularExpression) != nil
    }

    func freshReading(scenario: String = "chooser") -> XCUIApplication {
        let app = launch(["-resetData", "-standardTestFixture", "-openRef", "John.3.16", "-featureScenario", scenario])
        let welcome = element(app, "welcome-screen")
        XCTAssertTrue(welcome.waitForExistence(timeout: 30), "Welcome not shown on a fresh install")
        shot(app, "welcome")
        let easy = element(app, "welcome-easy-start")
        if !easy.waitForExistence(timeout: 10) { attachTree(app, "welcome-no-easy-start") }
        XCTAssertTrue(easy.exists, "welcome-easy-start not exposed as an accessibility identifier")
        easy.tap()
        confirmDownloadIfAsked(app)
        let okTapped = waitForEnabledOkAndTap(app)
        if !okTapped { attachTree(app, "no-enabled-ok") }
        XCTAssertTrue(okTapped, "Download Documents OK button not enabled within 180 s (no Bible installed?)")

        // Opening Download again follows the real nonpersistent consent policy. Its modal hides the ready marker.
        if scenario == "download" { confirmDownloadIfAsked(app) }
        let ready = scenario == "chooser" ? "debug-open-chooser" : "debug-feature-ready"
        XCTAssertTrue(element(app, ready).waitForExistence(timeout: 60), "Normal reading initialization must finish before feature navigation")
        return app
    }

    func selectKJV(_ app: XCUIApplication) {
        let kjv = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'KJV '")).firstMatch
        // Easy start's OK enables once the FIRST Bible is installed; KJV can still be downloading, and the chooser
        // lists the installed documents as it opens (classic parity). Reopen it until KJV has been installed.
        let reopen = element(app, "debug-open-chooser")
        let deadline = Date().addingTimeInterval(240)
        var found = kjv.waitForExistence(timeout: 30)
        while !found && Date() < deadline && reopen.exists {
            app.buttons["Back"].firstMatch.tap()
            sleep(5)
            reopen.tap()
            found = kjv.waitForExistence(timeout: 15)
        }
        if !found { attachTree(app, "chooser-no-kjv") }
        XCTAssertTrue(kjv.exists, "KJV must be selected through the real document chooser")
        kjv.tap()
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 30))
    }

    func assertExactJohn316(_ app: XCUIApplication) {
        // WebKit splits verse text and cross-reference markers into separate StaticTexts.
        // Verify the known wording inside verse 16, not an unrestricted phrase elsewhere in the chapter.
        let texts = app.webViews.staticTexts
        let found = john3Shown(app)
        var labels: [String] = []
        let hasVerse = waitUntil(timeout: 60) {
            labels = (0..<min(texts.count, 600)).map { texts.element(boundBy: $0).label }
            return hasJohn316Text(labels)
        }
        let joined = labels.joined(separator: " ")
        if !hasVerse { attachTree(app, "no-john-3-16") }
        shot(app, "reading-john-3")
        XCTAssertTrue(found, "John 3 (Nicodemus) not rendered in the web view")
        XCTAssertTrue(hasVerse, "John 3:16 text not found in the web view's phrase labels: \(joined.prefix(300))")
        XCTAssertEqual(paneIds(app).count, 1, "a fresh install shows exactly one window, got \(paneIds(app))")
    }
}

final class AppUITests: RealAppUITestCase {
    /// Lives here, not in RealAppUITestCase: a test method of the open base class runs again in each of its subclasses.
    func testJohn316PhraseLabels() {
        let nasb = ["16", "\u{201C}For God", "so", "A", "loved", "the world", ", that He", "B", "gave", "17"]
        let kjv = ["16", "For", "God", "so", "loved", "the world", "17"]
        XCTAssertTrue(hasJohn316Text(nasb))
        XCTAssertTrue(hasJohn316Text(kjv))
        XCTAssertFalse(hasJohn316Text(["1", "Nicodemus", "2", "came to Jesus"]))
        XCTAssertFalse(hasJohn316Text(["17", "For God", "so", "A", "loved", "the world", "18"]))
        XCTAssertFalse(hasJohn316Text(["16", "For God", "did not send", "the Son", "17"]))
        XCTAssertFalse(hasJohn316Text(["16", "For God", "so", "hated", "the world", "17"]))
        XCTAssertFalse(hasJohn316Text(["16", "For God", "so", "B", "loved", "the world", "17"]))
        XCTAssertFalse(hasJohn316Text(["16", "For God", "so", "deeply", "loved", "the world", "17"]))
        XCTAssertFalse(hasJohn316Text(["16", "different text", "17", "For God so loved the world"]))
        XCTAssertFalse(hasJohn316Text(["16", "For God so loved the world"]))
    }

    func testFreshInstallEasyStartReadsJohn3() {
        let app = freshReading()
        selectKJV(app)
        assertExactJohn316(app)
        sendToBackground(app)
    }

    func testRelaunchReopensWorkspace() throws {
        // Self-contained on either device; no dependency on test ordering or another test's data.
        let fresh = freshReading()
        selectKJV(fresh)
        assertExactJohn316(fresh)
        sendToBackground(fresh)
        fresh.terminate()
        let app = launch([])
        XCTAssertTrue(element(app, "reading-host").waitForExistence(timeout: 60), "reading host not shown on relaunch")
        XCTAssertFalse(element(app, "welcome-screen").exists, "Welcome shown on relaunch")
        // The workspace and passage survive: John 3 again, in the single window.
        assertExactJohn316(app)
        XCTAssertEqual(paneIds(app).count, 1, "relaunch shows exactly one window, got \(paneIds(app))")
        app.terminate()
        let again = launch([])
        XCTAssertTrue(element(again, "reading-host").waitForExistence(timeout: 60), "reading host not shown on second relaunch")
        XCTAssertFalse(element(again, "welcome-screen").exists, "Welcome shown on second relaunch")
    }
}

/// On an iPhone whose sheet cannot show every book the chooser opens full screen (#4411). Tests that need the sheet
/// switch to it with the user's own option, which the app then remembers.
func useSheetForBookChooser(_ app: XCUIApplication) {
    func tagged(_ id: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: id).firstMatch }
    let full = tagged("gridKeyChooserFullScreen"), sheet = tagged("ab-quick-sheet")
    let deadline = Date().addingTimeInterval(15)
    while !full.exists && !sheet.exists && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
    guard full.exists else {
        XCTAssertTrue(sheet.exists, "the book chooser opened neither as a sheet nor full screen")
        return
    }
    // Compose's tagged container is a childless sibling in the accessibility tree, so the menu button is found by its
    // place: inside the chooser's frame, in the right half of its title bar (the reading toolbar's "Menu" is on the left).
    func menuButton() -> XCUIElement? {
        app.buttons.matching(NSPredicate(format: "label == 'Menu'")).allElementsBoundByIndex
            .first { full.frame.contains($0.frame) && $0.frame.midX > full.frame.midX }
    }
    let menuDeadline = Date().addingTimeInterval(10)
    while menuButton() == nil && Date() < menuDeadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
    guard let menu = menuButton() else { XCTFail("the full-screen book chooser has no options menu"); return }
    menu.tap()
    let option = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Full screen'")).firstMatch
    XCTAssertTrue(option.waitForExistence(timeout: 10), "the options menu has no 'Full screen' item")
    option.tap()
    // Callers look at the sheet at once (screenshots, the accessibility audit): let the full screen go first.
    let gone = Date().addingTimeInterval(10)
    while (full.exists || !sheet.exists) && Date() < gone { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
    XCTAssertTrue(sheet.exists, "the book chooser's sheet did not appear after turning 'Full screen' off")
    RunLoop.current.run(until: Date().addingTimeInterval(1))
}
