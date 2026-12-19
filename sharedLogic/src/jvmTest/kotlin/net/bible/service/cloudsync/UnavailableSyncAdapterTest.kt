package net.bible.service.cloudsync

import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.bible.android.database.DocumentSyncPreferencesDao
import net.bible.android.database.SyncDao
import net.bible.android.view.activity.settings.SyncSettingsServiceImpl
import net.bible.service.cloudsync.documents.DocumentSyncSettings
import net.bible.sharedcore.cloud.DocumentSyncStarter
import net.bible.sharedcore.platform.AppEnvironment
import net.bible.sharedcore.platform.AppSettings
import net.bible.sharedcore.platform.CoreStrings
import net.bible.sharedcore.platform.OrderedLauncher
import net.bible.sharedcore.platform.sync.SyncScheduler
import net.bible.sharedcore.settings.DocSyncSummaryData
import net.bible.sharedcore.ui.dialog.AppDialogController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnavailableSyncAdapterTest {
    private inline fun <reified T : Any> stub(noinline call: (String, Array<out Any?>) -> Any? = { _, _ -> null }): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray()) ?: when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                java.lang.Integer.TYPE -> 0
                String::class.java -> ""
                else -> null
            }
        } as T

    private inner class Fixture(val saved: String = "GOOGLE_DRIVE") : AutoCloseable {
        val values = mutableMapOf<String, Any?>("sync_adapter" to saved, "sync_enable_bookmarks" to true)
        val settings = object : AppSettings by stub<AppSettings>({ name, args ->
            when {
                name.startsWith("get") -> values[args[0]] ?: args.getOrNull(1)
                name.startsWith("set") -> { values[args[0] as String] = args[1]; null }
                else -> null
            }
        }) {
            override fun getString(key: String, default: String?) = values[key] as? String ?: default
        }
        val escaped = mutableListOf<Throwable>()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> escaped += e })
        val env = stub<AppEnvironment>()
        val strings = stub<CoreStrings>()
        var creates = 0
        var backgroundCreates = 0
        var scheduled = 0
        var transfers = 0
        var loggedIn = true
        /** Thrown by the adapter's sign-in when set (a Proxy would wrap a checked exception). */
        var signInFailure: Exception? = null
        val adapter = object : CloudAdapter by stub<CloudAdapter>({ name, _ -> when (name) {
            "getSignedIn" -> loggedIn
            else -> null
        } }) {
            override val signedIn: Boolean get() = loggedIn
            override suspend fun signIn(): Boolean { signInFailure?.let { throw it }; return loggedIn }
        }
        val factory = object : CloudAdapterFactory {
            override val available = listOf("NEXT_CLOUD", "WEBDAV")
            override fun displayName(id: String) = id
            override fun create(id: String): CloudAdapter { creates++; return adapter }
            override fun createForBackground(id: String): CloudAdapter { backgroundCreates++; return adapter }
        }
        val documents = DocumentSyncSettings({ stub<DocumentSyncPreferencesDao>() }, { error("unused") }, { error("unused") }, OrderedLauncher(scope), env)
        val starter = stub<DocumentSyncStarter> { name, _ -> if (name == "start") transfers++; null }
        val provider = DocumentSyncProvider { error("Unavailable backend must not open document sync") }
        val cloud = CloudSync(AppDialogController(), strings, env, settings, factory,
            SyncScheduler { scheduled++; CompletableDeferred(true) }, starter, provider, documents)
        fun service(platform: SyncSettingsPlatform = stub()) = SyncSettingsServiceImpl(
            scope, scope, documents, cloud, factory, SyncSettingsCategories(settings) { stub<SyncDao>() },
            provider, starter, platform, strings, env, {},
        )
        override fun close() = scope.cancel()
    }

    private suspend fun errorsDuring(block: suspend () -> Unit): List<net.bible.android.control.event.UserMessage.ErrorNotification> {
        val messages = mutableListOf<net.bible.android.control.event.UserMessage>()
        val subscription = net.bible.android.control.event.UserMessages.messages.subscribe { messages += it }
        try { block() } finally { subscription.cancel() }
        return messages.filterIsInstance<net.bible.android.control.event.UserMessage.ErrorNotification>()
    }

    /**
     * #4266 follow-up: after the user typed a new password (server, user name, folder) or chose another backend in the
     * sync settings, a value that is still wrong must be reported again by the next automatic pass.
     */
    @Test fun credentialOrAdapterChangeInSettingsEndsTheBackgroundFailureStreak() = runBlocking {
        Fixture("NEXT_CLOUD").use { f ->
            f.loggedIn = false
            f.signInFailure = CloudSyncUserFacingException("Wrong username or password.", true)
            val credentials = mutableMapOf<String, String>()
            val service = f.service(stub { name, args -> when (name) {
                "isValidUrl" -> true
                "credential" -> credentials[args[0] as String] ?: ""
                "setCredential" -> { credentials[args[0] as String] = args[1] as String; Unit }
                else -> null
            } })
            assertEquals(1, errorsDuring { f.cloud.signIn(background = true) }.size)
            assertTrue(errorsDuring { f.cloud.signIn(background = true) }.isEmpty(), "a repeat stays quiet")
            for (key in listOf("cloud_sync_password", "cloud_sync_username", "cloud_sync_folder_path")) {
                assertTrue(service.setText(key, "changed"))
                assertEquals(1, errorsDuring { f.cloud.signIn(background = true) }.size, "after changing $key")
                assertTrue(service.setText(key, "changed"))
                assertTrue(errorsDuring { f.cloud.signIn(background = true) }.isEmpty(), "confirming the same $key changes nothing")
            }
            assertTrue(service.setText("cloud_sync_server_url", "https://example.org"))
            assertEquals(1, errorsDuring { f.cloud.signIn(background = true) }.size, "after changing the server")
            service.setAdapter("WEBDAV")
            assertEquals(1, errorsDuring { f.cloud.signIn(background = true) }.size, "after choosing another backend")
            assertTrue(errorsDuring { f.cloud.signIn(background = true) }.isEmpty(), "then quiet again")
        }
    }

    /**
     * #4272 follow-up: a pass for a backend this build cannot use did nothing, so the job must not count it as a
     * finished sync ("Synchronize finished", a new last-synchronized time); it says why in the log.
     */
    @Test fun syncJobForAnUnavailableAdapterRecordsNoSuccessAndLogsWhy() = runBlocking {
        Fixture().use { f ->
            val logged = mutableListOf<String>()
            val old = net.bible.sharedcore.log.Log.sinkOverride
            net.bible.sharedcore.log.Log.sinkOverride = { _, _, msg, _ -> logged += msg }
            val ran = try { runDatabaseSyncJob(f.cloud, f.settings) } finally { net.bible.sharedcore.log.Log.sinkOverride = old }
            assertFalse(ran, "nothing ran")
            assertNull(f.values["globalLastSynchronized"], "no last-synchronized time for a pass that did nothing")
            assertTrue(logged.any { "not available" in it && "GOOGLE_DRIVE" in it }, "reason not logged: $logged")
            assertFalse(f.cloud.runningState.value)
        }
    }

    /** Signed out (an automatic pass whose sign-in failed): nothing ran, so nothing is recorded as synchronized. */
    @Test fun syncJobWhileSignedOutRecordsNoSuccess() = runBlocking {
        Fixture("NEXT_CLOUD").use { f ->
            assertFalse(f.cloud.signedIn)
            assertFalse(runDatabaseSyncJob(f.cloud, f.settings))
            assertNull(f.values["globalLastSynchronized"])
            assertFalse(f.cloud.runningState.value)
        }
    }

    @Test fun unavailableOrUnknownStoredAdapterDoesNotCreateForegroundOrBackgroundAdapter() = runBlocking {
        for (id in listOf("GOOGLE_DRIVE", "UNKNOWN")) Fixture(id).use { f ->
            assertEquals(false, f.cloud.signIn())
            assertEquals(false, f.cloud.signIn(background = true))
            assertEquals(0, f.creates)
            assertEquals(0, f.backgroundCreates)
            assertFalse(f.cloud.signedIn)
            assertEquals(id, f.values["sync_adapter"])
        }
    }

    @Test fun supportedAndUnsetAdaptersKeepNormalSignInAndScheduling() = runBlocking {
        for (id in listOf("NEXT_CLOUD", "WEBDAV")) Fixture(id).use { f ->
            assertEquals(true, f.cloud.signIn())
            assertEquals(true, f.cloud.signIn(background = true))
            assertEquals(1, f.creates)
            assertEquals(1, f.backgroundCreates)
            assertTrue(f.cloud.syncEnabled)
            assertEquals(true, f.cloud.start().await())
            assertEquals(1, f.scheduled)
        }
        // A fresh install (nothing chosen, no category enabled): reading the default must not persist it. With a
        // category enabled the sign-in pins the implicit backend instead (#4102, the empty-id case below).
        Fixture().use { f ->
            f.values.remove("sync_adapter")
            f.values["sync_enable_bookmarks"] = false
            assertEquals(true, f.cloud.signIn(background = true))
            assertEquals(1, f.backgroundCreates)
            assertNull(f.values["sync_adapter"], "Reading the default must not persist it")
        }
        // An empty stored id (legacy imports, old backups) is "never chosen", not an unsupported backend.
        Fixture("").use { f ->
            assertTrue(f.factory.isAvailable(f.settings))
            assertEquals("NEXT_CLOUD", f.cloud.adapterId)
            assertEquals(true, f.cloud.signIn(background = true))
            assertEquals(1, f.backgroundCreates)
            assertEquals("NEXT_CLOUD", f.values["sync_adapter"], "An install that already syncs is pinned to its implicit backend (#4102)")
        }
    }

    @Test fun unavailableAdapterDoesNotScheduleSyncOrTransferDocuments() = runBlocking {
        Fixture().use { f ->
            f.cloud.start(userInitiated = true).await()
            f.cloud.start().await()
            assertEquals(0, f.scheduled)
            val service = f.service()
            assertEquals(net.bible.sharedcore.settings.ApplyResult.SignInFailed, service.applyCategoryChanges(mapOf("sync_enable_bookmarks" to true)))
            service.setDocumentsEnabled(DocSyncSummaryData(emptyList(), emptyList(), 0, 0))
            assertEquals(0, f.scheduled)
            assertEquals(0, f.transfers)
            assertFalse(service.snapshot.value.documentsEnabled)
        }
    }

    @Test fun unavailableSavedAdapterBlocksAFormerlySignedInAdapter() = runBlocking {
        Fixture("NEXT_CLOUD").use { f ->
            assertEquals(true, f.cloud.signIn(background = true))
            assertTrue(f.cloud.signedIn)
            f.values["sync_adapter"] = "GOOGLE_DRIVE"
            assertFalse(f.cloud.signedIn)
            assertNull(f.cloud.signedInAdapter())
            f.cloud.synchronize(allowInteraction = false)
            assertEquals(0, f.scheduled)
        }
    }

    @Test fun backgroundPassDoesNotStartSyncForAnUnavailableAdapter() = runBlocking {
        Fixture().use { f ->
            var starts = 0
            val policy = BackgroundSyncPolicy(
                { f.cloud.syncEnabled }, { false }, { 300 }, { 0 }, { 1_000_000 },
                { f.cloud.signedIn }, { f.cloud.signIn(background = true) },
                { starts++; CompletableDeferred(true) },
            )
            policy.runOnce(force = true)
            assertEquals(0, f.backgroundCreates)
            assertEquals(0, starts)
        }
    }

    @Test fun writeFailureIsContainedWithoutCancellingOtherSettingsWork() {
        Fixture("NEXT_CLOUD").use { f ->
            val service = f.service()
            val throwingService = SyncSettingsServiceImpl(
                f.scope, f.scope, f.documents, f.cloud, f.factory,
                SyncSettingsCategories(f.settings) { stub<SyncDao>() }, f.provider,
                stub<DocumentSyncStarter> { name, _ -> if (name == "start") error("transfer unavailable"); null },
                stub(), f.strings, f.env, {},
            )
            throwingService.setDocumentsEnabled(DocSyncSummaryData(listOf("book"), emptyList(), 1, 0))
            assertTrue(f.escaped.isEmpty(), "Write escaped to the desktop exception handler: ${f.escaped}")
            assertTrue(f.scope.coroutineContext[Job]!!.isActive)
            service.refresh()
            assertEquals("NEXT_CLOUD", service.snapshot.value.adapter)
        }
    }

    @Test fun refreshFailureIsContainedAndNextRefreshCanRecover() {
        Fixture("NEXT_CLOUD").use { f ->
            var fail = true
            val platform = stub<SyncSettingsPlatform> { name, _ ->
                if (name == "credential" && fail) error("settings storage unavailable")
                null
            }
            val service = f.service(platform)
            assertTrue(f.escaped.isEmpty(), "Refresh escaped to the desktop exception handler: ${f.escaped}")
            assertTrue(f.scope.coroutineContext[Job]!!.isActive)
            fail = false
            service.refresh()
            assertEquals("NEXT_CLOUD", service.snapshot.value.adapter)
        }
    }
}
