/*
 * Copyright (c) 2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.android.control.backup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.platform.AndroidAppEnvironment
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.files.DeliveryResult
import net.bible.sharedcore.platform.files.PickedSource
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import okio.Buffer
import okio.ForwardingSink
import okio.IOException
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** #4465: a copy of the app that does not fit must not stay and keep the storage full. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class BackupLeftoverTest {
    private val dispatcher = StandardTestDispatcher()
    private val dialogs = AppDialogController()
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var isolated: org.koin.core.KoinApplication
    private lateinit var backup: BackupControl
    private lateinit var apk: File

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        apk = File(context.cacheDir, "source.apk").apply { writeBytes(ByteArray(100_000) { 7 }) }
        val environment = object : AppEnvironment by AndroidAppEnvironment(context) {
            override val apkPath: String get() = apk.path
        }
        isolated = koinApplication {
            androidContext(context)
            modules(
                net.bible.android.control.buildCoreModule(),
                module { single { dialogs }; single<AppEnvironment> { environment } },
            )
        }
        backup = isolated.koin.get()
    }

    @After fun cleanup() {
        apk.delete()
        dialogs.cancelAll()
        isolated.close()
        Dispatchers.resetMain()
    }

    private val host = object : BackupHost {
        override suspend fun deliver(file: String, fileName: String, mode: SaveOrShare, shareMimeType: String, saveMimeType: String, subject: String?, message: String?, chooserTitle: String): DeliveryResult = error("unused")
        override suspend fun pickBackupFile(mime: String): PickedSource? = error("unused")
        override suspend fun openInput(source: PickedSource): Source = error("unused")
        override suspend fun restoreModules() = error("unused")
        override suspend fun showErrorReport(message: String, cause: Throwable?) = error("unused")
    }

    @Test fun aFailedCopyOfTheAppLeavesNoFile() = runTest(dispatcher) {
        backup.openSink = { path ->
            object : ForwardingSink(okio.FileSystem.SYSTEM.sink(path)) {
                override fun write(source: Buffer, byteCount: Long) {
                    super.write(source, byteCount / 2)
                    flush()
                    throw IOException("write failed: ENOSPC (No space left on device)")
                }
            }
        }
        val before = File(backup.internalDbBackupDir.toString()).list().orEmpty().toSet()

        val run = async { backup.backupApp(host) }
        // The copy runs on Dispatchers.IO: wait for the storage message.
        val deadline = System.currentTimeMillis() + 30_000
        while (dialogs.pending.value == null && !run.isCompleted && System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            Thread.sleep(10)
        }
        val message = dialogs.pending.value!!
        assertEquals(context.getString(R.string.storage_full_title), (message.request as AppDialogRequest.Message).title)
        dialogs.respond(message.id, AppDialogResult.Ok)
        run.await() // returns normally, so the database backup of the same run goes on

        val left = File(backup.internalDbBackupDir.toString()).list().orEmpty().toSet() - before
        assertTrue("left: $left", left.isEmpty())
    }
}
