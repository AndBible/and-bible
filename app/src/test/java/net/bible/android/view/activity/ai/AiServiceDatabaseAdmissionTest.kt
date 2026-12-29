package net.bible.android.view.activity.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.bible.android.BibleApplication
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.database.AiSettingsDatabase
import net.bible.android.database.IdType
import net.bible.android.platform.AndroidLlmStrings
import net.bible.service.cloudsync.CloudSync
import net.bible.service.common.CommonUtils
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.assertReleasesAdmissionWithoutTheCallersThread
import net.bible.service.db.reset
import net.bible.service.llm.AgentPrompt
import net.bible.service.llm.AiDatabaseLifetime
import net.bible.service.llm.AiSettings
import net.bible.service.llm.BuiltInPrompts
import net.bible.service.llm.GlobalAiSettings
import net.bible.service.llm.LlmConfiguredModel
import net.bible.service.llm.LlmProviderConfig
import net.bible.service.llm.LlmProviderConfigDao
import net.bible.service.llm.LlmRawLogRecord
import net.bible.service.llm.LlmStrings
import net.bible.service.llm.PromptCategory
import net.bible.sharedcore.platform.secrets.SecretStore
import net.bible.test.DatabaseResetter
import net.bible.test.KoinFactorySnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.dsl.module
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * #4407: the AI services use the AI database only under the admission of [DatabaseContainer.aiLifetime], so a restore or
 * a sync download cannot close it under them (a native crash), and no operation takes the admission twice (a deadlock).
 * The prompt refresh has its own test in `InitializeAppBackgroundLoadOwnershipTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class AiServiceDatabaseAdmissionTest {
    private val koin get() = GlobalContext.get()
    private val strings get() = AndroidLlmStrings(BibleApplication.application)
    private val db get() = DatabaseContainer.instance.aiSettingsDb

    private val provider = LlmProviderConfig(providerType = "CUSTOM", displayName = "Provider")
    private val model = LlmConfiguredModel(providerConfigId = provider.id, modelId = "model")
    private val categoryA = PromptCategory(name = "Category A", orderNumber = 100)
    private val categoryB = PromptCategory(name = "Category B", orderNumber = 101)
    private val promptA = AgentPrompt(name = "Prompt A", categoryId = categoryA.id, orderNumber = 1)
    private val promptB = AgentPrompt(name = "Prompt B", categoryId = categoryA.id, orderNumber = 2)
    private val log = LlmRawLogRecord(promptName = "Log", logData = byteArrayOf())

    @After fun tearDown() { DatabaseResetter.resetDatabase() }

    private fun insertRows() = runBlocking {
        db.llmProviderConfigDao().insert(provider)
        db.llmConfiguredModelDao().insert(model)
        db.promptCategoryDao().insert(categoryA)
        db.promptCategoryDao().insert(categoryB)
        db.agentPromptDao().insert(promptA)
        db.agentPromptDao().insert(promptB)
        db.llmRawLogRecordDao().insert(log)
    }

    /** Holds a load at the point where the test's stand-in for the native step is called. */
    private class Gate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fun pass() { entered.countDown(); release.await(20, TimeUnit.SECONDS) }
    }

    private fun assertResetWaitsFor(gate: Gate, startLoad: () -> Unit, loaded: () -> Boolean) {
        val resetDone = CountDownLatch(1)
        try {
            startLoad()
            assertTrue("the load must start", gate.entered.await(10, TimeUnit.SECONDS))
            Thread { DatabaseContainer.reset(); resetDone.countDown() }.start()
            assertFalse("reset() closed the databases while the load was still reading", resetDone.await(1, TimeUnit.SECONDS))
            gate.release.countDown()
            assertTrue("reset() must finish once the load has ended", resetDone.await(10, TimeUnit.SECONDS))
            net.bible.test.awaitHostUntil("the load must complete, not be lost to the reset") { loaded() }
        } finally {
            gate.release.countDown()
            resetDone.await(10, TimeUnit.SECONDS)
        }
    }

    private inline fun <reified T : Any> withBinding(replacement: T, block: () -> Unit) {
        val snapshot = KoinFactorySnapshot.of<T>()
        koin.loadModules(listOf(module { single<T> { replacement } }))
        try { block() } finally { snapshot.restore() }
    }

    private fun gatedSettings(gate: Gate): AiSettings {
        val real = koin.get<AiSettings>()
        return object : AiSettings by real {
            override var defaultModelId: IdType?
                get() { gate.pass(); return real.defaultModelId }
                set(value) { real.defaultModelId = value }
        }
    }

    @Test fun resetWaitsForAnAiSettingsRefreshInFlight() {
        val gate = Gate()
        lateinit var service: AiSettingsServiceImpl
        withBinding<AiSettings>(gatedSettings(gate)) {
            assertResetWaitsFor(gate, { service = AiSettingsServiceImpl(strings) }) { service.ready.value }
        }
    }

    @Test fun resetWaitsForAModelRefreshInFlight() {
        insertRows()
        val gate = Gate()
        lateinit var service: LlmModelServiceImpl
        withBinding<AiSettings>(gatedSettings(gate)) {
            assertResetWaitsFor(gate, { service = LlmModelServiceImpl() }) { service.models.value.isNotEmpty() }
        }
    }

    @Test fun resetWaitsForAProviderRefreshInFlight() {
        insertRows()
        val gate = Gate()
        val container = DatabaseContainer.instance
        val real = container.aiSettingsDb
        val realDao = real.llmProviderConfigDao()
        val gated = object : LlmProviderConfigDao by realDao {
            override suspend fun all(): List<LlmProviderConfig> {
                container.aiSettingsDb = real // the reset closes the real database
                gate.pass()
                return realDao.all()
            }
        }
        lateinit var service: LlmProviderServiceImpl
        assertResetWaitsFor(gate, {
            service = LlmProviderServiceImpl(strings)
            runBlocking { withTimeout(10_000) { service.ready.first { it } } }
            container.aiSettingsDb = Mockito.mock(AiSettingsDatabase::class.java).also {
                Mockito.`when`(it.llmProviderConfigDao()).thenReturn(gated)
            }
            Thread { runBlocking { service.refresh() } }.start()
        }) { service.providers.value.isNotEmpty() }
    }

    /** The key store of a desktop can ask the user to unlock it; a restore or a sync must not wait for the answer. */
    @Test fun aKeyStoreThatWaitsForTheUserDoesNotHoldTheAdmission() {
        insertRows()
        val real = koin.get<SecretStore>()
        val gate = AtomicReference<Gate?>(null)
        val waiting = object : SecretStore {
            override fun get(key: String): String? { gate.get()?.pass(); return real.get(key) }
            override fun put(key: String, value: String) { gate.get()?.pass(); real.put(key, value) }
            override fun remove(key: String) { gate.get()?.pass(); real.remove(key) }
        }
        withBinding<SecretStore>(waiting) {
            val s = services()
            val id = provider.id.toString()
            val operations = listOf<Pair<String, suspend () -> Unit>>(
                "refresh" to { s.providers.refresh() },
                "providersForPicker" to { s.models.providersForPicker() },
                "apiKeyFor" to { s.providers.apiKeyFor(id) },
                "saveProvider(new)" to { s.providers.saveProvider(null, "CUSTOM", "New", "key", "http://localhost", "OPENAI") },
                "saveProvider(edit)" to { s.providers.saveProvider(id, "CUSTOM", "Edited", "key", "http://localhost", "OPENAI") },
                "performEasySetup" to { s.providers.performEasySetup("ANTHROPIC", "key") }, // fetches no model list
                "deleteProvider" to { s.providers.deleteProvider(id) },
            )
            for ((name, operation) in operations) runBlocking {
                val armed = Gate()
                gate.set(armed)
                val running = launch(Dispatchers.Default) { operation() }
                try {
                    assertTrue("$name must ask the key store", armed.entered.await(10, TimeUnit.SECONDS))
                    val admitted = withTimeoutOrNull(5_000) { DatabaseContainer.aiLifetime.replace { true } }
                    assertEquals("$name holds the admission while the key store waits", true, admitted)
                } finally {
                    gate.set(null)
                    armed.release.countDown()
                }
                withTimeout(10_000) { running.join() }
                s.providers.refresh() // the refreshes the operation caused are over
            }
        }
    }

    @Test fun resetWaitsForARawLogRefreshInFlight() {
        insertRows()
        val gate = Gate()
        val gated = object : LlmStrings by strings {
            override fun rawLogItemTokens(a1: String, a2: String): String { gate.pass(); return "" }
        }
        val service = RawLogServiceImpl(gated, koin.get())
        assertResetWaitsFor(gate, { Thread { runBlocking { service.refresh() } }.start() }) { service.summaries.value.isNotEmpty() }
    }

    private class Services(
        val settings: AiSettingsServiceImpl,
        val models: LlmModelServiceImpl,
        val providers: LlmProviderServiceImpl,
        val prompts: PromptServiceImpl,
        val logs: RawLogServiceImpl,
    )

    private fun services() = Services(
        AiSettingsServiceImpl(strings), LlmModelServiceImpl(), LlmProviderServiceImpl(strings), PromptServiceImpl(strings),
        RawLogServiceImpl(strings, koin.get()),
    ).also {
        runBlocking {
            withTimeout(20_000) {
                it.settings.ready.first { ready -> ready }
                it.providers.ready.first { ready -> ready }
                it.prompts.ready.first { ready -> ready }
                refreshes(it).forEach { (_, refresh) -> refresh() }
            }
        }
    }

    private fun refreshes(s: Services): List<Pair<String, suspend () -> Unit>> = listOf(
        "settings.refresh" to { s.settings.refresh() },
        "models.refresh" to { s.models.refresh() },
        "providers.refresh" to { s.providers.refresh() },
        "prompts.refresh" to { s.prompts.refresh() },
        "logs.refresh" to { s.logs.refresh() },
    )

    /** Every public operation that uses the AI database, in an order in which each still finds its rows. */
    private fun operations(s: Services): List<Pair<String, suspend () -> Unit>> {
        val a = promptA.id.toString()
        val b = promptB.id.toString()
        val catA = categoryA.id.toString()
        val catB = categoryB.id.toString()
        val providerId = provider.id.toString()
        val modelId = model.id.toString()
        val builtIn = BuiltInPrompts.SUMMARY_ID.toString()
        return refreshes(s) + listOf<Pair<String, suspend () -> Unit>>(
            "settings.setAiLanguage" to { s.settings.setAiLanguage("fi"); CommonUtils.aiSettings.awaitWrites() },
            "models.providersForPicker" to { s.models.providersForPicker() },
            "models.availableModelsFor" to { s.models.availableModelsFor(providerId) },
            "models.saveModel(new)" to { s.models.saveModel(null, providerId, "another", "1", "2", true) },
            "models.saveModel(duplicate)" to { s.models.saveModel(null, providerId, "another", "1", "2", false) },
            "models.saveModel(edit)" to { s.models.saveModel(modelId, providerId, "model", "1", "2", false) },
            "models.setDefault" to { s.models.setDefault(modelId) },
            "models.deleteModel(default)" to { s.models.deleteModel(modelId) },
            "providers.apiKeyFor" to { s.providers.apiKeyFor(providerId) },
            "providers.fetchAvailableModels" to { s.providers.fetchAvailableModels(providerId) },
            "providers.saveProvider(new)" to { s.providers.saveProvider(null, "CUSTOM", "New", "", "http://localhost", "OPENAI") },
            "providers.saveProvider(edit)" to { s.providers.saveProvider(providerId, "CUSTOM", "Edited", "", "http://localhost", "OPENAI") },
            "providers.acceptDisclaimer" to { s.providers.acceptDisclaimer() },
            "logs.recordText" to { s.logs.recordText(IdType().toString()) },
            "logs.canReportBug" to { s.logs.canReportBug(log.id.toString()) },
            "logs.deleteOlderThan" to { s.logs.deleteOlderThan(1) },
            "logs.deleteByIds" to { s.logs.deleteByIds(setOf(log.id.toString())) },
            "logs.deleteAll" to { s.logs.deleteAll() },
            "logs.deleteOlderThan(all)" to { s.logs.deleteOlderThan(0) },
            "prompts.prompt" to { s.prompts.prompt(a) },
            "prompts.categories" to { s.prompts.categories() },
            "prompts.modelChoices" to { s.prompts.modelChoices() },
            "prompts.setShowHidden" to { s.prompts.setShowHidden(true) },
            "prompts.toggleFavorite" to { s.prompts.toggleFavorite(a) },
            "prompts.setPromptHidden" to { s.prompts.setPromptHidden(builtIn, true) },
            "prompts.setCategoryHidden(built-in)" to { s.prompts.setCategoryHidden(BuiltInPrompts.CATEGORY_TEST_ID.toString(), true) },
            "prompts.setCategoryHidden(user)" to { s.prompts.setCategoryHidden(catB, true) },
            "prompts.movePrompt" to { s.prompts.movePrompt(a, up = false) },
            "prompts.moveCategory" to { s.prompts.moveCategory(catB, up = true) },
            "prompts.movePromptToCategory" to { s.prompts.movePromptToCategory(b, catB) },
            "prompts.createCategory" to { s.prompts.createCategory("Created") },
            "prompts.renameCategory" to { s.prompts.renameCategory(catA, "Renamed") },
            "prompts.savePrompt(edit)" to { s.prompts.savePrompt(s.prompts.newPromptData("t", null).copy(id = a, name = "Edited")) },
            "prompts.savePrompt(new)" to { s.prompts.savePrompt(s.prompts.newPromptData("t", null).copy(name = "Saved")) },
            "prompts.copyPrompt(favorite)" to { s.prompts.copyPrompt(a) },
            "prompts.setBuiltinPromptModelOverride" to { s.prompts.setBuiltinPromptModelOverride(builtIn, null) },
            "prompts.deletePrompt" to { s.prompts.deletePrompt(a) },
            "prompts.deletePromptById" to { s.prompts.deletePromptById(b) },
            "prompts.deleteCategory" to { s.prompts.deleteCategory(catA, deletePrompts = true) },
            "providers.deleteProvider" to { s.providers.deleteProvider(providerId) },
        )
    }

    /**
     * While a replacement runs, a stand-in database records every use of it; an operation started meanwhile must leave it
     * alone and finish afterwards.
     */
    @Test fun noOperationTouchesTheDatabaseDuringAReplacementAndEachFinishesAfterwards() {
        insertRows()
        val operations = operations(services())
        val container = DatabaseContainer.instance
        val real = container.aiSettingsDb
        val touched = mutableListOf<String>()
        val unfinished = mutableListOf<String>()
        for ((name, operation) in operations) runBlocking {
            val closed = Mockito.mock(AiSettingsDatabase::class.java)
            val running = DatabaseContainer.aiLifetime.replace {
                container.aiSettingsDb = closed
                try {
                    // Its own failure is not the subject here: a use of the closed database is recorded as such.
                    val started = CompletableDeferred<Unit>()
                    async(Dispatchers.Default) { started.complete(Unit); runCatching { operation() } }.also { started.await(); delay(300) }
                } finally { container.aiSettingsDb = real }
            }
            if (Mockito.mockingDetails(closed).invocations.isNotEmpty()) touched += name
            val result = withTimeoutOrNull(10_000) { running.await() }
            if (result?.isSuccess != true) { running.cancel(); unfinished += "$name: ${result?.exceptionOrNull() ?: "hangs"}" }
        }
        assertEquals("used the database during the replacement", emptyList<String>(), touched)
        assertEquals("did not finish after the replacement", emptyList<String>(), unfinished)
    }

    /** The test above sees the first use of each operation; this one checks every use, also those after a release. */
    @Test fun everyUseOfTheDatabaseIsUnderTheAdmission() {
        insertRows()
        val operations = operations(services())
        val container = DatabaseContainer.instance
        val real = container.aiSettingsDb
        val admission = AiDatabaseLifetime::class.java.getDeclaredField("admission").apply { isAccessible = true }
            .get(DatabaseContainer.aiLifetime) as Mutex
        val uses = AtomicInteger()
        val outside = Collections.synchronizedSet(mutableSetOf<String>())
        var current = ""
        container.aiSettingsDb = Mockito.mock(AiSettingsDatabase::class.java) { call ->
            uses.incrementAndGet()
            if (!admission.isLocked) outside += "$current: ${call.method.name}"
            call.method.invoke(real, *call.arguments)
        }
        try {
            for ((name, operation) in operations) {
                current = name
                runBlocking { withTimeout(10_000) { operation() } }
            }
        } finally { container.aiSettingsDb = real }
        assertTrue("the recording database was not used", uses.get() > operations.size)
        assertEquals("used the database without its admission", emptySet<String>(), outside.toSet())
    }

    /** The admission is not reentrant: an operation that took it twice, or awaited a settings write under it, would hang. */
    @Test fun noOperationNestsTheAdmission() {
        insertRows()
        for ((name, operation) in operations(services())) runBlocking {
            // A settings write in the queue takes the admission on another job: whoever awaits it must not hold it.
            CommonUtils.aiSettings.maxIterations += 1
            val job = launch(Dispatchers.Default) { operation() }
            val finished = withTimeoutOrNull(10_000) { job.join(); true }
            job.cancel()
            assertEquals("$name hangs", true, finished)
        }
    }

    /** Operations may fail on rows another one deleted meanwhile; only a hang is a finding here. */
    @Test fun concurrentOperationsAndReplacementsAllFinish() {
        insertRows()
        val s = services()
        val finished = runBlocking {
            withTimeoutOrNull(60_000) {
                val replacing = launch(Dispatchers.Default) {
                    repeat(20) { DatabaseContainer.aiLifetime.replace { delay(5) }; delay(5) }
                }
                List(3) { operations(s).map { (_, op) -> async(Dispatchers.Default) { runCatching { op() } } } }.flatten().awaitAll()
                replacing.join()
                true
            }
        }
        assertEquals("deadlock between operations and replacements", true, finished)
    }

    @Test fun refreshesReleaseTheAdmissionWithoutTheCallersThread() {
        insertRows()
        for ((_, refresh) in refreshes(services())) assertReleasesAdmissionWithoutTheCallersThread { refresh() }
    }

    @Test fun servicesLoadAgainAfterTheDatabaseWasReplaced() {
        val s = services()
        assertEquals(0, s.settings.snapshot.value.providerCount)
        var round = 0
        for (announce in listOf({ DatabaseContainer.notifyDatabaseRestored() }, { koin.get<CloudSync>().notifyWorkspaceRefreshRequired() })) {
            round++
            val language = "language $round"
            runBlocking {
                DatabaseContainer.aiLifetime.replace {
                    val restored = LlmProviderConfig(providerType = "CUSTOM", displayName = "Restored $round")
                    db.llmProviderConfigDao().insert(restored)
                    db.llmConfiguredModelDao().insert(LlmConfiguredModel(providerConfigId = restored.id, modelId = "restored"))
                    db.llmRawLogRecordDao().insert(LlmRawLogRecord(logData = byteArrayOf()))
                    db.globalAiSettingsDao().set(GlobalAiSettings(aiLanguage = language))
                }
            }
            announce()
            net.bible.test.awaitHostUntil("providers, round $round") { s.providers.providers.value.size == round }
            net.bible.test.awaitHostUntil("models, round $round") { s.models.models.value.size == round }
            net.bible.test.awaitHostUntil("raw logs, round $round") { s.logs.summaries.value.size == round }
            net.bible.test.awaitHostUntil("settings, round $round") {
                s.settings.snapshot.value.let { it.providerCount == round && it.aiLanguage == language }
            }
        }
    }

    /** A replacement can end without a usable database (a failed restore); the next one must still reload the screens. */
    @Test fun aLoadThatFailedAfterAReplacementIsRepeatedAfterTheNext() {
        val s = services()
        insertRows()
        val container = DatabaseContainer.instance
        val real = container.aiSettingsDb
        val failures = AtomicInteger()
        container.aiSettingsDb = Mockito.mock(AiSettingsDatabase::class.java) { failures.incrementAndGet(); error("database not usable") }
        try {
            DatabaseContainer.notifyDatabaseRestored()
            net.bible.test.awaitHostUntil("each of the five services must have failed") { failures.get() >= 5 }
        } finally { container.aiSettingsDb = real }
        DatabaseContainer.notifyDatabaseRestored()
        net.bible.test.awaitHostUntil("providers") { s.providers.providers.value.size == 1 }
        net.bible.test.awaitHostUntil("models") { s.models.models.value.size == 1 }
        net.bible.test.awaitHostUntil("raw logs") { s.logs.summaries.value.size == 1 }
        net.bible.test.awaitHostUntil("settings") { s.settings.snapshot.value.providerCount == 1 }
        net.bible.test.awaitHostUntil("prompts") { s.prompts.configured.value }
    }
}
