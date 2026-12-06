import XCTest

/// #4285 on a real simulator: the StudyPad cursor line moves when it is tapped (the shared iOS host never re-sent
/// `set_config` after a cursor click). Opens the first-run example StudyPad "Salvation" through the drawer's
/// "Study pads" chooser. The cursor line only shows while an auto-assign label is on, so the test switches it on for
/// the StudyPad's label first. Screenshots `studypad-cursor-*` are the evidence.
final class StudyPadCursorUITests: RealAppUITestCase {
    private static var kjvEnsured = false
    override func setUp() {
        super.setUp()
        if !Self.kjvEnsured { ensureKJVInstalled(); Self.kjvEnsured = true }
    }

    private func drawerHome(_ app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == 'Menu'")).firstMatch
    }

    /// Bookmarks -> Manage Labels -> bolt of "Salvation" on -> back to reading, in the same app session.
    private func enableAutoAssignForSalvation(_ app: XCUIApplication) {
        let labels = app.buttons["Manage Labels"].firstMatch
        harnessRequire(labels.waitForExistence(timeout: 30), app, "Manage Labels button")
        labels.tap()
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Salvation'")).firstMatch
        harnessRequire(row.waitForExistence(timeout: 20), app, "Salvation label row")
        let rowFrame = row.frame
        let bolt = app.switches.matching(NSPredicate(format: "label == 'Auto-assign label to new bookmarks'"))
            .allElementsBoundByIndex.first { abs($0.frame.midY - rowFrame.midY) < rowFrame.height / 2 }
        harnessRequire(bolt != nil, app, "Salvation auto-assign switch")
        bolt?.tap()
        usleep(800_000)
        shot(app, "studypad-cursor-autoassign-on")
        for step in 1...2 {
            let back = app.buttons["Back"].firstMatch
            guard back.waitForExistence(timeout: 5) else { break }
            back.tap()
            sleep(3)
            shot(app, "studypad-cursor-after-back-\(step)")
        }
    }

    func testTappingTheCursorLineMovesIt() {
        let app = launch(["-standardTestFixture", "-resetDatabases", "-openDocument", "KJV", "-openRef", "John.3.16",
                          "-featureScenario", "bookmarks"])
        harnessRequire(waitUntil(timeout: 90) { self.dismissProvisioningReleaseNotice(app); return element(app, "debug-feature-ready").exists },
                       app, "bookmarks scenario ready")
        enableAutoAssignForSalvation(app)
        let menu = drawerHome(app)
        harnessRequire(waitUntil(timeout: 60) {
            self.dismissProvisioningReleaseNotice(app)
            return menu.exists && menu.isHittable
        }, app, "reading screen")
        menu.tap()
        let studyPads = app.buttons.matching(NSPredicate(format: "label == 'Study Pads'")).firstMatch
        harnessRequire(studyPads.waitForExistence(timeout: 15), app, "drawer Study Pads button")
        studyPads.tap()
        let salvation = harnessLabel(app, "Salvation")
        harnessRequire(salvation.waitForExistence(timeout: 20), app, "Salvation row in the StudyPad chooser")
        salvation.tap()
        sleep(4)
        // Cursor at the end: the dashed line below the last entry shows it, so scroll to the bottom first.
        for _ in 0..<4 { app.swipeUp(velocity: .fast) }
        sleep(1)
        shot(app, "studypad-cursor-1-before-at-end")
        // Add an entry while the cursor is at the end: the line must stay at the end (below the new entry).
        let plus = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'add' OR label CONTAINS[c] 'new'")).firstMatch
        attachTree(app, "studypad-cursor-at-end-tree")
        if plus.exists { plus.tap(); sleep(2); shot(app, "studypad-cursor-1b-after-plus") }
        for _ in 0..<10 { app.swipeDown(velocity: .fast) }
        sleep(1)
        shot(app, "studypad-cursor-2-top-before-tap")
        // The click area above "Isa 6:3" (a 10 pt strip between two entries, measured in the tree: y 706).
        let area = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 410, dy: 711))
        area.tap()
        sleep(2)
        shot(app, "studypad-cursor-3-after-tap")
        for _ in 0..<4 { app.swipeUp(velocity: .fast) }
        sleep(1)
        shot(app, "studypad-cursor-4-after-tap-bottom")
    }
}
