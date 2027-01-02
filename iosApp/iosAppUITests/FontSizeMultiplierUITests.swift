import XCTest

final class FontSizeMultiplierUITests: RealAppUITestCase {
    override var usesReadingDomProbe: Bool { true }

    /// A first launch can cover the reading view with the release notice.
    private func requireReading(_ app: XCUIApplication) {
        let host = element(app, "reading-host")
        _ = waitUntil(timeout: 90) {
            self.dismissProvisioningReleaseNotice(app)
            return host.exists
        }
        harnessRequire(host.exists, app, "Reading host")
    }

    func testApplicationFontMultiplierUpdatesOpenReading() {
        ensureKJVInstalled()
        let app = launch(["-standardTestFixture", "-resetDatabases", "-openDocument", "KJV", "-openRef", "John.3.16"])
        defer { app.terminate() }
        requireReading(app)
        let before = settledDomVerse16(app, "multiplier-before")
        harnessRequire(before.count == 4, app, "John 3:16 DOM baseline")
        shot(app, "multiplier-before")

        let menu = app.buttons["Menu"].firstMatch
        harnessRequire(menu.waitForExistence(timeout: 15), app, "Reading menu")
        menu.tap()
        let preferences = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Application preferences")).firstMatch
        for _ in 0..<6 where !preferences.exists { app.swipeUp(); usleep(1_200_000) }
        harnessRequire(preferences.exists, app, "Application preferences drawer row")
        _ = waitUntil(timeout: 4) { preferences.isHittable }
        for _ in 0..<8 where !preferences.isHittable { app.swipeUp(); usleep(1_200_000) }
        harnessRequire(preferences.isHittable, app, "Application preferences drawer row is hittable")
        var last = CGRect.null
        _ = waitUntil(timeout: 5) { let frame = preferences.frame; defer { last = frame }; return frame == last }
        preferences.tap()
        harnessRequire(waitForSettingsRoot(app), app, "Application preferences screen")

        _ = revealSettingsRow(app, "font_size_multiplier")
        // Compose exposes the slider as a sibling of the tagged row, with a numeric value, not an XCUI slider.
        let slider = app.descendants(matching: .other).matching(NSPredicate(format: "value MATCHES '[0-9]+(\\.[0-9]+)?'")).firstMatch
        harnessRequire(slider.waitForExistence(timeout: 10), app, "Font multiplier slider")
        let initial = (slider.value as? Double) ?? (slider.value as? String).flatMap(Double.init)
        harnessRequire(initial == 100, app, "Font multiplier starts at 100")
        let width = slider.frame.width
        harnessRequire(width > 48, app, "Font multiplier slider has usable width")
        func offset(_ value: Double) -> CGFloat {
            CGFloat((24 + (value - 10) / 490 * (Double(width) - 48)) / Double(width))
        }
        let start = slider.coordinate(withNormalizedOffset: CGVector(dx: offset(100), dy: 0.5))
        let end = slider.coordinate(withNormalizedOffset: CGVector(dx: offset(150), dy: 0.5))
        let action = Date().timeIntervalSince1970
        start.press(forDuration: 0.2, thenDragTo: end)
        let changed = waitUntil(timeout: 10) {
            let value = (slider.value as? Double) ?? (slider.value as? String).flatMap(Double.init)
            return value.map { $0 >= 135 && $0 <= 165 } ?? false
        }
        harnessRequire(changed, app, "Font multiplier slider reached approximately 150")
        let back = app.buttons["Back"].firstMatch
        harnessRequire(back.waitForExistence(timeout: 10), app, "Settings Back button")
        back.tap()
        harnessRequire(element(app, "reading-host").waitForExistence(timeout: 30), app, "Return to reading")
        let after = settledDomVerse16(app, "multiplier-after", after: action) { words in
            before.count == 4 && zip(before, words).allSatisfy { $1.width > $0.width * 1.2 }
        }
        XCTAssertEqual(after.count, 4, "All four tracked words must grow without relaunch")
        shot(app, "multiplier-after")
    }

    /// #4458: WebKit on iPhone enlarges the text of a page in landscape unless the page forbids it. The words of a verse
    /// are as wide and as tall on a phone on its side as upright. Only an iPhone can fail this: an iPad does not enlarge.
    func testTurningTheDeviceKeepsTheTextSize() {
        let device = XCUIDevice.shared
        addTeardownBlock { device.orientation = .portrait }
        device.orientation = .portrait
        ensureKJVInstalled()
        let app = launch(["-standardTestFixture", "-resetDatabases", "-openDocument", "KJV", "-openRef", "John.3.16"])
        defer { app.terminate() }
        requireReading(app)
        func measure(_ step: String) -> [DomWordMetrics] {
            let action = Date().timeIntervalSince1970
            let words = settledDomVerse16(app, step, after: action)
            NSLog("%@", "TEXT-SIZE \(step): " + words.map { "\($0.width)x\($0.height)" }.joined(separator: " "))
            // The whole screen; `app.screenshot()` cuts a landscape iPhone to the portrait width.
            let picture = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            picture.name = step
            picture.lifetime = .keepAlways
            add(picture)
            return words
        }
        let portrait = measure("text-size-portrait")
        harnessRequire(portrait.count == 4, app, "John 3:16 DOM baseline")
        device.orientation = .landscapeLeft
        _ = waitUntil(timeout: 4) { false }
        let pane = element(app, "reading-host").frame
        harnessRequire(pane.width > pane.height, app, "The app turned to landscape")
        let landscape = measure("text-size-landscape")
        harnessRequire(landscape.count == 4, app, "John 3:16 DOM geometry in landscape")
        for (upright, turned) in zip(portrait, landscape) {
            XCTAssertEqual(turned.width, upright.width, accuracy: 0.5, "a word got another width in landscape")
            XCTAssertEqual(turned.height, upright.height, accuracy: 0.5, "a word got another height in landscape")
        }
    }
}
