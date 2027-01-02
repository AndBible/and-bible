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
package net.bible.android.view.activity.installzip

import android.content.ContentProvider
import android.app.Activity
import android.content.ComponentName
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.activity.R
import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.activity.nav.ports.AndroidDocumentInstallStarter
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.service.installzip.DocumentInstallService
import net.bible.sharedui.app.ports.DocumentRef
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity
import java.util.concurrent.CopyOnWriteArrayList

/** A file that the app may not read: the provider answers with no row, or refuses, and does not open it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class InstallZipUnreadableFileTest {
    class UnreadableProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
            if (uri.lastPathSegment == REFUSED) throw SecurityException("no read grant")
            if (uri.lastPathSegment == STALE) throw IllegalArgumentException("no such document")
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, "mime_type"))
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = throw SecurityException("no read grant")
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    }

    private val context = ApplicationProvider.getApplicationContext<TestBibleApplication>()
    private val empty = Uri.parse("content://$AUTHORITY/empty.zip")
    private val refused = Uri.parse("content://$AUTHORITY/$REFUSED")

    @Before fun setUp() {
        Robolectric.buildContentProvider(UnreadableProvider::class.java).create(AUTHORITY)
        DocumentInstallService.resetControllerForTest()
    }

    @After fun tearDown() = DocumentInstallService.resetControllerForTest()

    @Test fun itHasNoName() {
        assertNull(installZipDisplayName(context, empty))
        assertNull(installZipDisplayName(context, refused))
        assertNull(installZipDisplayName(context, Uri.parse("content://$AUTHORITY/$STALE")))
    }

    @Test fun installingItEndsInTheNormalError() {
        for (uri in listOf(empty, refused)) {
            val messages = CopyOnWriteArrayList<String?>()
            val subscription = UserMessages.messages.subscribe { (it as? UserMessage.Toast)?.let { toast -> messages += toast.text } }
            val intent = DocumentInstallService.enqueueIntent(context, listOf(uri))
            val service = Robolectric.buildService(DocumentInstallService::class.java, intent).create()
            try {
                service.get().onStartCommand(intent, 0, 1)
                val deadline = System.currentTimeMillis() + 30_000
                while (messages.isEmpty() && System.currentTimeMillis() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertEquals(uri.toString(), listOf(context.getString(R.string.error_occurred)), messages.toList())
            } finally {
                subscription.cancel()
                service.destroy()
            }
        }
    }

    /**
     * The system refuses to pass on a grant for a file that the app may not read, by throwing at the start of the
     * service (seen on the emulator). The service must be started all the same, to report the error.
     */
    @Test fun theInstallStartsAlsoWhenTheGrantCannotBePassedOn() {
        val starts = mutableListOf<Intent>()
        val refusing = object : ContextWrapper(context) {
            private fun start(service: Intent): ComponentName? {
                if (service.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) throw SecurityException("no permission to $empty")
                starts += Intent(service)
                return service.component
            }
            override fun startService(service: Intent) = start(service)
            override fun startForegroundService(service: Intent) = start(service)
        }
        AndroidDocumentInstallStarter(refusing).start(listOf(DocumentRef(empty.toString())), Intent.ACTION_VIEW)
        assertEquals(empty, starts.single().data)
    }

    /**
     * The entry passes the sender's grant on, both when it starts itself anew under the calculator and when it hands the
     * file to the install screen. A grant that the app does not hold is refused there too.
     */
    @Test @Config(shadows = [RefusingGrants::class])
    fun theEntryGoesOnWithoutAGrantThatCannotBePassedOn() {
        try {
            for ((calculator, target) in listOf(true to InstallZipComposeActivity::class.java, false to NavHostComposeActivity::class.java)) {
                if (!calculator && BuildVariant.Appearance.isDiscrete) continue
                CommonUtils.realSharedPreferences.edit().putBoolean("show_calculator", calculator).commit()
                RefusingGrants.started.clear()
                val share = Intent(Intent.ACTION_VIEW).setDataAndType(empty, "application/zip")
                    .setClass(context, InstallZipComposeActivity::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val screen = Robolectric.buildActivity(InstallZipComposeActivity::class.java, share)
                try {
                    screen.create()
                    assertEquals("calculator $calculator", target.name, RefusingGrants.started.single().component?.className)
                } finally {
                    screen.close()
                }
            }
        } finally {
            CommonUtils.realSharedPreferences.edit().remove("show_calculator").commit()
        }
    }

    /** Refuses a start that carries a read grant, as the system does for a grant the app does not hold. */
    @Implements(Activity::class)
    class RefusingGrants : ShadowActivity() {
        @Implementation
        fun startActivity(intent: Intent) {
            if (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0) throw SecurityException("no permission")
            started += Intent(intent)
        }

        companion object { val started = mutableListOf<Intent>() }
    }

    private companion object {
        const val AUTHORITY = "net.bible.installzip.unreadable"
        const val REFUSED = "refused.zip"
        const val STALE = "stale.zip"
    }
}
