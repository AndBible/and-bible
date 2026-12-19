package net.bible.service.cloudsync

import net.bible.android.control.activity.ActivityKind
import net.bible.android.control.event.UserMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** #4031: one failing sync run shows at most one error, and a streak of failing runs does not pop a modal every time. */
class SyncErrorReporterTest {
    private val shown = mutableListOf<UserMessage.ErrorNotification>()
    private val reporter = SyncErrorReporter { shown += it }

    private fun failingRun(quietRepeats: Boolean = true) =
        reporter.beginRun(quietRepeats).apply { report("sync error", background = false); end() }

    @Test fun aRunShowsOnlyItsFirstErrorWithItsCauseWhenItEnds() {
        val first = IllegalStateException("first")
        val run = reporter.beginRun()
        run.report("sync error", background = false, cause = first)
        run.report("another", background = false, cause = IllegalStateException("second"))
        assertTrue(shown.isEmpty(), "Nothing is shown before the run ends")
        run.end()
        run.end()
        assertEquals(1, shown.size)
        val message = shown.single()
        assertEquals("sync error", message.text)
        assertSame(first, message.cause)
        assertEquals(ActivityKind.SYNC, message.kind)
        assertFalse(message.background)
        assertFalse(message.repeated)
    }

    @Test fun aSpecificMessageWinsOverAnEarlierGenericOne() {
        val run = reporter.beginRun()
        run.report("sync error", background = false)
        run.report("Update the app to fetch bookmarks", showReportButton = false, background = false)
        run.report("wrong password", showReportButton = false, background = false)
        run.end()
        assertEquals(listOf("Update the app to fetch bookmarks"), shown.map { it.text })
        assertFalse(shown.single().showReportButton)
    }

    @Test fun theNextQuietRunAfterAFailedRunIsMarkedRepeatedAndBackground() {
        failingRun()
        failingRun(quietRepeats = true)
        assertEquals(2, shown.size)
        assertTrue(shown[1].repeated)
        assertTrue(shown[1].background, "A repeated error is never a foreground dialog")
    }

    @Test fun anErrorConsumerStartingTheNextRunSeesTheClosedStreak() {
        val messages = mutableListOf<UserMessage.ErrorNotification>()
        lateinit var reentrant: SyncErrorReporter
        reentrant = SyncErrorReporter { message ->
            messages += message
            if (messages.size == 1) reentrant.beginRun().apply {
                report("second", background = false)
                end()
            }
        }
        reentrant.beginRun().apply { report("first", background = false); end() }
        assertEquals(listOf(false, true), messages.map { it.repeated })
    }

    @Test fun anInteractiveRunKeepsItsDialogEvenInAStreak() {
        failingRun()
        failingRun(quietRepeats = false)
        assertFalse(shown[1].repeated)
        assertFalse(shown[1].background)
    }

    @Test fun aCleanRunEndsTheStreak() {
        failingRun()
        reporter.beginRun().end()
        failingRun()
        assertFalse(shown.last().repeated)
        assertFalse(shown.last().background)
    }

    @Test fun aSilentFailureNeitherEndsNorStartsTheStreak() {
        reporter.beginRun().apply { noteSilentFailure(); end() }
        failingRun()
        assertFalse(shown.last().repeated, "A silent failure before must not make the first shown error quiet")
        reporter.beginRun().apply { noteSilentFailure(); end() }
        failingRun()
        assertTrue(shown.last().repeated, "A silent failure in between must not end the streak")
    }

    @Test fun aCancelledRunStillShowsItsErrorButLeavesTheStreak() {
        reporter.beginRun().apply { report("sync error", background = false); end(completed = false) }
        assertEquals(1, shown.size)
        failingRun()
        assertFalse(shown.last().repeated)
    }

    /**
     * #4294 review: [SyncErrorReporter.Run.reportAlso] (the refused-upload error) is throttled by its own counter and
     * leaves the streak alone: a different error in a later automatic pass is not demoted to a background toast.
     */
    @Test fun anAlsoReportedErrorDoesNotMakeTheNextDifferentErrorRepeated() {
        reporter.beginRun().apply { reportAlso("upload refused", background = false); end() }
        reporter.beginRun().apply { report("wrong password", showReportButton = false, background = false); end() }
        assertEquals(listOf("upload refused", "wrong password"), shown.map { it.text })
        assertFalse(shown.last().repeated, "the first real error after the refusal keeps its dialog")
        assertFalse(shown.last().background)
    }

    @Test fun anAlsoReportedErrorBesideARealOneStillContinuesTheStreakOfThatOne() {
        reporter.beginRun().apply { report("sync error", background = false); reportAlso("upload refused", background = false); end() }
        reporter.beginRun().apply { report("sync error", background = false); end() }
        assertTrue(shown.last().repeated)
    }

    /** A failed download of the same pass (a generic error first) does not hide the refusal. */
    @Test fun anAlsoReportedErrorIsNotHiddenByAnotherErrorOfTheRun() {
        val run = reporter.beginRun()
        run.report("generic", background = false)
        run.reportAlso("refused", background = false, cause = IllegalStateException("x"))
        run.end()
        assertEquals(listOf("generic", "refused"), shown.map { it.text })
        assertTrue(shown[1].showReportButton)
    }

    /** A pass whose only message is the refusal does not end the failing streak of an earlier error. */
    @Test fun aRunWithOnlyAnAlsoReportedErrorKeepsTheFailingStreak() {
        failingRun()
        reporter.beginRun().apply { reportAlso("upload refused", background = false); end() }
        failingRun()
        assertTrue(shown.last().repeated, "the same error after the refusal-only pass is still a repeat")
    }

    /** #4294 review: a notice (a held-back patch gap) is shown beside the run's error, not instead of it. */
    @Test fun aNoticeIsShownBesideTheRunsError() {
        val run = reporter.beginRun()
        run.notice("gap in bookmarks", background = false)
        run.report("sync error", background = false)
        run.end()
        assertEquals(listOf("sync error", "gap in bookmarks"), shown.map { it.text })
        assertFalse(shown[1].showReportButton)
    }

    /**
     * A notice is not a failure: it starts no failing streak, and a run with only a notice ends one like a clean run (a
     * gap can last for weeks; a new error after it must keep its dialog).
     */
    @Test fun aNoticeDoesNotCountAsAFailedRun() {
        reporter.beginRun().apply { notice("gap", background = false); end() }
        failingRun()
        assertFalse(shown.last().repeated, "the first real error after a notice-only run keeps its dialog")
        reporter.beginRun().apply { notice("gap", background = false); end() }
        failingRun()
        assertFalse(shown.last().repeated, "a notice-only run ends the streak")
    }

    /** The same notice in the next quiet run is recorded quietly; a new or changed one keeps its dialog. */
    @Test fun aRepeatedNoticeIsQuiet() {
        reporter.beginRun().apply { notice("gap", background = false); end() }
        reporter.beginRun().apply { notice("gap", background = false); notice("other gap", background = false); end() }
        assertEquals(listOf(false, true, false), shown.map { it.repeated })
        assertTrue(shown[1].background)
        reporter.beginRun(quietRepeats = false).apply { notice("gap", background = false); end() }
        assertFalse(shown.last().repeated, "the user asked for this run")
    }
}
