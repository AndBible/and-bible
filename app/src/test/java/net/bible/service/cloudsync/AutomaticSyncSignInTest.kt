package net.bible.service.cloudsync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.androidAutomaticSyncPolicy
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.test.testAppSettings
import net.bible.test.testCoreStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every member but the sign-in throws: an automatic pass that signs in touches nothing else here. */
private val unsupportedAdapter = java.lang.reflect.Proxy.newProxyInstance(
    CloudAdapter::class.java.classLoader, arrayOf(CloudAdapter::class.java),
) { _, method, _ -> throw UnsupportedOperationException(method.name) } as CloudAdapter

/**
 * #4266: the automatic Open pass ran while the reading activity was being re-created (old one destroyed, new one not
 * yet resumed). It used the foreground sign-in, which on Play services needs a current activity, so it failed and
 * showed "Could not sign in to the sync service" although the account was fine.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class AutomaticSyncSignInTest {
    /** A sign-in that, like Play services' foreground one, fails without a current activity. */
    private class Adapter(private val needsActivity: Boolean) : CloudAdapter by unsupportedAdapter {
        var signInCalls = 0
        private var ok = false
        override val signedIn get() = ok
        override suspend fun signIn(): Boolean {
            signInCalls++
            ok = !needsActivity || CurrentActivityHolder.currentActivity != null
            return ok
        }
    }

    private val foreground = Adapter(needsActivity = true)
    private val background = Adapter(needsActivity = false)
    private val dialogs = AppDialogController()
    private var syncs = 0

    private val cloudSync = CloudSync(
        dialogs, testCoreStrings(), get(AppEnvironment::class.java), testAppSettings(),
        object : CloudAdapterFactory {
            override val available = listOf("GOOGLE_DRIVE", "NEXT_CLOUD", "WEBDAV")
            override fun displayName(id: String) = id
            override fun create(id: String): CloudAdapter = foreground
            override fun createForBackground(id: String): CloudAdapter = background
        },
        SyncScheduler { syncs++; CompletableDeferred(true) },
        get(DocumentSyncStarter::class.java), DocumentSyncProvider { error("no document operations") },
        get(net.bible.service.cloudsync.documents.DocumentSyncSettings::class.java),
    )

    @Test
    fun openPassDuringActivityRecreationSignsInSilentlyWithoutDialog() {
        // Re-creation: no current activity. Set explicitly, whatever an earlier test in this JVM left behind.
        val saved = CurrentActivityHolder.liveActivitiesForTest()
        CurrentActivityHolder.forgetActivitiesForTest()
        try {
            assertNull(CurrentActivityHolder.currentActivity)
            openPassSignsInSilently()
        } finally {
            CurrentActivityHolder.restoreActivitiesForTest(saved)
        }
    }

    private fun openPassSignsInSilently() = runBlocking {
        val policy = androidAutomaticSyncPolicy({ cloudSync }, syncEnabled = { true })
        val shown = java.util.concurrent.CopyOnWriteArrayList<AppDialogRequest>()
        val watcher = launch(Dispatchers.Unconfined) { dialogs.pending.collect { it?.let { d -> shown += d.request } } }
        // Before the fix the pass waited on the sign-in-failed dialog: it never returned.
        val result = try { withTimeoutOrNull(5_000) { policy.runOnce(force = true) } } finally { watcher.cancel() }
        assertEquals("no dialog for an automatic pass", emptyList<AppDialogRequest>(), shown.toList())
        assertEquals("the foreground (interactive) sign-in is not used", 0, foreground.signInCalls)
        assertEquals(1, background.signInCalls)
        assertTrue("the silent sign-in succeeded and the sync ran", result == true)
        assertEquals(1, syncs)
    }
}
