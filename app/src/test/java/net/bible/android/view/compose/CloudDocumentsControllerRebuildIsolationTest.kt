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
package net.bible.android.view.compose

import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import java.io.IOException
import okio.Path
import okio.Sink
import net.bible.android.database.SyncConfiguration
import net.bible.service.cloudsync.CloudAdapter
import net.bible.sharedcore.platform.cloud.CloudFile
import net.bible.service.cloudsync.CloudSync
import net.bible.sharedcore.platform.cloud.DownloadProgressListener
import net.bible.service.cloudsync.SyncableDatabaseAccessor
import org.robolectric.android.controller.ActivityController
import java.io.File
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.sharedui.app.download.CloudDocumentsHost
import net.bible.service.cloudsync.documents.SyncPlan
import net.bible.sharedcore.cloud.CloudDocumentsController
import net.bible.sharedcore.cloud.CloudDocumentsDialog
import net.bible.sharedcore.nav.NavRoutes
import net.bible.test.DatabaseResetter
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task-8 fix round 2, finding B: [CloudDocumentsInGraphArmTest]'s
 * `theArmAsksControllerForAfreshOnEveryGenuineNewEntry` exercises the ARM's contract with a FAKE
 * `CloudDocumentsDeps`, which cannot fail against a reverted, `by lazy`-singleton
 * `CloudDocumentsHost.cloudDocumentsController` -- the bug (and fix round 1's repair of it)
 * live entirely in the HOST's own field. This file drives the REAL `NavHostComposeActivity` and its
 * `CloudDocumentsHost` (I2 Stream A Task 13 moved the baggage there, so the reflection targets that class)
 * instead, using the same private-field/method reflection technique `ClientPageObjectsTest` and
 * `TextDisplaySettingsComposeActivityColorsTest` already use in this module for state a production
 * class deliberately keeps private, and `ComposeHostActionBarTest`'s
 * `Robolectric.buildActivity(NavHostComposeActivity::class.java, intentFor(...)).create()` for
 * building the real Activity itself (no `ComposeTestRule` needed: none of this touches Compose
 * composition at all, only the plain Kotlin construction/callback wiring `buildCloudDocumentsController`
 * does).
 *
 * **What was tried and why this shape, not a full Compose round trip:** driving the real graph
 * through an actual `NavHost` (as `CloudDocumentsInGraphArmTest` does for the ARM) would need the
 * REAL `cloudDocumentsOpenOrGate()` to run to completion first (it touches `CloudSync`/`DocumentSync`,
 * real singletons with real IO), and then a genuine leave-and-reopen would need to survive that
 * gate twice while some coroutine from the FIRST entry is deliberately kept in flight past the
 * second entry's build -- an awkward amount of timing control for a property that does not need
 * real composition to observe: [buildCloudDocumentsController] is a plain private method with no
 * Compose dependency, and every constructor callback it wires (`onShowRemovedChange`, `onRescan`,
 * `onSyncNow`, `onAction`, `onBulkAction`) can be triggered directly through `CloudDocumentsController`'s
 * own PUBLIC API. Calling `buildCloudDocumentsController()` twice via reflection reproduces the
 * "abandoned entry 1, live entry 2" shape exactly, without needing Compose, a real sign-in, or any
 * timing games -- the callback closures either capture the right instance or they do not,
 * regardless of how much real time elapses between the two builds.
 *
 * **Synchronous callback prefix:** `lifecycleScope.launch { ... }`
 * uses `Dispatchers.Main.immediate` (the default `LifecycleCoroutineScope` context), and a
 * Robolectric test method runs ON the thread `Looper.getMainLooper()` is bound to -- so the
 * coroutine body runs SYNCHRONOUSLY up to its first genuine suspension point the moment `launch` is
 * called, before the triggering call (`controller.setShowRemoved(...)`/`.rescan()`) even returns.
 * The show-removed, rescan and Sync-now tests additionally hold their cache/adapter IO boundaries:
 * `withContext(IO)` alone does not guarantee suspension, since a fast computation can finish before
 * the caller returns and already balance busy. Each test releases and joins the operation before
 * checking that only its original controller was balanced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class CloudDocumentsControllerRebuildIsolationTest {

    @org.junit.Before fun loadPreferencesForReflectiveConsumers() = kotlinx.coroutines.runBlocking {
        // These tests bypass composition and its async snapshot barrier deliberately.
        org.koin.java.KoinJavaComponent.get<net.bible.service.cloudsync.documents.DocumentSyncSettings>(
            net.bible.service.cloudsync.documents.DocumentSyncSettings::class.java,
        ).ensureLoaded()
    }

    private val activities = mutableListOf<ActivityController<NavHostComposeActivity>>()
    private var heldAdapter: HeldCloudAdapter? = null
    private var restoreAdapter: (() -> Unit)? = null
    private var cacheReadRelease: CompletableDeferred<Unit>? = null
    private var restoreCacheDao: (() -> Unit)? = null

    @After fun tearDown() {
        try {
            heldAdapter?.release?.complete(Unit)
            cacheReadRelease?.complete(Unit)
            val jobs = activities.map { requireNotNull(it.get().lifecycleScope.coroutineContext[Job]) }
            try {
                var closeFailure: Throwable? = null
                activities.asReversed().forEach {
                    try { it.destroy() } catch (failure: Throwable) {
                        val previous = closeFailure
                        if (previous == null) closeFailure = failure else previous.addSuppressed(failure)
                    }
                }
                closeFailure?.let { throw it }
            } finally {
                jobs.forEach { it.cancel() }
                DatabaseResetter.runResetBlocking(timeoutMs = 10_000) { jobs.forEach { it.join() } }
                assertTrue(jobs.all { it.isCompleted && it.children.none() }, "owned Activity jobs must finish before DB reset")
                restoreCacheDao?.invoke()
            }
        } finally {
            restoreAdapter?.invoke()
        }
        DatabaseResetter.runResetBlocking(timeoutMs = 10_000) {
            org.koin.java.KoinJavaComponent.get<net.bible.sharedcore.platform.OrderedLauncher>(
                net.bible.sharedcore.platform.OrderedLauncher::class.java,
            ).join("document-sync-settings")
        }
        DatabaseResetter.resetDatabase()
    }

    private fun buildActivity(): NavHostComposeActivity {
        val controller = Robolectric.buildActivity(
            NavHostComposeActivity::class.java,
            NavHostComposeActivity.intentFor(ApplicationProvider.getApplicationContext(), NavRoutes.cloudDocuments()),
        )
        activities += controller
        return controller.create().get()
    }

    private fun installHeldAdapter(): HeldCloudAdapter {
        val cloudSync = org.koin.java.KoinJavaComponent.get<CloudSync>(CloudSync::class.java)
        val field = CloudSync::class.java.getDeclaredField("_adapter").apply { isAccessible = true }
        val original = field.get(cloudSync)
        restoreAdapter = {
            field.set(cloudSync, original)
            assertTrue(field.get(cloudSync) === original, "restore the exact pre-test adapter")
        }
        return HeldCloudAdapter().also { heldAdapter = it; field.set(cloudSync, it) }
    }

    /**
     * Hold only the cache DAO boundary; the real host callback and DocumentSync scan still run.
     * Room's generated Lazy holder is reflected because this test's real host has no swappable
     * cache-read port. A generator field change fails explicitly rather than losing the hold.
     */
    private fun holdCacheRead(): CompletableDeferred<Unit> {
        val db = net.bible.service.db.DatabaseContainer.instance.documentSyncDb
        val field = db.javaClass.getDeclaredField("_cloudDocumentCacheDao").apply { isAccessible = true }
        val original = field.get(db)
        val real = db.cloudDocumentCacheDao()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>().also { cacheReadRelease = it }
        val held = object : net.bible.android.database.CloudDocumentCacheDao by real {
            override suspend fun all(): List<net.bible.android.database.CachedCloudDocument> {
                entered.complete(Unit)
                release.await()
                return real.all()
            }
        }
        field.set(db, lazyOf(held))
        restoreCacheDao = {
            field.set(db, original)
            assertTrue(field.get(db) === original, "restore the exact pre-test DAO holder")
        }
        return entered
    }

    /** Only the external IO boundary is replaced; host and DocumentSync computation stay real. */
    private class HeldCloudAdapter : CloudAdapter {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override val signedIn = true
        override suspend fun listFiles(parentsIds: List<String>?, name: String?, mimeType: String?, createdTimeAtLeast: Long?): List<CloudFile> {
            entered.complete(Unit)
            release.await()
            throw IOException("held cloud fixture released")
        }
        override suspend fun signIn(): Boolean = error("unexpected signIn")
        override suspend fun signOut(): Unit = error("unexpected signOut")
        override suspend fun get(id: String): CloudFile = error("unexpected get")
        override suspend fun getFolders(parentId: String): List<CloudFile> = error("unexpected getFolders")
        override suspend fun download(id: String, sink: Sink, onProgress: DownloadProgressListener?): Unit = error("unexpected download")
        override suspend fun createNewFolder(name: String, parentId: String?): CloudFile = error("unexpected createNewFolder")
        override suspend fun upload(name: String, file: Path, parentId: String): CloudFile = error("unexpected upload")
        override suspend fun delete(id: String): Unit = error("unexpected delete")
        override suspend fun isSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String): Boolean = error("unexpected isSyncFolderKnown")
        override suspend fun makeSyncFolderKnown(dbDef: SyncableDatabaseAccessor<*>, name: String, id: String): Unit = error("unexpected makeSyncFolderKnown")
        override suspend fun getConfigs(dbDef: SyncableDatabaseAccessor<*>): List<SyncConfiguration> = error("unexpected getConfigs")
    }

    /** The activity's own `CloudDocumentsHost`: the object whose private members these tests reflect on. */
    private fun host(activity: NavHostComposeActivity): CloudDocumentsHost = activity.appHosts.cloudDocuments

    /** `buildCloudDocumentsController` is `private fun buildCloudDocumentsController(): CloudDocumentsController`. */
    private fun buildController(activity: NavHostComposeActivity): CloudDocumentsController {
        val method = CloudDocumentsHost::class.java.getDeclaredMethod("buildCloudDocumentsController")
        method.isAccessible = true
        return method.invoke(host(activity)) as CloudDocumentsController
    }

    /**
     * The `CloudDocumentsEntry` [buildController]'s last call built -- the host's per-entry state
     * object (task-8 fix round 4), read straight off the `cloudDocumentsEntryRef` field it was just
     * assigned to. Typed `Any` on purpose: `CloudDocumentsEntry` is a PRIVATE nested class, and
     * nothing here needs to name its type -- only its `controller`/`lastPlan` fields, reached the
     * same reflective way everything else in this file is.
     */
    private fun currentEntry(activity: NavHostComposeActivity): Any {
        val field = CloudDocumentsHost::class.java.getDeclaredField("cloudDocumentsEntryRef")
        field.isAccessible = true
        return requireNotNull(field.get(host(activity))) { "no CloudDocuments entry has been built yet" }
    }

    private fun lastPlanField(entry: Any) =
        entry.javaClass.getDeclaredField("lastPlan").apply { isAccessible = true }

    private fun lastPlanOf(entry: Any): SyncPlan? = lastPlanField(entry).get(entry) as SyncPlan?

    /**
     * `private fun cloudDocumentsPresentSyncNow(entry: CloudDocumentsEntry, plan: SyncPlan)` -- the
     * REAL path that parks a resolved plan and puts the sheet up, located by name since its first
     * parameter type is private. Deliberately used instead of writing `lastPlan` reflectively: the
     * point of the tests below is where production code puts that plan, so production code has to be
     * the thing that puts it there. Only the IO round trip that RESOLVES the plan is skipped (its
     * caller, `cloudDocumentsShowSyncNow`, does that inside `withContext(Dispatchers.IO)`, whose
     * real-thread timing this test cannot control -- see the kdoc on the source-scan tests below).
     */
    private fun presentSyncNow(activity: NavHostComposeActivity, entry: Any, plan: SyncPlan) {
        val method = CloudDocumentsHost::class.java.declaredMethods
            .single { it.name == "cloudDocumentsPresentSyncNow" }
        method.isAccessible = true
        method.invoke(host(activity), entry, plan)
    }

    @Test
    fun `two entries in one Activity instance get two distinct controllers`() {
        val activity = buildActivity()
        val first = buildController(activity)
        val second = buildController(activity)
        assertTrue(first !== second, "buildCloudDocumentsController must return a fresh instance every call")
    }

    /**
     * The show-removed toggle path -- `CloudDocumentsController.setShowRemoved` calls
     * `onShowRemovedChange` synchronously and unconditionally, which is what makes this reachable
     * with an ordinary user action rather than a contrived one. Pre-fix, `onShowRemovedChange` was
     * a bare `::handleCloudDocumentsShowRemovedChange` method reference reading the shared
     * `cloudDocumentsController` accessor, so once a second entry had rebuilt it this would have
     * pushed busy onto [second] instead of [first] -- exactly backwards from both assertions below.
     */
    @Test
    fun `a show-removed toggle from an abandoned entry pushes busy onto the entry that started it, not the next entry`() {
        assertHeldCacheReadBalances("the toggle") { it.setShowRemoved(true) }
    }

    /**
     * The rescan path -- `CloudDocumentsController.rescan()` calls the `onRescan` callback
     * [buildCloudDocumentsController] binds to `cloudDocumentsRunSyncAction(controller) { ... }`.
     * Same shape as the show-removed case, for the second of finding A's three named functions.
     */
    @Test
    fun `a rescan from an abandoned entry pushes busy onto the entry that started it, not the next entry`() {
        assertHeldCacheReadBalances("rescan") { it.rescan() }
    }

    /**
     * Runs [trigger] on an abandoned entry's controller with the cache read held, so that the operation cannot
     * finish before busy is checked (#4477), then releases it and checks that busy is balanced.
     */
    private fun assertHeldCacheReadBalances(what: String, trigger: (CloudDocumentsController) -> Unit) {
        val activity = buildActivity()
        val first = buildController(activity)
        val second = buildController(activity)
        val entered = holdCacheRead()
        val lifecycleJob = requireNotNull(activity.lifecycleScope.coroutineContext[Job])
        val previousJobs = lifecycleJob.children.toSet()

        trigger(first)
        val operation = lifecycleJob.children.single { it !in previousJobs }
        DatabaseResetter.runResetBlocking(timeoutMs = 10_000) { entered.await() }

        assertTrue(first.busy.value, "$what must push busy onto the controller that started it")
        assertFalse(second.busy.value, "$what must not leak onto the ref's current (later) controller")
        assertFalse(cacheReadRelease!!.isCompleted, "identity is checked while the cache read remains held")
        DatabaseResetter.runResetBlocking(timeoutMs = 10_000) {
            cacheReadRelease!!.complete(Unit)
            operation.join()
        }
        assertTrue(operation.isCompleted, "the cache read and its finally must finish")
        assertFalse(first.busy.value, "completion must balance busy on its original controller")
        assertFalse(second.busy.value, "completion must leave the later controller untouched")
    }

    /**
     * The Sync-now path -- the third of finding A's three named functions, and the one with no
     * public `CloudDocumentsController` entry point of its own (classic's "Sync now" overflow row
     * calls straight into the host, not through a controller callback). Reflects into the private
     * `cloudDocumentsShowSyncNow(entry: CloudDocumentsEntry)` directly.
     */
    @Test
    fun `showSyncNow for an abandoned entry pushes busy onto the entry that started it, not the next entry`() {
        assertHeldSyncNowBalances(cancel = false)
    }

    @Test
    fun `cancelling held showSyncNow balances only its abandoned entry`() {
        assertHeldSyncNowBalances(cancel = true)
    }

    private fun assertHeldSyncNowBalances(cancel: Boolean) {
        val adapter = installHeldAdapter()
        val activity = buildActivity()
        val first = buildController(activity)
        val firstEntry = currentEntry(activity)
        val second = buildController(activity)
        val lifecycleJob = requireNotNull(activity.lifecycleScope.coroutineContext[Job])
        val previousJobs = lifecycleJob.children.toSet()
        showSyncNow(activity, firstEntry)
        val operation = lifecycleJob.children.single { it !in previousJobs }
        DatabaseResetter.runResetBlocking(timeoutMs = 10_000) { adapter.entered.await() }

        assertTrue(first.busy.value, "showSyncNow must push busy onto the controller it was given")
        assertFalse(second.busy.value, "showSyncNow must not leak onto the ref's current (later) controller")
        assertFalse(adapter.release.isCompleted, "identity is checked while real IO remains held")
        DatabaseResetter.runResetBlocking(timeoutMs = 10_000) {
            if (cancel) operation.cancelAndJoin()
            else {
                adapter.release.complete(Unit)
                operation.join()
            }
        }
        assertTrue(operation.isCompleted, "the real operation and its finally must finish")
        assertFalse(first.busy.value, "showSyncNow must balance busy on its original controller")
        assertFalse(second.busy.value, "completion must leave the later controller untouched")
    }

    /** `private fun cloudDocumentsShowSyncNow(entry: CloudDocumentsEntry)` -- located by name, since its parameter type is private. */
    private fun showSyncNow(activity: NavHostComposeActivity, entry: Any) {
        val method = CloudDocumentsHost::class.java.declaredMethods
            .single { it.name == "cloudDocumentsShowSyncNow" }
        method.isAccessible = true
        method.invoke(host(activity), entry)
    }

    /**
     * Task-8 fix round 4, the open finding: leaving the destination with the Sync-now sheet STILL UP
     * must pin nothing on the host.
     *
     * Fix rounds 2 and 3 kept the resolved plan in a host-lifetime
     * `Map<CloudDocumentsController, SyncPlan>`, pruned on confirm (round 2) and then also on an
     * explicit dismiss (round 3, via a one-shot `syncNowDialog.first { it == null }` watcher). A
     * third way out was left open: nothing nulls `_syncNowDialog` when the arm's composition is
     * disposed WITHOUT either of those firing -- a pop or replace driven from elsewhere while the
     * sheet is up -- so the watcher (on `lifecycleScope`, which outlives the arm) waited forever,
     * itself holding a hard reference to the controller it was watching, and map entry, controller
     * and plan all stayed pinned for the rest of the host Activity's lifetime.
     *
     * Round 4 removed the container instead of adding a fourth pruning path: the plan is now a field
     * of the per-entry `CloudDocumentsEntry`, so this test asserts the STRUCTURAL property that makes
     * every such path unnecessary -- after a leave-and-reopen with the sheet still open, NO field of
     * the host holds the abandoned entry, its controller or its plan, directly or inside a collection.
     * That is deliberately generic rather than "the old map field is gone": any future host-lifetime
     * container that pins an abandoned entry fails here too, whatever it is called.
     */
    @Test
    fun `leaving with the Sync-now sheet open pins nothing on the host`() {
        val activity = buildActivity()
        val abandoned = buildController(activity)
        val abandonedEntry = currentEntry(activity)
        val plan = SyncPlan(emptyList(), emptyList(), emptyList(), 0L, 0L)
        // The plan is parked and the sheet goes up through the REAL host path, and is then NEVER
        // dismissed or confirmed -- the third way out, the one neither `confirmSyncNow` nor
        // `dismissSyncNow` covers.
        presentSyncNow(activity, abandonedEntry, plan)

        // ... and the destination is left and reopened while it is still up.
        val live = buildController(activity)
        val liveEntry = currentEntry(activity)

        assertTrue(
            abandoned.dialog.value is CloudDocumentsDialog.SyncNow,
            "sanity: the abandoned entry's sheet is still up",
        )
        assertTrue(liveEntry !== abandonedEntry, "sanity: the reopen built a genuinely new entry")
        assertNull(lastPlanOf(liveEntry), "a fresh entry must start with no pinned plan")

        // The host owns the entry now, so its own fields are the ones that must not pin the abandoned entry; the
        // Activity's fields are scanned as well (it must not grow a second holder).
        fun pinnedFieldsOf(owner: Any, label: String) = owner.javaClass.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
            .filter { field ->
                field.isAccessible = true
                retains(field.get(owner), abandonedEntry, abandoned, plan)
            }
            .map { "$label.${it.name}" }
        val pinnedBy = pinnedFieldsOf(host(activity), "CloudDocumentsHost") + pinnedFieldsOf(activity, "NavHostComposeActivity")
        assertEquals(
            emptyList(), pinnedBy,
            "no host field may still hold an abandoned CloudDocuments entry, its controller or its " +
                "resolved Sync-now plan once the destination has been left with the sheet open -- " +
                "anything that does keeps them alive for the rest of the Activity's lifetime, since " +
                "no dismiss or confirm is ever coming for that sheet (task-8 fix round 4). Held by: $pinnedBy",
        )
        assertTrue(live.busy.value.not(), "sanity: the live entry was not disturbed")
    }

    /** Identity-reachability, one level into maps and collections -- enough for any plausible host-side pin. */
    private fun retains(value: Any?, vararg targets: Any): Boolean = when (value) {
        null -> false
        is Map<*, *> -> value.keys.any { retains(it, *targets) } || value.values.any { retains(it, *targets) }
        is Collection<*> -> value.any { retains(it, *targets) }
        else -> targets.any { it === value }
    }

    /**
     * The other half of what the removed map guaranteed: one entry's resolved plan must never answer
     * ANOTHER entry's confirm. Round 2 got this from an identity-keyed map; round 4 gets it from the
     * plan living on the entry whose `onSyncNow` callback was bound to it, which is strictly harder
     * to get wrong -- but it is the behaviour that matters, so it is asserted, not assumed.
     *
     * This one reads the entry's own `lastPlan` slot, so it is coupled to round 4's shape on
     * purpose: it says "the abandoned entry still holds its plan, so the live confirm cannot have
     * consumed it". Under a reverted, map-shaped implementation it fails for that reason rather than
     * for a behaviour reason -- the finding's own test above
     * (`leaving with the Sync-now sheet open pins nothing on the host`) is the one that fails on the
     * substance, naming the offending host field in its message.
     */
    @Test
    fun `one entry's pinned plan cannot answer another entry's confirm`() {
        val activity = buildActivity()
        buildController(activity)
        val abandonedEntry = currentEntry(activity)
        val plan = SyncPlan(emptyList(), emptyList(), emptyList(), 0L, 0L)
        presentSyncNow(activity, abandonedEntry, plan)

        val live = buildController(activity)
        live.confirmSyncNow(listOf(true, true, true))

        assertTrue(
            lastPlanOf(abandonedEntry) === plan,
            "the live entry's confirm must not consume (or dispatch) a plan resolved for an earlier entry",
        )
    }

    /**
     * Task-8 fix round 3, finding 2. **What was tried first, and why it isn't what ships:** a
     * reflection-driven test analogous to the ones above -- launch `cloudDocumentsRefreshFromNetwork`
     * via the raw suspend-function ABI (a trailing `Continuation` parameter, no `kotlin-reflect`
     * needed), build a second controller while it is suspended inside `withContext(Dispatchers.IO)`,
     * then `job.cancel()` and `shadowOf(Looper.getMainLooper()).idle()` to let the `finally` run and
     * assert it clears busy on the FIRST controller, not the second. It compiled and ran, but FAILED
     * flakily against the ALREADY-FIXED code: `Dispatchers.IO` in a JVM/Robolectric unit test is a
     * REAL background thread pool, and its resumption back onto `Dispatchers.Main` only happens once
     * that real thread's work actually completes and posts back -- `idle()` only drains whatever the
     * Android main-looper queue ALREADY holds, so if the background thread has not yet posted (a real
     * wall-clock race, not a coroutine-ordering guarantee this test can control), `idle()` does
     * nothing and the assertion sees a `finally` that has simply not run yet. A test that fails
     * against correct code for timing reasons is worse than no test, so this is a deliberate SOURCE
     * SCAN instead -- the same choice `SearchHostBackRoutingGuardTest`/`MenuSeamGuardTest` make for
     * properties a runtime assertion cannot pin down without flakiness or invasive production changes
     * (a swappable IO dispatcher `cloudDocumentsRefreshFromNetwork`/`cloudDocumentsOpenOrGate` do not
     * have and should not gain just for this).
     *
     * The property fix round 3 established is entirely mechanical and exactly what a scan CAN prove
     * deterministically: [assertControllerReadExactlyOnce] asserts the bare identifier
     * `cloudDocumentsController` (the mutable ref's accessor) appears EXACTLY ONCE in each function's
     * body -- the one `val controller = cloudDocumentsController` capture at the top, comments
     * stripped so a stray mention in a doc comment cannot inflate the count. A regression that
     * re-introduced a second read (in a `finally`, or anywhere after another suspension point) would
     * push the count to two and fail here, with no dependence on real thread timing at all.
     */
    @Test
    fun `cloudDocumentsRefreshFromNetwork reads the mutable controller ref exactly once`() {
        assertControllerReadExactlyOnce("cloudDocumentsRefreshFromNetwork")
    }

    /** The other function [cloudDocumentsControllerRef]'s kdoc names as reading the property directly. */
    @Test
    fun `cloudDocumentsOpenOrGate reads the mutable controller ref exactly once`() {
        assertControllerReadExactlyOnce("cloudDocumentsOpenOrGate")
    }

    private val navHostComposeActivitySource by lazy {
        // The cloud documents host's source, where the two scanned functions live since I2 Stream A Task 13.
        stripComments(java.io.File("../sharedUi/src/commonMain/kotlin/net/bible/sharedui/app/download/CloudDocumentsHost.kt").also {
            assertTrue(it.isFile, "the scanned host source must exist (the guard would pass vacuously): $it")
        }.readText())
    }

    /**
     * Both halves of the invariant: the ref is read EXACTLY ONCE, and that one read is the
     * function's FIRST statement.
     *
     * The position half is slice 4's final-review finding M1. Counting alone could not catch the
     * drift this test's own message describes: `cloudDocumentsOpenOrGate` read the ref exactly once
     * but did so BELOW `CloudSync.signIn(...)` and `cloudDocumentsSeedItems()`, i.e. after two
     * suspension points -- precisely "a second read ... after another suspension point" in
     * everything but the count. A guard that only counts passes that, so it asserts the position
     * too, which is as mechanical as the count: the capture must be the first non-blank line of the
     * body.
     */
    private fun assertControllerReadExactlyOnce(functionName: String) {
        val body = extractFunctionBody(navHostComposeActivitySource, functionName)
        val hits = Regex("""\bcloudDocumentsController\b""").findAll(body).count()
        assertEquals(
            1, hits,
            "$functionName must read the mutable cloudDocumentsController ref exactly ONCE (a " +
                "`val controller = cloudDocumentsController` capture up front), never again later in the " +
                "same function -- a second read (e.g. inside a `finally`, or after another suspension " +
                "point) can resolve to a DIFFERENT (later) entry's controller if a leave-and-reopen " +
                "rebuilt the ref while this function was suspended (task-8 fix round 3, finding 2). Found " +
                "$hits occurrence(s) in:\n$body",
        )

        val firstStatement = body.lines().map { it.trim() }.first { it.isNotEmpty() }
        assertEquals(
            "val controller = cloudDocumentsController", firstStatement,
            "$functionName must CAPTURE the controller on its FIRST line, ahead of every suspension " +
                "point -- not merely read it once somewhere in the body. A capture below a `suspend` " +
                "call resolves to whichever entry's controller is current AFTER the suspension, which " +
                "is the very drift the count above is meant to prevent (slice 4 final-review finding " +
                "M1: cloudDocumentsOpenOrGate read the ref once, but below two suspension points, and " +
                "this guard could not tell). Found `$firstStatement` in:\n$body",
        )
    }

    /**
     * Extracts [functionName]'s body -- the braces immediately following its signature -- from
     * [source] by simple brace counting. Fine for this file: neither function this test scans
     * contains a string or char literal with an unbalanced `{`/`}` inside it.
     */
    private fun extractFunctionBody(source: String, functionName: String): String {
        val signatureIndex = source.indexOf("fun $functionName(")
        require(signatureIndex >= 0) { "no `fun $functionName(` found in CloudDocumentsHost.kt -- has it been renamed or moved?" }
        val openBraceIndex = source.indexOf('{', signatureIndex)
        require(openBraceIndex >= 0) { "no opening brace found after `fun $functionName(...)`" }
        var depth = 0
        var i = openBraceIndex
        while (i < source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(openBraceIndex + 1, i)
                }
            }
            i++
        }
        error("unbalanced braces while scanning the body of $functionName")
    }

    /** [SearchHostBackRoutingGuardTest]'s own helper, copied rather than shared -- see that file's kdoc for why. */
    private fun stripComments(text: String): String {
        val noBlockComments = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL).replace(text, "")
        return noBlockComments.lines().joinToString("\n") { line ->
            val commentAt = line.indexOf("//")
            if (commentAt >= 0) line.substring(0, commentAt) else line
        }
    }
}
