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

package net.bible.android.view.activity.page

import com.nhaarman.mockitokotlin2.any
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.never
import com.nhaarman.mockitokotlin2.verify
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.page.window.WindowControl
import net.bible.android.control.page.window.WindowRepository
import net.bible.service.common.CommonUtils
import net.bible.android.control.page.window.WindowView
import net.bible.sharedcore.settings.STRONGS_LAST_TAB_KIND_KEY
import net.bible.sharedcore.bibleview.BibleViewJsChannel
import net.bible.sharedcore.bibleview.JsHost
import net.bible.sharedlogic.knowledgegraph.KnowledgeGraph
import net.bible.sharedui.reading.bridge.ReadingBridge
import net.bible.sharedui.reading.bridge.ReadingNavigator
import net.bible.sharedui.reading.bridge.ReadingWindowSurface
import net.bible.sharedui.reading.session.BibleWindowSession
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The knowledge graph calls of [ReadingBridge], on a bare [BibleWindowSession] and a stand-in graph. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class ReadingBridgeKnowledgeGraphFamilyTest {
    private lateinit var repo: WindowRepository
    private lateinit var originalRepo: WindowRepository
    private lateinit var hostScope: CoroutineScope
    private lateinit var session: BibleWindowSession
    private lateinit var bridge: ReadingBridge
    private val evaluated = CopyOnWriteArrayList<String>()

    /** What [KnowledgeGraph.baseMap] of the stand-in does. */
    @Volatile private var baseMap: () -> String? = { null }

    @Before fun setUp() {
        val windowControl = WindowControl()
        repo = net.bible.test.testWindowRepository()
        windowControl.windowRepository = repo
        originalRepo = CommonUtils.windowControl.windowRepository
        CommonUtils.windowControl.windowRepository = repo
        repo.initializeAtEdge()
        hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val host = object : JsHost {
            override val isMainThread = true
            override val isAttached = true
            override val mainDispatcher = Dispatchers.Unconfined
            override fun post(block: () -> Unit) = block()
            override fun evaluate(js: String, callback: ((String) -> Unit)?) {
                evaluated += js
                callback?.invoke("null")
            }
        }
        val channel = BibleViewJsChannel(host) {}
        channel.markClientReady()
        session = BibleWindowSession(
            repo.activeWindow, channel, { hostScope }, mock<ReadingWindowSurface>(), mock<ReadingNavigator>(),
        )
        val graph = Mockito.mock(KnowledgeGraph::class.java) { call ->
            if (call.method.name == "baseMap") baseMap() else error("unexpected " + call.method.name)
        }
        bridge = ReadingBridge(session, knowledgeGraphProvider = { graph })
    }

    @After fun tearDown() {
        try {
            session.dispose()
            hostScope.cancel()
            DatabaseResetter.resetDatabase(repo.scope, hostScope)
        } finally {
            CommonUtils.windowControl.windowRepository = originalRepo
        }
    }

    /** The one answer to a call, once it has come. */
    private fun answer(): String {
        val deadline = System.currentTimeMillis() + 10_000
        while (evaluated.isEmpty() && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return evaluated.single()
    }

    @Test fun theTextIsAnsweredAsAStringThatCannotRunAsScript() {
        val text = "null);alert(1);// \"quoted\" 'single' \\ back\nline \u2028 \u2029 </script>"
        baseMap = { text }
        bridge.kgBaseMap(7)
        val js = answer()
        assertTrue(js, js.startsWith("bibleView.response(7, \"") && js.endsWith("\");"))
        assertFalse(js, js.any { it == '\n' || it == '\u2028' || it == '\u2029' })
        // The whole argument is one string literal, whose value is the text.
        val literal = js.removePrefix("bibleView.response(7, ").removeSuffix(");")
        assertEquals(text, Json.parseToJsonElement(literal).jsonPrimitive.content)
    }

    @Test fun noMapIsAnsweredNull() {
        bridge.kgBaseMap(8)
        assertEquals("bibleView.response(8, null);", answer())
    }

    @Test fun aFailureIsAnsweredNull() {
        baseMap = { throw IllegalStateException("broken") }
        bridge.kgBaseMap(9)
        assertEquals("bibleView.response(9, null);", answer())
    }

    @Test fun aDisposedSessionIsAnsweredNull() {
        baseMap = { "text" }
        session.dispose()
        bridge.kgBaseMap(10)
        assertEquals("bibleView.response(10, null);", answer())
    }

    @Test fun disposingBeforeTheReadStartsIsAnsweredNull() {
        baseMap = { "text" }
        bridge.kgBaseMap(11) // queued on the main looper, which has not run
        session.dispose()
        assertEquals("bibleView.response(11, null);", answer())
    }

    @Test fun disposingDuringTheReadIsAnsweredNull() {
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        baseMap = { reading.countDown(); release.await(10, TimeUnit.SECONDS); "text" }
        bridge.kgBaseMap(12)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        session.dispose()
        release.countDown()
        assertEquals("bibleView.response(12, null);", answer())
    }

    @Test fun theChosenKindOfTabIsStoredAndTheWindowsGetTheConfigWhenItChanges() {
        val view = mock<WindowView>()
        repo.activeWindow.bibleView = view
        val before = CommonUtils.settings.getString(STRONGS_LAST_TAB_KIND_KEY, null)
        fun choose(kind: String) {
            Mockito.clearInvocations(view)
            bridge.setStrongsLastTabKind(kind)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        try {
            CommonUtils.settings.setString(STRONGS_LAST_TAB_KIND_KEY, null)
            choose("entity")
            verify(view, never()).updateTextDisplaySettings(any())
            choose("dictionary")
            assertEquals("dictionary", CommonUtils.settings.getString(STRONGS_LAST_TAB_KIND_KEY, null))
            verify(view).updateTextDisplaySettings(any())
            choose("something else")
            assertEquals("dictionary", CommonUtils.settings.getString(STRONGS_LAST_TAB_KIND_KEY, null))
            verify(view, never()).updateTextDisplaySettings(any())
            choose("entity")
            assertEquals("entity", CommonUtils.settings.getString(STRONGS_LAST_TAB_KIND_KEY, null))
            verify(view).updateTextDisplaySettings(any())
        } finally {
            CommonUtils.settings.setString(STRONGS_LAST_TAB_KIND_KEY, before)
            repo.activeWindow.bibleView = null
        }
    }
}
