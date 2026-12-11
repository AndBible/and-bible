import XCTest

/// Store screenshot capture (issue #4021, `scripts/store-shots/ios-capture.sh`). Not part of the smoke or full suites'
/// assertions: it only runs when a plan file exists, written by the capture script into `tmp/store-shots/plan.json` of
/// the synced tree. The app data (demo databases and Sword modules) was seeded into the simulator's app container by
/// `scripts/store-shots/ios-seed.sh` before this test runs, so the app starts on the demo workspaces.
///
/// For every shot of the plan: launch, switch to the shot's workspace through the production Workspaces sheet, perform
/// the shot's action, and attach a full-screen screenshot named `store-<shot id>`; the capture script exports those
/// attachments as raws. A shot whose setup fails is attached as `store-FAILED-<shot id>` with its AX tree, and the test
/// fails at the end, so a partial set is never mistaken for a complete one.
final class StoreScreenshotsUITests: RealAppUITestCase {
    private struct Plan: Decodable {
        let lang: String
        /// The app's own texts in the capture language, from its string resources (`storeshots.ui_text`).
        let ui_text: [String: String]
        let shots: [PlanShot]
    }

    private struct PlanShot: Decodable {
        let id: String
        let workspace: String
        let action: String
        let action_arg: String?
        let night: Bool
        /// Bookmark actions only (resolved from content.yaml by `storeshots plan`): verse to tap, the note's first
        /// characters, the bookmark's primary label name.
        let verse: Int?
        let note_prefix: String?
        let label: String?
        /// The workspace's first window key (KJV numbering) for `verseOffset`.
        let key_chapter: Int?
        let key_verse: Int?
    }

    /// `<repo>/tmp/store-shots/plan.json`, found from this source file's path (the simulator runner reads host paths).
    private static var planURL: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("tmp/store-shots/plan.json")
    }

    /// Anchor texts of the loaded plan; `ui("close")` is what the app shows for its Close button in this language.
    private var uiText: [String: String] = [:]
    private func ui(_ anchor: String) -> String { uiText[anchor] ?? "<missing ui_text \(anchor)>" }

    private func loadPlan() throws -> Plan {
        guard let data = try? Data(contentsOf: Self.planURL) else {
            throw XCTSkip("No store screenshot plan at \(Self.planURL.path) (only scripts/store-shots/ios-capture.sh runs this)")
        }
        let plan = try JSONDecoder().decode(Plan.self, from: data)
        uiText = plan.ui_text
        return plan
    }

    private func label(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", text)).firstMatch
    }

    private func launchStore(_ lang: String) -> XCUIApplication {
        let locale = lang.replacingOccurrences(of: "-", with: "_")
        // iOS resolves a bare zh-CN / zh-TW to the traditional bundle: name the script.
        let appleLang = ["zh-CN": "zh-Hans", "zh-TW": "zh-Hant"][lang] ?? lang
        return launch(["-AppleLanguages", "(\(appleLang))", "-AppleLocale", locale, "-locale_pref", appleLang,
                       "-UIAnimationDragCoefficient", "1"])
    }

    func testCaptureStoreShots() throws {
        let plan = try loadPlan()
        var failed: [String] = []
        for shot in plan.shots {
            if !capture(shot, lang: plan.lang) { failed.append(shot.id) }
        }
        XCTAssertTrue(failed.isEmpty, "Store shots failed: \(failed.joined(separator: ", "))")
    }

    private func fail(_ app: XCUIApplication, _ shot: PlanShot, _ why: String) -> Bool {
        attachTree(app, "store-FAILED-\(shot.id)")
        self.shot(app, "store-FAILED-\(shot.id)")
        let note = XCTAttachment(string: why); note.name = "store-FAILED-\(shot.id)-reason"; note.lifetime = .keepAlways
        add(note)
        app.terminate()
        return false
    }

    private func capture(_ shot: PlanShot, lang: String) -> Bool {
        // iPad shots are landscape (target ios-ipad-13 is 2752x2064): split windows sit side by side.
        if isPad { XCUIDevice.shared.orientation = .landscapeLeft }
        let app = launchStore(lang)
        guard element(app, "reading-host").waitForExistence(timeout: 120) else {
            return fail(app, shot, "reading host did not appear")
        }
        guard switchWorkspace(app, shot.workspace) else { return fail(app, shot, "workspace \(shot.workspace)") }
        settle()
        guard perform(app, shot) else { return fail(app, shot, "action \(shot.action)") }
        settle()
        let image = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        image.name = "store-\(shot.id)"
        image.lifetime = .keepAlways
        add(image)
        attachTree(app, "store-\(shot.id)")
        sendToBackground(app)
        app.terminate()
        return true
    }

    /// The Workspaces sheet's label of the active workspace: the app's "%s (current)" format filled with the name.
    private func currentLabel(_ name: String) -> String {
        ui("workspace_current").replacingOccurrences(of: "%1$s", with: name).replacingOccurrences(of: "%s", with: name)
    }

    /// What follows the name in `currentLabel` (for "ends with" matches).
    private func currentSuffix() -> String {
        let f = ui("workspace_current")
        guard let r = f.range(of: "%s") ?? f.range(of: "%1$s") else { return f }
        return String(f[r.upperBound...])
    }

    /// Fonts, WebView layout and image decoding finish within a few seconds; there is no reliable "idle" signal.
    private func settle() { sleep(4) }

    /// Reading toolbar overflow "More options" -> "Workspaces…" -> the named row ("<name> (current)" when active).
    private func switchWorkspace(_ app: XCUIApplication, _ name: String) -> Bool {
        let more = label(app, ui("more_options"))
        guard more.waitForExistence(timeout: 30), more.isHittable else { return false }
        more.tap()
        let entry = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", ui("workspaces_entry"))).firstMatch
        guard entry.waitForExistence(timeout: 20) else { return false }
        entry.tap()
        let current = app.buttons.matching(NSPredicate(format: "label == %@", currentLabel(name))).firstMatch
        let row = app.buttons.matching(NSPredicate(format: "label == %@", name)).firstMatch
        guard waitUntil(timeout: 20, { current.exists || row.exists }) else { return false }
        attachTree(app, "workspaces-sheet")
        if row.exists && row.isHittable {
            row.tap()
        } else {
            let close = label(app, ui("close"))
            guard close.exists else { return false }
            close.tap()
        }
        // The sheet's own title disappears; a workspace's name can also appear in the content (a StudyPad title).
        let sheetTitle = app.staticTexts.matching(NSPredicate(format: "label == %@", ui("workspaces_entry"))).firstMatch
        return waitUntil(timeout: 20) { !sheetTitle.exists && !current.exists }
    }

    /// Taps the verse number of `verse` in the reading WebView (a StaticText whose label is exactly the number,
    /// below the toolbar and on screen) and waits for the verse's bookmark popup ("Bookmark" action).
    private func openVerseMenu(_ app: XCUIApplication, _ verse: Int) -> Bool {
        let toolbarBottom = label(app, ui("more_options")).frame.maxY
        let screen = app.frame
        let numbers = app.webViews.staticTexts.matching(NSPredicate(format: "label == %@", String(verse)))
        guard waitUntil(timeout: 20, { numbers.count > 0 }) else { return false }
        for number in numbers.allElementsBoundByIndex {
            let f = number.frame
            if f.minY > toolbarBottom && f.maxY < screen.maxY - 40 && f.width > 0 {
                app.coordinate(withNormalizedOffset: .zero)
                    .withOffset(CGVector(dx: f.maxX + 12, dy: f.midY)).tap()
                return label(app, ui("bookmark_popup")).waitForExistence(timeout: 15)
            }
        }
        return false
    }

    /// How far the language's Bible numbers verses from the KJV numbering of content.yaml: the toolbar shows the
    /// reference of the workspace's key (Schlachter shows Jeremiah 9:22 for KJV 9:23: offset -1).
    private func verseOffset(_ app: XCUIApplication, _ shot: PlanShot) -> Int {
        guard let chapter = shot.key_chapter, let verse = shot.key_verse,
              let regex = try? NSRegularExpression(pattern: "(\\d+):(\\d+)$") else { return 0 }
        let titles = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", ".*[0-9]+:[0-9]+"))
        for title in titles.allElementsBoundByIndex {
            let text = title.label
            let range = NSRange(text.startIndex..., in: text)
            if let m = regex.firstMatch(in: text, range: range),
               let c = Range(m.range(at: 1), in: text).flatMap({ Int(text[$0]) }), c == chapter,
               let v = Range(m.range(at: 2), in: text).flatMap({ Int(text[$0]) }) {
                return v - verse
            }
        }
        return 0
    }

    private func element(_ app: XCUIApplication, beginningWith prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    private func perform(_ app: XCUIApplication, _ shot: PlanShot) -> Bool {
        switch shot.action {
        case "none":
            return true
        case "verse_menu":
            return openVerseMenu(app, (shot.verse ?? 1) + verseOffset(app, shot))
        case "note":
            guard openVerseMenu(app, (shot.verse ?? 1) + verseOffset(app, shot)), let prefix = shot.note_prefix else { return false }
            // The card's note line opens the note view; tap its first line (the element can span the label chips).
            let note = app.webViews.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", prefix)).firstMatch
            guard note.waitForExistence(timeout: 15) else { return false }
            let f = note.frame
            app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: f.minX + 20, dy: f.minY + 8)).tap()
            return true
        case "label_dialog":
            guard openVerseMenu(app, (shot.verse ?? 1) + verseOffset(app, shot)), let name = shot.label else { return false }
            // The chip's text is exactly the label name; a note can contain the name inside a longer sentence
            // (Finnish "Jumalan luonne" in "Jumalan luonnetta"), so look for the exact label first.
            let exact = app.webViews.staticTexts.matching(NSPredicate(format: "label == %@", name)).firstMatch
            let chip = exact.waitForExistence(timeout: 8) ? exact
                : app.webViews.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", name)).firstMatch
            guard chip.waitForExistence(timeout: 15) else { return false }
            chip.tap()
            let edit = element(app, beginningWith: String(ui("edit_labels").dropLast(1)))
            guard edit.waitForExistence(timeout: 15) else { return false }
            edit.tap()
            return waitUntil(timeout: 15) { self.label(app, self.ui("assign_labels_title")).exists }
        case "workspaces":
            label(app, ui("more_options")).tap()
            let entry = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", ui("workspaces_entry"))).firstMatch
            guard entry.waitForExistence(timeout: 20) else { return false }
            entry.tap()
            return app.buttons.matching(NSPredicate(format: "label ENDSWITH %@", currentSuffix())).firstMatch
                .waitForExistence(timeout: 20)
        case "book_chooser":
            // The toolbar's reference title ("Psalms 89:14") opens the book chooser sheet.
            let title = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", ".*[0-9]+:[0-9]+")).firstMatch
            guard title.waitForExistence(timeout: 20) else { return false }
            title.tap()
            return waitUntil(timeout: 20) { self.element(app, beginningWith: self.ui("choose_book")).exists }
        case "search":
            let find = app.buttons.matching(NSPredicate(format: "label == %@", ui("find"))).firstMatch
            guard find.waitForExistence(timeout: 20) else { return false }
            find.tap()
            // The search field shows "Find" as its placeholder; it is not exposed as a TextField. Since #4089 it keeps
            // focus under the first search's index prompt, so the keyboard covers the prompt: type and submit the
            // query first (Return releases the field), then accept the index; the search runs when the build ends.
            let field = app.textFields.firstMatch.exists ? app.textFields.firstMatch : label(app, ui("find"))
            guard field.waitForExistence(timeout: 20) else { return false }
            field.tap()
            sleep(1)
            app.typeText((shot.action_arg ?? "love") + "\n")
            let create = label(app, ui("create_index"))
            if create.waitForExistence(timeout: 10) {
                create.tap()
                sleep(2)
                // XCUITest can compute the Compose sheet button's hit point as {-1, -1} and miss; tap the frame centre.
                if create.exists {
                    let hide = app.buttons.matching(identifier: "Hide keyboard").firstMatch  // system identifier, not translated
                    if hide.exists { hide.tap(); sleep(1) }
                    create.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
                    sleep(2)
                }
                if create.exists {
                    attachTree(app, "search-create-not-dismissed")
                    return false
                }
            }
            // While the index is built a progress sheet shows "Creating index..."; the search runs when it finishes.
            // The title is "<before>%s<after>"; a one-character <before> (Chinese) alone also matches verse text.
            let after = ui("creating_index_after")
            let indexing = app.staticTexts.matching(after.isEmpty
                ? NSPredicate(format: "label BEGINSWITH %@", ui("creating_index"))
                : NSPredicate(format: "label BEGINSWITH %@ AND label ENDSWITH %@", ui("creating_index"), after)).firstMatch
            sleep(2)
            _ = waitUntil(timeout: 300) { !indexing.exists }
            sleep(8)
            return !indexing.exists
        default:
            attachTree(app, "action-\(shot.action)-unsupported")
            return false
        }
    }
}
