/*
 * Copyright (c) 2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
 *
 * This file is part of AndBible: Bible Study (http://github.com/AndBible/and-bible).
 *
 * AndBible is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software Foundation,
 * either version 3 of the License, or (at your option) any later version.
 *
 * AndBible is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndBible.
 * If not, see http://www.gnu.org/licenses/.
 */
package net.bible.android.view.activity.base

import net.bible.android.AppDialogControllerResetRule
import android.os.Looper
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.discrete.CalculatorComposeActivity
import net.bible.sharedcore.ai.AgentPermissionChoice
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import org.junit.After
import org.junit.Rule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Task 7: `Dialogs` is a shim over the app-wide `AppDialogController` / `AgentPermissionController`,
 * not a builder of platform `AlertDialog`s. (Task 8 used to add `Hourglass`'s own tests here too;
 * Task 30 Step 1 deleted `Hourglass` -- its guarantees are now proven at its former call sites,
 * `ErrorReportControlTest.aCancelledReportBugLeavesNoOrphanedProgress`, and generically at the
 * controller level by `AppDialogControllerTest`.)
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class DialogsShimTest {
    private val controllers = mutableListOf<ActivityController<*>>()
    private val dialogs: AppDialogController get() = KoinJavaComponent.get(AppDialogController::class.java)
    @get:Rule val dialogReset = AppDialogControllerResetRule()

    @After
    fun tearDown() {
        // Every built Activity is stopped so CurrentActivityHolder is empty again for the next
        // test -- ActivityBase.onStop is what calls CurrentActivityHolder.deactivate.
        controllers.forEach { runCatching { it.pause().stop().destroy() } }
        controllers.clear()
        dialogs.cancelAll()
    }

    private fun activity() =
        Robolectric.buildActivity(CalculatorComposeActivity::class.java).also { controllers += it }.setup().get()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /**
     * `CurrentActivityHolder` (`app/src/main/java/net/bible/android/view/activity/base/CurrentActivityHolder.kt`)
     * is process-global with no public reset, and `tearDown()`'s pause/stop/destroy only unregisters
     * ACTIVITIES THIS TEST BUILT. In the full `:app` unit suite (one JVM) an earlier test class can
     * leave an Activity registered, so `withNoActivityAMessageBecomesAToast`'s assumption that the
     * holder starts empty does not hold — it did in isolation only by luck. Same reflection-based
     * save/clear/restore idiom as `CurrentPageManagerNoActivityTest.holderActivities()`, so this test
     * establishes and restores its own precondition instead of relying on suite ordering.
     */
    @Suppress("UNCHECKED_CAST")
    private fun holderActivities(): ArrayList<ActivityBase> =
        CurrentActivityHolder::class.java.getDeclaredField("activities").apply { isAccessible = true }
            .get(CurrentActivityHolder) as ArrayList<ActivityBase>

    @Test
    fun showErrorMsgPostsANonCancellableMessageWithReport() {
        activity()
        Dialogs.showErrorMsg("boom <b>x</b>", RuntimeException("e"))
        idle()
        val head = dialogs.pending.value!!.request as AppDialogRequest.Message
        assertEquals("boom <b>x</b>", head.message)
        assertFalse(head.cancellable)
        assertNotNull(head.neutralText)
    }

    @Test
    fun showErrorMsgWithAnExceptionOffersReportError() {
        activity()
        Dialogs.showErrorMsg("Test error 1 of 2", RuntimeException("E4 test exception"))
        Dialogs.showErrorMsg("Test error 2 of 2", RuntimeException("E4 test exception"))
        idle()
        val reportText = androidx.test.core.app.ApplicationProvider.getApplicationContext<TestBibleApplication>()
            .getString(net.bible.android.activity.R.string.report_error)
        val first = dialogs.pending.value!!
        val head = first.request as AppDialogRequest.Message
        assertEquals("Test error 1 of 2", head.message)
        assertEquals(reportText, head.neutralText)
        assertFalse(head.cancellable)
        // Queue: the second error waits behind the first and only shows once the first is answered.
        dialogs.respond(first.id, AppDialogResult.Ok)
        idle()
        assertEquals("Test error 2 of 2", (dialogs.pending.value!!.request as AppDialogRequest.Message).message)
    }

    @Test
    fun anErrorThatIsStillUnansweredIsNotQueuedAgain() {
        activity()
        repeat(2) { Dialogs.showErrorMsg("same", RuntimeException("$it")) }
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Ok)
        assertNull(dialogs.pending.value)
        Dialogs.showErrorMsg("same", RuntimeException("later"))
        assertNotNull("answered, so it is told again", dialogs.pending.value)
    }

    @Test
    fun everyOkayCallbackKeepsItsOwnMessage() {
        activity()
        var calls = 0
        repeat(2) { Dialogs.showErrorMsg("same") { calls++ } }
        repeat(2) { dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Ok) }
        idle()
        assertEquals(2, calls)
    }

    @Test
    fun okayCallbackRunsOnceOnOk() {
        activity()
        var calls = 0
        Dialogs.showErrorMsg("msg") { calls++ }
        idle()
        val id = dialogs.pending.value!!.id
        dialogs.respond(id, AppDialogResult.Ok)
        dialogs.respond(id, AppDialogResult.Ok)
        idle()
        assertEquals(1, calls)
    }

    @Test
    fun withNoActivityAMessageBecomesAToast() {
        // Own precondition, not suite-order luck: clear CurrentActivityHolder (an earlier test class
        // in the full suite can leave an Activity registered) and prove it's empty before calling
        // showErrorMsg, so a future pollution fails here with a clear message, not a mystery `null`
        // deep inside the Toast assertion.
        val savedActivities = ArrayList(holderActivities())
        holderActivities().clear()
        try {
            assertNull(CurrentActivityHolder.currentActivity)
            Dialogs.showErrorMsg("x")
            idle()
            assertEquals("x", ShadowToast.getTextOfLatestToast())
            assertNull(dialogs.pending.value)
        } finally {
            holderActivities().addAll(savedActivities)
        }
    }

    @Test
    fun aMessageFromABackgroundThreadIsQueuedAndItsCallbackRunsOnMain() {
        activity()
        var callbackThread: Thread? = null
        Thread { Dialogs.showErrorMsg("bg") { callbackThread = Thread.currentThread() } }.apply { start(); join() }
        idle()
        val id = dialogs.pending.value!!.id
        Thread { dialogs.respond(id, AppDialogResult.Ok) }.apply { start(); join() }
        idle()
        assertEquals(Looper.getMainLooper().thread, callbackThread)
    }

    @Test
    fun simpleQuestionIsTrueOnlyOnOk() = runTest {
        val activity = activity()
        val ok = async { Dialogs.simpleQuestion(activity, "message") }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Ok)
        assertEquals(true, ok.await())

        val cancelled = async { Dialogs.simpleQuestion(activity, "message2") }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel)
        assertEquals(false, cancelled.await())
    }

    @Test
    fun simpleQuestionHasNoDefaultLeadAndCarriesVerbDetailAndRole() = runTest {
        val activity = activity()
        val plain = async { Dialogs.simpleQuestion(activity, "Send the file?") }
        yield()
        val bare = dialogs.pending.value!!.request as AppDialogRequest.Confirm
        assertNull("never an \"Are you sure?\" lead", bare.title)
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel)
        plain.await()

        val verb = async {
            Dialogs.simpleQuestion(activity, title = "Delete the file?", confirmText = "Delete", detail = "No undo.", destructive = true)
        }
        yield()
        val req = dialogs.pending.value!!.request as AppDialogRequest.Confirm
        assertEquals("Delete the file?", req.title)
        assertEquals("Delete", req.confirmText)
        assertEquals("No undo.", req.detail)
        assertTrue(req.destructive)
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Ok)
        assertEquals(true, verb.await())
    }

    @Test
    fun showMsg2MapsEveryButton() = runTest {
        val activity = activity()

        val ok = async { Dialogs.showMsg2(activity, "msg", isCancelable = true, showReport = true) }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Ok)
        assertEquals(Dialogs.Result.OK, ok.await())

        val cancel = async { Dialogs.showMsg2(activity, "msg", isCancelable = true, showReport = true) }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel)
        assertEquals(Dialogs.Result.CANCEL, cancel.await())

        val neutral = async { Dialogs.showMsg2(activity, "msg", isCancelable = true, showReport = true) }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Neutral)
        assertEquals(Dialogs.Result.REPORT, neutral.await())
    }

    @Test
    fun multiselectReturnsTheChosenItemsInOrder() = runTest {
        val activity = activity()
        val items = listOf("a", "b", "c")
        val chosen = async { Dialogs.multiselect(activity, "title", items) }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.SelectedMany(listOf("2", "0")))
        // Order follows `items`, not the order the ids came back in.
        assertEquals(listOf("a", "c"), chosen.await())
    }

    @Test
    fun multiselectCancelIsEmpty() = runTest {
        val activity = activity()
        val items = listOf("a", "b", "c")
        val chosen = async { Dialogs.multiselect(activity, "title", items) }
        yield()
        dialogs.respond(dialogs.pending.value!!.id, AppDialogResult.Cancel)
        assertEquals(emptyList<String>(), chosen.await())
    }

    @Test
    fun agentPermissionDialogAlwaysUsesTheController() = runTest {
        val activity = activity()
        val permissions = KoinJavaComponent.get<net.bible.sharedcore.ai.AgentPermissionController>(
            net.bible.sharedcore.ai.AgentPermissionController::class.java,
        )
        val result = async { Dialogs.agentPermissionDialog(activity, "Tool", "Description") }
        yield()
        assertNotNull(permissions.pending.value)
        permissions.respond(AgentPermissionChoice.ALLOW)
        assertEquals(Dialogs.AgentPermissionResult.ALLOW, result.await())
    }
}
