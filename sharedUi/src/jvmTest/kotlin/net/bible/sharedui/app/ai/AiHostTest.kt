package net.bible.sharedui.app.ai

import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedui.app.ports.DocumentRef
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import net.bible.sharedcore.log.LogLevel
import net.bible.sharedcore.log.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject
import net.bible.service.llm.AgentTool
import net.bible.service.llm.ToolCategory
import net.bible.service.llm.agent.AgentContext
import net.bible.service.llm.tools.Tool
import net.bible.service.llm.tools.ToolResult
import net.bible.sharedcore.ai.ToolVd
import net.bible.sharedui.app.HostShell
import net.bible.sharedcore.platform.UserNotifier
import net.bible.sharedui.app.ports.ClipboardText
import net.bible.sharedui.app.ports.TextShare
import net.bible.sharedui.strings.iosStrings
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.bible.sharedui.app.ports.DocumentPicker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import net.bible.sharedcore.ai.AiPromptsController
import net.bible.sharedcore.ai.ImportMode
import net.bible.sharedcore.ai.PromptService

class AiHostTest {
    private val shell = object : HostShell {
        override val hostScope: CoroutineScope = CoroutineScope(Job())
        override fun exitHost() = Unit
        override fun setWindowTitle(title: String) = Unit
        override fun recreateHost() = Unit
        override fun openReading() = Unit
        override fun setHistoryRoute(owner: Any, route: String) = Unit
        override fun clearHistoryRoute(owner: Any) = Unit
        override fun goBackInHistory(): Boolean = false
        override fun navigate(route: String) = Unit
    }

    private inline fun <reified T : Any> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            error("unexpected ${m.name}")
        } as T

    private val strings = iosStrings("en")
    private val shared = mutableListOf<Pair<String, String>>()

    private fun tool(tool: AgentTool, permission: Boolean) = object : Tool {
        override val agentTool = tool
        override val description = "d-${tool.name}"
        override val parametersSchema = JsonObject(emptyMap())
        override val requiresPermission = permission
        override val category = ToolCategory.BOOKMARKS
        override suspend fun execute(arguments: JsonObject, context: AgentContext): ToolResult = error("unused")
    }

    private val written = mutableListOf<Pair<String, String>>()
    private val infos = mutableListOf<String>()

    private fun host(
        tools: List<Tool> = emptyList(),
        documentPicker: DocumentPicker = unused(),
        platform: AiHostPlatform = unused(),
        promptFiles: PromptFiles = unused(),
        appScope: AppCoroutineScope? = null,
    ) = AiHost(
        shell = shell,
        strings = strings,
        textShare = object : TextShare {
            override fun shareText(text: String, chooserTitle: String) { shared += text to chooserTitle }
        },
        clipboard = object : ClipboardText {
            override fun read(): String? = error("unused")
            override fun write(label: String, text: String) { written += label to text }
        },
        helpDialogs = unused(),
        documentPicker = documentPicker,
        promptFiles = promptFiles,
        bugReport = unused(),
        platform = platform,
        userNotifierProvider = {
            object : UserNotifier {
                override fun showInfo(message: String, long: Boolean) { infos += message }
                override fun showError(message: String, cause: Throwable?) = error("unused")
            }
        },
        appScopeProvider = { appScope ?: error("unused") },
        aiSettingsProvider = { error("unused") },
        aiSettingsServiceProvider = { error("unused") },
        llmModelServiceProvider = { error("unused") },
        llmProviderServiceProvider = { error("unused") },
        promptServiceProvider = { error("unused") },
        rawLogServiceProvider = { error("unused") },
        documentFilterServiceProvider = { error("unused") },
        toolPermissionServiceProvider = { error("unused") },
        allToolsProvider = { tools },
        toolViewData = { ToolVd(it.agentTool.name, "name-${it.agentTool.name}", it.description, it.requiresPermission, it.category.name) },
    )

    @Test
    fun rawLogShareUsesTextShare() {
        host().shareRawLlmLog(recordId = "r1", workspaceId = null, recordText = "LOG TEXT")
        assertEquals(listOf("LOG TEXT" to strings.shareLabel), shared)
    }

    @Test
    fun rawLogCopyWritesClipboard() {
        host().copyRawLlmLog(recordId = "r1", workspaceId = null, recordText = "LOG TEXT")
        assertEquals(listOf("Raw LLM Log" to "LOG TEXT"), written)
        assertEquals(listOf(strings.rawLlmLogCopied), infos)
    }

    @Test
    fun toolsSplitByPermission() {
        val read = tool(AgentTool.GET_VERSE_CONTENT, permission = false)
        val write = tool(AgentTool.CREATE_BOOKMARK, permission = true)
        val host = host(listOf(read, write))
        assertEquals(listOf(read.agentTool.name), host.readTools.map { it.id })
        assertEquals(listOf(write.agentTool.name), host.writeTools.map { it.id })
    }

    /** #4387: the host can be destroyed while the picker is open; the cancellation is no import error. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCancelledImportShowsNoErrorDialog() = runTest {
        var dialogs = 0
        var pickerOpened = false
        val platform = Proxy.newProxyInstance(
            AiHostPlatform::class.java.classLoader, arrayOf(AiHostPlatform::class.java),
        ) { _, _, _ -> dialogs++ } as AiHostPlatform
        val picker = Proxy.newProxyInstance(
            DocumentPicker::class.java.classLoader, arrayOf(DocumentPicker::class.java),
        ) { _, _, args ->
            pickerOpened = true
            @Suppress("UNCHECKED_CAST")
            val caller = args.last() as Continuation<Any?>
            suspend { awaitCancellation() }.startCoroutineUninterceptedOrReturn(caller)
        } as DocumentPicker
        val host = host(documentPicker = picker, platform = platform)

        val service = Proxy.newProxyInstance(
            PromptService::class.java.classLoader, arrayOf(PromptService::class.java),
        ) { _, _, _ -> MutableStateFlow(false) } as PromptService
        val controller = AiPromptsController(service, this, {}, {}, {})
        AiHost::class.java.getDeclaredField("liveAiPromptsController").apply { isAccessible = true }.set(host, controller)

        val job = launch { host.importPrompts() }
        runCurrent()
        controller.confirmImportMode(ImportMode.EDITABLE)
        runCurrent()
        assertTrue(pickerOpened, "the import never reached the picker")
        job.cancelAndJoin()

        assertEquals(0, dialogs)
    }

    /** #4387: an import runs on in the app scope; a real failure after the host is gone must still be logged. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anImportFailingAfterTheHostIsGoneIsLoggedWithoutADialog() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val logged = mutableListOf<String?>()
        val previousSink = Log.sinkOverride
        Log.sinkOverride = { level, _, _, tr -> if (level == LogLevel.ERROR) logged += tr?.message }
        try {
            var dialogs = 0
            val platform = Proxy.newProxyInstance(
                AiHostPlatform::class.java.classLoader, arrayOf(AiHostPlatform::class.java),
            ) { _, _, _ -> dialogs++ } as AiHostPlatform
            val picker = Proxy.newProxyInstance(
                DocumentPicker::class.java.classLoader, arrayOf(DocumentPicker::class.java),
            ) { _, _, _ ->
                listOf(DocumentRef("file:///prompts.csv"))
            } as DocumentPicker
            val install = CompletableDeferred<Unit>()
            var installStarted = false
            val files = Proxy.newProxyInstance(
                PromptFiles::class.java.classLoader, arrayOf(PromptFiles::class.java),
            ) { _, _, args ->
                @Suppress("UNCHECKED_CAST")
                val caller = args.last() as Continuation<Any?>
                suspend { installStarted = true; install.await() }.startCoroutineUninterceptedOrReturn(caller)
            } as PromptFiles
            val appScope = AppCoroutineScope(SupervisorJob())
            val host = host(documentPicker = picker, platform = platform, promptFiles = files, appScope = appScope)

            val service = Proxy.newProxyInstance(
                PromptService::class.java.classLoader, arrayOf(PromptService::class.java),
            ) { _, _, _ -> MutableStateFlow(false) } as PromptService
            val controller = AiPromptsController(service, this, {}, {}, {})
            AiHost::class.java.getDeclaredField("liveAiPromptsController").apply { isAccessible = true }
                .set(host, controller)

            val job = launch { host.importPrompts() }
            runCurrent()
            controller.confirmImportMode(ImportMode.ADDON)
            runCurrent()
            assertTrue(installStarted, "the import never reached the install")
            job.cancel()
            install.completeExceptionally(IllegalStateException("broken file"))
            job.join()

            assertEquals(listOf<String?>("broken file"), logged)
            assertEquals(0, dialogs)
        } finally {
            Log.sinkOverride = previousSink
            Dispatchers.resetMain()
        }
    }
}
