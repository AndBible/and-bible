import XCTest

/// Issue #4335: an iOS app on a Mac crashed when a Compose dialog closed while the mouse pointer hovered over it.
/// Compose removes the dialog layer's input view (a UIScrollView with a hover recognizer) inside its frame; UIKit then
/// cancels the active hover recognizer and calls back into Compose, re-entering Compose's frame dispatcher.
///
/// On an iPad simulator `hover()` gives the app a real pointer hover, so this reproduces the Mac case: first-run
/// Welcome -> "Download and start" -> the "Download documents?" question -> hover over "Download, don't ask again"
/// -> tap it. The app must still be running and must not ask again after a relaunch. iPad only.
final class PointerDialogDismissUITests: RealAppUITestCase {
    func testHoveredDownloadQuestionClosesWithoutCrashAndRemembersDontAskAgain() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("pointer hover needs an iPad") }
        let app = XCUIApplication()
        app.launchArguments = ["-resetData", "-task6ResetCrashState"]
        app.launch()
        let easy = element(app, "welcome-easy-start")
        XCTAssertTrue(easy.waitForExistence(timeout: 60), "Welcome has no 'Download and start'")
        easy.tap()

        let dontAsk = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Download, don'")).firstMatch
        XCTAssertTrue(dontAsk.waitForExistence(timeout: 30), "no 'Download, don't ask again' answer")
        shot(app, "download-question")
        dontAsk.hover()
        dontAsk.tap()

        sleep(3)
        XCTAssertEqual(app.state, .runningForeground, "the app died while the hovered dialog closed")
        XCTAssertFalse(dontAsk.exists, "the question did not close")
        shot(app, "after-dont-ask-again")

        // The choice is saved: a relaunch into the Download screen does not ask again.
        app.terminate()
        app.launchArguments = ["-task6ResetCrashState"]
        app.launch()
        let welcome = element(app, "welcome-easy-start")
        if welcome.waitForExistence(timeout: 60) {
            welcome.tap()
            XCTAssertFalse(dontAsk.waitForExistence(timeout: 10), "the download question came back after a relaunch")
        }
    }
}
