/*
 * Copyright (c) 2027 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.android.view.activity.installzip

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.nav.ports.AndroidDocumentInstallStarter
import net.bible.service.installzip.DocumentInstallService
import net.bible.sharedcore.nav.InstallZipResult
import net.bible.sharedui.app.ports.CompletingDocumentInstallStarter
import net.bible.sharedui.app.ports.DocumentInstallStarter
import net.bible.sharedui.app.ports.DocumentRef
import net.bible.sharedui.installzip.InstallUiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * An install that fails at once can add its job to the queue and remove it again before the main thread looks at the
 * queue. The install screen must close all the same. The real service and starter run here; the main thread is held
 * while the install runs, and the flow is wired as `InstallZipHost` wires it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class InstallZipFastFailureTest {
    private val context = ApplicationProvider.getApplicationContext<TestBibleApplication>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val services = mutableListOf<ServiceController<DocumentInstallService>>()

    @Before fun setUp() {
        DocumentInstallService.resetControllerForTest()
        val controller = DocumentInstallService.controller
        val run = controller.runOne
        controller.runOne = { id, source, deps, onPhase, decide ->
            run(id, source, deps, onPhase, decide).also { ended.incrementAndGet() }
        }
    }

    @After fun tearDown() {
        scope.cancel()
        services.forEach { it.destroy() }
        DocumentInstallService.resetControllerForTest()
    }

    /** How many jobs have run to their end. */
    private val ended = AtomicInteger()

    /** Starts the service as the system would, and holds the calling (main) thread until its jobs are gone. */
    private val runsWhileMainIsBusy = object : ContextWrapper(context) {
        private fun run(intent: Intent): ComponentName? {
            val expected = intent.clipData?.itemCount ?: 1
            val service = Robolectric.buildService(DocumentInstallService::class.java, intent).create()
            services += service
            service.get().onStartCommand(intent, 0, 1)
            val deadline = System.currentTimeMillis() + 30_000
            val jobs = DocumentInstallService.controller.jobs
            while (ended.get() < expected || jobs.value.isNotEmpty()) {
                check(System.currentTimeMillis() < deadline) { "the install did not end" }
                Thread.sleep(10)
            }
            return intent.component
        }
        override fun startService(service: Intent) = run(service)
        override fun startForegroundService(service: Intent) = run(service)
    }

    private fun assertTheScreenCloses(uris: List<String>, action: String) {
        val starter: DocumentInstallStarter = AndroidDocumentInstallStarter(runsWhileMainIsBusy)
        val results = mutableListOf<InstallZipResult>()
        val flow = InstallZipFlow(
            scope = scope,
            action = action,
            uris = uris.map(::DocumentRef),
            seams = InstallZipFlow.Seams(
                jobs = DocumentInstallService.controller.jobs,
                isStudyPadExport = { false },
                displayName = { null },
                formatsText = { "" },
                pickFile = { null },
                enqueue = { list, act -> starter.start(list, act) },
                resolveDecision = { _, _, _ -> },
                mapPhase = { InstallUiState.Progress(it.displayName, "", percent = null, indeterminate = true) },
                requestNotificationPermission = {},
                noFileManager = {},
                enqueueAndAwait = (starter as? CompletingDocumentInstallStarter)?.let { it::startAndAwait },
            ),
            onFinished = { results += it },
        )
        flow.start()
        val deadline = System.currentTimeMillis() + 10_000
        while (results.isEmpty() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(listOf(InstallZipResult.OK), results)
    }

    @Test fun aSharedFileThatFailsAtOnceClosesTheScreen() =
        assertTheScreenCloses(listOf("file:///no/such/file.zip"), Intent.ACTION_SEND)

    @Test fun severalFilesThatFailAtOnceCloseTheScreen() =
        assertTheScreenCloses(listOf("file:///no/such/a.zip", "file:///no/such/b.zip"), Intent.ACTION_SEND_MULTIPLE)
}
