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
package net.bible.sharedui.desktop.assembly

import net.bible.sharedcore.ui.dialog.toAnswers
import net.bible.android.control.speak.SpeakControl
import net.bible.android.control.speak.SpeakPhrases
import net.bible.android.control.speak.SpeakPlatform
import net.bible.android.control.speak.SpeakSettingsStore
import net.bible.android.control.speak.SpeakSetupProblem
import net.bible.android.view.activity.settings.TextDisplaySettingsServiceImpl
import net.bible.service.llm.agent.AgentPlatform
import net.bible.sharedcore.log.Log
import net.bible.sharedcore.platform.speak.SpeakEngine
import net.bible.sharedcore.platform.speak.SpeakEngineListener
import net.bible.sharedcore.platform.speak.SpeakLanguageResult
import net.bible.sharedcore.readingplan.ReadingPlanSource
import net.bible.sharedcore.platform.desktop.DesktopDeviceSettings
import net.bible.sharedcore.platform.desktop.DesktopPaths
import net.bible.sharedlogic.platform.NightModeState
import net.bible.sharedlogic.platform.SentenceBreaker
import net.bible.sharedui.app.ai.BugReportPlatform
import net.bible.sharedui.app.ports.DebugActions
import net.bible.sharedui.app.ports.NotificationPermission
import net.bible.sharedui.app.ports.SystemScreens
import net.bible.sharedui.app.ports.TextDisplayPlatform
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.dsl.onClose
import net.bible.sharedcore.log.recentLogSnapshot
import net.bible.sharedcore.platform.AppDirectories
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.sharedcore.platform.desktop.DesktopAppEnvironment
import net.bible.sharedcore.platform.files.FileDelivery
import net.bible.sharedcore.platform.files.SaveOrShare
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import net.bible.sharedui.app.ports.ExternalLinks
import net.bible.sharedui.app.ports.ClipboardText
import net.bible.sharedui.desktop.files.DesktopExternalLinks
import net.bible.sharedcore.platform.desktop.files.DesktopFileDelivery
import net.bible.sharedui.assembly.HostStringTableHolder
import net.bible.sharedui.desktop.misc.DesktopBugReport as ConcreteBugReport
import net.bible.sharedui.desktop.misc.DesktopBugReportPlatform
import net.bible.sharedui.desktop.misc.manualSendText
import net.bible.sharedui.desktop.misc.openContainingFolder
import net.bible.sharedcore.settings.SettingsItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.bible.sharedui.desktop.misc.DesktopCrashTracker
import net.bible.sharedui.desktop.update.DesktopUpdatePrompts
import net.bible.sharedui.desktop.update.checksForUpdates
import net.bible.sharedui.desktop.update.desktopBuildNumber
import net.bible.sharedui.desktop.update.detectDistribution
import net.bible.sharedui.settings.DesktopBetaUpdateSetting
import net.bible.sharedui.settings.DesktopUpdateCheckSetting
import net.bible.sharedui.settings.DesktopUiScaleSetting
import net.bible.sharedui.desktop.settings.PersistentDesktopUiScaleSetting
import java.nio.file.Path

// OWNER: plan D3d (desktop misc: night mode, notification permission, system screens, debug actions, bug report, text
// display platform, reading plans, agent platform, bookmark CSV files; the speak/SentenceBreaker no-ops stay no-ops
// because TTS is dropped on desktop).

private const val TAG = "DesktopMiscBindings"

/** Installs crash capture before the database or dependency graph exists. */
fun desktopCrashGate(paths: DesktopPaths): DesktopCrashGate {
    val tracker = DesktopCrashTracker(DesktopDeviceSettings(paths.config.resolve(DESKTOP_DEVICE_SETTINGS_FILE)), paths.data.resolve("logs"))
    tracker.install()
    tracker.onLaunch()
    if (System.getProperty("andbible.debug.startupCrash") == "true" && !tracker.shouldOfferRecovery()) {
        throw IllegalStateException("Deliberate desktop startup crash")
    }
    return DesktopCrashGate(
        recoveryRequired = tracker::shouldOfferRecovery,
        reportBug = { desktopRecoveryBugReport(paths) },
        onStartupReady = tracker::continueStartup,
        onCleanExit = tracker::onCleanExit,
    )
}

/** A startup-failure report must not resolve anything through the possibly absent Koin graph. */
suspend fun desktopRecoveryBugReport(paths: DesktopPaths) {
    net.bible.sharedui.desktop.misc.recoveryBugReport(
        paths.data, System.getProperty("andbible.version")?.takeIf { it.isNotBlank() } ?: "dev",
        ::recentLogSnapshot, net.bible.sharedui.assembly.hostStringTable(
            DesktopUiLanguage.resolve(DesktopDeviceSettings(paths.config.resolve(DESKTOP_DEVICE_SETTINGS_FILE))),
        ).text("report_bug_line_1"),
    ).report(null)
}

class DesktopNightModeAdapter(private val state: net.bible.sharedlogic.platform.desktop.misc.DesktopNightModeState) : DesktopNightModeSource {
    override val nightMode: Boolean get() = state.nightMode
    override val manual: Boolean get() = state.manual
    override fun observeChanges(onChange: () -> Unit): () -> Unit = state.observeChanges(onChange)
}

/**
 * The system light/dark appearance the night mode's "system" choice follows (#4283): skiko's native read (Windows: the
 * `AppsUseLightTheme` registry value; macOS: the effective appearance), polled for changes. Linux has no reliable
 * answer from skiko, so it stays light there, as before.
 */
internal fun desktopSystemAppearance(os: String): net.bible.sharedlogic.platform.desktop.misc.DesktopSystemAppearance =
    if (os.startsWith("Windows", ignoreCase = true) || os.startsWith("Mac", ignoreCase = true)) {
        net.bible.sharedlogic.platform.desktop.misc.PollingSystemAppearance(
            read = { org.jetbrains.skiko.currentSystemTheme == org.jetbrains.skiko.SystemTheme.DARK },
        )
    } else {
        net.bible.sharedlogic.platform.desktop.misc.DesktopSystemAppearance.None
    }

// --- speak: text to speech is dropped on desktop; these bindings exist because common code resolves them.

/** No speech engine: every call is ignored, language support is reported as missing. */
private object NoSpeakEngine : SpeakEngine {
    override fun speakText(text: String, utteranceId: String) = Unit
    override fun playEarcon(earcon: String, volume: Float, utteranceId: String) = Unit
    override fun playSilence(durationMs: Long, utteranceId: String) = Unit
    override fun setLanguage(languageTag: String) = SpeakLanguageResult.NOT_SUPPORTED
    override fun setSpeechRate(rate: Float) = Unit
    override fun flush() = Unit
    override fun stop() = Unit
    override fun shutdown() = Unit
    override val maxSpeechInputLength: Int get() = 1000
}

class DesktopNoSpeakPlatform : SpeakPlatform {
    override val isSupported: Boolean get() = false
    override val maxSpeechInputLength: Int get() = 1000
    override val preferredEnginePackage: String? get() = null
    override fun createEngine(listener: SpeakEngineListener): SpeakEngine = NoSpeakEngine.also { listener.onInit(false) }
    override fun onPrepareForSpeaking() = Unit
    override fun attachMediaControls(control: SpeakControl) = Unit
    override fun detachMediaControls() = Unit
    override fun bringReadingToFront() = Unit
    override fun phrasesFor(languageCode: String) = SpeakPhrases("", "", "", "", "", "", "")
    override fun reportProblem(problem: SpeakSetupProblem) = Unit
    override fun requestAudioFocus(onFocusChange: (gained: Boolean) -> Unit): Boolean = false
    override fun abandonAudioFocus() = Unit
    override fun startPhoneCallMonitoring(onCallStateChanged: (active: Boolean) -> Unit) = Unit
}

class DesktopNoSpeakSettingsStore : SpeakSettingsStore {
    override fun load(): String? = ""
    override fun save(json: String) = Unit
}

/** Sentence boundaries are only used by speech; the whole text is one sentence. */
object DesktopNoSentenceBreaker : SentenceBreaker {
    override fun preceding(text: String, offset: Int): Int = 0
    override fun following(text: String, offset: Int): Int = text.length
}

fun desktopMiscModule(
    uiScaleOverridden: Boolean = false,
    os: String = System.getProperty("os.name").orEmpty(),
    property: (String) -> String? = System::getProperty,
): Module = module {
    val linux = net.bible.sharedcore.platform.desktop.isLinuxDesktop(os)
    if (linux || os.startsWith("Windows", ignoreCase = true)) {
        // WINDOW popups use the JDK's whole-number scale, already fixed before the graph starts.
        val effectivePercent = if (linux && property("compose.layers.type") == "WINDOW") {
            if (property("sun.java2d.uiScale.enabled").equals("false", ignoreCase = true)) 100
            else property("sun.java2d.uiScale")?.toDoubleOrNull()?.let { (it * 100).toInt() } ?: 100
        } else null
        single<DesktopUiScaleSetting> { PersistentDesktopUiScaleSetting(get(), effectivePercent, uiScaleOverridden) }
    }
    single<net.bible.android.control.activity.ActivityReporter> {
        net.bible.android.control.activity.HostActivityReporter(get<AppCoroutineScope>())
    }
    val distribution = detectDistribution(
        System.getenv(), System.getProperty("compose.application.resources.dir"), System.getProperty("jpackage.app-path"),
    )
    val channel = net.bible.sharedui.desktop.update.DesktopChannel.fromReleaseKind(System.getProperty("andbible.releaseKind"))
    val version = System.getProperty("andbible.version") ?: "dev"
    val build = desktopBuildNumber(version)
    if (distribution.checksForUpdates && channel != null && build != null) {
        single<DesktopUpdateCheckSetting>(createdAtStart = true) {
            DesktopUpdatePrompts(get(), get<AppCoroutineScope>(), get(), version, build, channel, get(), get(), get())
        } onClose { (it as? DesktopUpdatePrompts)?.close() }
        if (channel != net.bible.sharedui.desktop.update.DesktopChannel.TEST) {
            single<DesktopBetaUpdateSetting> { (get<DesktopUpdateCheckSetting>() as DesktopUpdatePrompts).offerBeta }
        }
    }
    single<DesktopNightModeSource> {
        DesktopNightModeAdapter(net.bible.sharedlogic.platform.desktop.misc.DesktopNightModeState(get(), desktopSystemAppearance(os)))
    }
    single<NightModeState> { get<DesktopNightModeSource>() }
    single<NotificationPermission> { net.bible.sharedui.desktop.misc.DesktopNotificationPermission() }
    single<SystemScreens> { net.bible.sharedui.desktop.misc.DesktopSystemScreens() }
    single<DebugActions> { net.bible.sharedui.desktop.misc.DesktopDebugActions(get()) }
    single {
        val table = get<HostStringTableHolder>()
        val dialogs = get<AppDialogController>()
        val delivery = get<FileDelivery>()
        val links = get<DesktopExternalLinks>()
        val fileDelivery = get<DesktopFileDelivery>()
        val clipboard = get<ClipboardText>()
        val dirs = get<AppDirectories>()
        ConcreteBugReport(
            directory = Path.of(get<DesktopAppEnvironment>().cacheDir).resolve("reports"),
            version = get<DesktopAppEnvironment>().versionName,
            log = ::recentLogSnapshot,
            deliver = { path, name, subject -> delivery.deliver(path.toString(), name, SaveOrShare.SAVE,
                "application/gzip", "application/gzip", subject, null, table.current.text("bug_report_email_title")) },
            open = links::openAndWait,
            savedPath = { fileDelivery.lastSavedPath },
            instructions = { info ->
                val strings = table.current
                val actions = buildList {
                    add(SettingsItem.Choice("address", strings.text("bug_report_copy_address")))
                    add(SettingsItem.Choice("subject", strings.text("bug_report_copy_subject")))
                    if (info.savedPath != null) {
                        add(SettingsItem.Choice("path", strings.text("bug_report_copy_path")))
                        add(SettingsItem.Choice("folder", strings.text("bug_report_open_folder")))
                    }
                }
                while (true) {
                    val answer = dialogs.await(AppDialogRequest.Options(strings.text("bug_report_manual_title"),
                        strings.manualSendText(info), actions.toAnswers(), strings.text("done"), asActionSheet = false))
                    if (answer !is AppDialogResult.Selected) break
                    when (answer.value) {
                        "address" -> clipboard.write("", info.address)
                        "subject" -> clipboard.write("", info.subject)
                        "path" -> info.savedPath?.let { clipboard.write("", it) }
                        "folder" -> info.savedPath?.let { withContext(Dispatchers.IO) { openContainingFolder(it) } }
                    }
                }
            },
            suggestedSubject = { table.current.fmt("bug_report_subject_suggestion", get<DesktopAppEnvironment>().versionName) },
            attachLine = { table.current.fmt("bug_report_attach_line", it) },
            confirm = { _ ->
                val strings = table.current
                dialogs.await(AppDialogRequest.Confirm(
                    title = null,
                    message = strings.text("bug_report_email_question"),
                    confirmText = strings.text("continue_action"), dismissText = strings.text("cancel"),
                    detail = strings.text("bug_report_desktop_text"),
                )) == AppDialogResult.Ok
            },
            failure = { error ->
                Log.w(TAG, "Report preparation failed", error)
                val strings = table.current
                dialogs.await(AppDialogRequest.Message(null, strings.text("bug_report_prepare_failed"), strings.text("okay")))
            },
            introduction = { table.current.text("report_bug_line_1") },
            crashFile = Path.of(dirs.internalFilesDir.toString()).resolve("logs").resolve("last_crash.txt"),
        )
    }
    single<BugReportPlatform> { DesktopBugReportPlatform(get()) }
    single<DesktopBugReport> { get<ConcreteBugReport>() }
    single<ReadingPlanSource> { net.bible.sharedcore.platform.desktop.misc.DesktopReadingPlanSource() }
    single {
        val table = get<HostStringTableHolder>()
        val window = get<DesktopWindowHandle>()
        net.bible.sharedlogic.platform.desktop.misc.DesktopAgentPlatform(
            get(), get(), get(), { table.current.text(it) }, get(), { window.isFocusedAndVisible },
        )
    } onClose { it?.close() }
    single<AgentPlatform> { get<net.bible.sharedlogic.platform.desktop.misc.DesktopAgentPlatform>() }
    single<TextDisplayPlatform> {
        val window = get<DesktopWindowHandle>()
        net.bible.sharedui.desktop.misc.DesktopTextDisplayPlatform(
            sharedService = { get<TextDisplaySettingsServiceImpl>() },
            windowPixels = { (window.sizeDp.width * window.density).toInt() to (window.sizeDp.height * window.density).toInt() },
        )
    }
    single<DesktopBookmarkCsvFiles> { net.bible.sharedui.desktop.misc.DesktopBookmarkCsvFiles() }
    single<SpeakPlatform> { DesktopNoSpeakPlatform() }
    single<SpeakSettingsStore> { DesktopNoSpeakSettingsStore() }
    single<SentenceBreaker> { DesktopNoSentenceBreaker }
}
