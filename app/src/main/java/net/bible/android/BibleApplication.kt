/*
 * Copyright (c) 2020-2026 Martin Denham, Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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

package net.bible.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.launch
import net.bible.android.view.widget.WidgetUpdater
import net.bible.sharedcore.platform.AppCoroutineScope
import androidx.core.app.NotificationCompat
import net.bible.service.db.AndroidDatabaseHost
import net.bible.service.db.DatabaseContainer
import net.bible.service.db.openSqlite
import net.bible.service.db.queryRows
import net.bible.android.activity.R
import net.bible.android.activity.SpeakWidgetManager

import net.bible.android.control.event.UserMessage
import net.bible.android.control.event.UserMessages
import net.bible.sharedcore.event.Subscription
import net.bible.android.control.report.BugReport
import net.bible.android.control.report.StartupCrashGuard
import net.bible.android.control.speak.SpeakTransportServiceImpl
import net.bible.android.view.activity.base.CurrentActivityHolder
import net.bible.android.view.activity.base.ErrorActivity
import net.bible.android.view.util.locale.LocaleHelper
import net.bible.android.view.util.locale.firstLocale
import net.bible.service.cloudsync.SYNC_NOTIFICATION_CHANNEL
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.service.device.ScreenSettings
import net.bible.service.device.ProgressNotificationManager
import net.bible.service.device.ProgressNotificationManager.Companion.PROGRESS_NOTIFICATION_CHANNEL
import net.bible.service.device.speak.SPEAK_NOTIFICATIONS_CHANNEL
import net.bible.service.device.speak.TextToSpeechNotificationManager
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.SwordEnvironmentInitialisation

import org.crosswire.common.util.Language
import org.crosswire.common.util.PropertyMap
import org.crosswire.jsword.index.BookIndexer
import org.crosswire.common.util.KLocale
import org.crosswire.common.util.toKLocale
import org.crosswire.jsword.internationalisation.LocaleProvider
import org.koin.android.ext.koin.androidContext
import net.bible.sharedlogic.startup.SharedAppStartup
import net.bible.sharedlogic.startup.StartupHooks
import java.util.Locale

object MyLocaleProvider: net.bible.service.sword.OverridableLocaleProvider {
    /**
     * Allow hardcoding exceptions for JSword locales, as
     * it does not support all Android locale variants.
     */
    override fun getUserLocale(): KLocale {
        this.override?.run { return this }
        val default = Locale.getDefault()
        if(default.language == "sr" && default.script == "Latn") {
            return KLocale("sr", "LT")
        }
        return default.toKLocale()
    }

    override var override: KLocale? = null
}

private const val ERROR_NOTIFICATION_CHANNEL = "generic-notifications"
private const val GENERIC_NOTIFICATION_ID=3
private const val SYNC_ERROR_REQUEST_CODE = 4266
const val AI_AGENT_NOTIFICATION_CHANNEL = "ai-agent-notifications"

/** Main AndBible application singleton object
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
open class BibleApplication : Application() {
    init {
        // save to a singleton to allow easy access from anywhere
        application = this
    }

    /**
     * The default theme for unset workspace colours: `BuildConfig.DEFAULT_THEME_PROPOSAL`
     * (blank = the shipped default, INK, unless built with -PdefaultThemeProposal=...). Debug builds
     * also honour the system property `debug.andbible.theme_proposal` (`adb shell setprop ...`, then
     * restart the app) so one APK can be screenshotted with every proposal; a video-look build
     * ignores that property ([net.bible.sharedui.theme.DefaultThemeProposal.resolve]).
     */
    private fun resolveDefaultThemeProposal(): net.bible.sharedui.theme.DefaultThemeProposal {
        val debuggable = net.bible.android.activity.BuildConfig.DEBUG
        val debugOverride = if (debuggable) runCatching {
            @SuppressLint("PrivateApi")
            val sp = Class.forName("android.os.SystemProperties")
            sp.getMethod("get", String::class.java).invoke(null, "debug.andbible.theme_proposal") as String?
        }.getOrNull() else null
        return net.bible.sharedui.theme.DefaultThemeProposal.resolve(
            buildValue = net.bible.android.activity.BuildConfig.DEFAULT_THEME_PROPOSAL,
            debugOverride = debugOverride,
            debuggable = debuggable,
            videoLook = net.bible.service.common.VideoLook.enabled,
        )
    }

    private var userMessagesSubscription: Subscription? = null

    open val isRunningTests: Boolean = false

    private val appStateSharedPreferences: SharedPreferences
        get() = getSharedPreferences(saveStateTag, Context.MODE_PRIVATE)

    @SuppressLint("ApplySharedPref")
    override fun onCreate() {
        if (StartupCrashGuard.safeMode) {
            // #4176: the last start crashed. Initialise nothing (Koin, Sword, databases, sync): every activity hands
            // over to CrashSafeModeActivity, which offers the report and starts a new process afterwards.
            Log.w(TAG, "BibleApplication:onCreate in crash safe mode, AndBible version ${net.bible.android.activity.BuildConfig.VERSION_NAME}")
            super.onCreate()
            return
        }
        // #4176: a provider the crash safe mode switched off is on again, but this process started without it.
        StartupCrashGuard.markStep("reenabled-providers")
        StartupCrashGuard.installReenabledProviders(this)
        StartupCrashGuard.markStep("database-host")
        DatabaseContainer.installHost(AndroidDatabaseHost(this))
        Log.i(TAG, "BibleApplication:onCreate, AndBible version ${CommonUtils.applicationVersionName} running on API ${Build.VERSION.SDK_INT}")
        super.onCreate()
        // Before any Compose host is created: every Compose root then honours "Disable animations".
        StartupCrashGuard.markStep("compose")
        net.bible.android.view.compose.AppWindowRecomposer.install()
        net.bible.sharedui.theme.activeDefaultThemeProposal = resolveDefaultThemeProposal()
        net.bible.android.view.compose.SystemDynamicColors.install(this)
        StartupCrashGuard.markStep("temporary-files")
        CommonUtils.tmpDir.deleteRecursively()
        val defaultExceptionHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // #4176: whatever fails here, the crash still reaches the early handler (StartupCrashGuard) and the system.
            try {
                val crashTime = System.currentTimeMillis()
                BugReport.saveScreenshot()
                Log.e(TAG, "App crashed due to exception", e)
                BugReport.saveLogcat()
                BugReport.saveStackTrace(e)
                BugReport.saveCrashData()

                val numCrashed = CommonUtils.realSharedPreferences.getInt("app-crashed-count", 0)
                CommonUtils.realSharedPreferences.edit().putInt("app-crashed-count", numCrashed + 1).commit()

                if(numCrashed == 0) {
                    CommonUtils.realSharedPreferences.edit().putLong("app-crashed-time", crashTime).commit()
                }
                // Settings writes still queued in the store would die with the process. Bounded: never hang a dying app.
                DatabaseContainer.flushSettingsBeforeExit(timeoutMs = 2_000)
            } catch (handlerError: Throwable) {
                Log.e(TAG, "Crash handler failed", handlerError)
            } finally {
                defaultExceptionHandler?.uncaughtException(t, e)
            }
        }
        StartupCrashGuard.markStep("user-messages")
        userMessagesSubscription = UserMessages.messages.subscribeOnMain { message ->
            when (message) {
                is UserMessage.Toast -> showToast(message)
                is UserMessage.ErrorNotification -> showErrorNotification(message)
            }
        }
        StartupCrashGuard.markStep("jsword-environment")
        SharedAppStartup.installEnvironment(
            PropertyMap().apply {
                resources.openRawResource(R.raw.repositories).use { org.crosswire.common.util.PropertyMapJvm.load(this, it) }
            },
            MyLocaleProvider,
        )

        StartupCrashGuard.markStep("sqlite")
        logSqliteVersion()

        SharedAppStartup.start(
            StartupHooks(
                // This must be done before accessing JSword to prevent default folders being used
                initialiseJSwordFolders = SwordEnvironmentInitialisation::initialiseJSwordFolders,
                koinModules = { listOf(net.bible.android.control.coreModule) },
                koinAppDeclaration = { androidContext(this@BibleApplication) },
                reportJSwordError = SwordEnvironmentInitialisation::reportJSwordError,
                isSwordLoaded = { SwordEnvironmentInitialisation.isLoaded },
                onStep = StartupCrashGuard::markStep,
            )
        )

        // some changes may be required for different versions
        StartupCrashGuard.markStep("upgrade-preferences")
        upgradeSharedPreferences()

        // initialise link to Android progress control display in Notification bar
        StartupCrashGuard.markStep("progress-notifications")
        ProgressNotificationManager.instance.initialise()

        // various initialisations required every time at app startup

        StartupCrashGuard.markStep("night-mode")
        CommonUtils.realSharedPreferences.registerOnSharedPreferenceChangeListener(localeListener)
        ScreenSettings.observeNightModePreference()
        StartupCrashGuard.markStep("notification-channels")
        createChannels()
        // #4176: the application's part of the start is done (the activities mark their own phases).
        StartupCrashGuard.clearPhase()
    }

    /**
     * Never called on a device; Robolectric calls it after each test. Cancel this application's
     * presenter so the process-global [UserMessages] stream cannot keep it alive and presenting.
     */
    override fun onTerminate() {
        userMessagesSubscription?.cancel()
        userMessagesSubscription = null
        ScreenSettings.stopObservingNightModePreference()
        super.onTerminate()
    }

    private fun showToast(message: UserMessage.Toast) {
        val duration = if (message.long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
        val textId = message.textId
        val text = if (textId != null) getString(textId) else message.text ?: ""
        val context = CurrentActivityHolder.currentActivity ?: return
        if ((context as? Activity)?.isFinishing == true) return
        try {
            Toast.makeText(context, text, duration).show()
        } catch (e: Exception) {
            Log.e(TAG, "Error in showing toast $text", e)
        }
    }

    /**
     * Records the error as a failed row (of the notification's kind) for the activity list (#4007), whatever the
     * preference says, so turning the menu on later shows it. Never lets the list break error reporting.
     */
    private fun recordForActivityList(message: UserMessage.ErrorNotification) =
        net.bible.android.control.activity.recordErrorNotification(
            { org.koin.mp.KoinPlatform.getKoinOrNull()?.getOrNull<net.bible.android.control.activity.SyncActivitySource>() },
            message,
        ) { getString(it ?: R.string.error_occurred) }

    private fun showErrorNotification(message: UserMessage.ErrorNotification) {
        if(BuildVariant.Appearance.isDiscrete) return

        recordForActivityList(message)

        val current = CurrentActivityHolder.currentActivity
        if (!message.background && message.kind == net.bible.android.control.activity.ActivityKind.SYNC &&
            current != null && !current.isFinishing && !current.isDestroyed
        ) {
            val text = message.text ?: getString(message.textId ?: R.string.error_occurred)
            if (message.showReportButton) {
                net.bible.android.view.activity.base.Dialogs.showErrorMsg(text, null as Exception?)
            } else {
                net.bible.android.view.activity.base.Dialogs.showErrorMsg(text)
            }
            return
        }

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val intent = Intent(this@BibleApplication, ErrorActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(this@BibleApplication, 0, intent, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val action = NotificationCompat.Action.Builder(
            android.R.drawable.ic_dialog_alert,
            getString(R.string.report),
            pendingIntent
        ).build()

        val builder = NotificationCompat.Builder(this@BibleApplication, ERROR_NOTIFICATION_CHANNEL)
        builder
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(false)
            .setContentTitle(getString(R.string.error_occurred))

        // The report screen has no PIN gate of its own.
        if(message.showReportButton && !CommonUtils.showCalculator) {
            builder.addAction(action)
        }

        if(message.text != null) {
            builder
                .setContentText(message.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message.text))
        } else {
            val msg = getString(message.textId?: R.string.error_occurred)
            builder
                .setContentText(msg)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
        }

        builder.setSmallIcon(R.drawable.ic_ichtys)
        syncErrorContentIntent(message)?.let { builder.setContentIntent(it).setAutoCancel(true) }

        val notification = builder.build()
        notificationManager.notify(GENERIC_NOTIFICATION_ID, notification)
    }

    /**
     * A sync error notification opens the sync settings when tapped: that is where the user fixes a sign-in that needs
     * them (#4266). Other errors keep no content intent.
     */
    @androidx.annotation.VisibleForTesting
    internal fun syncErrorContentIntent(message: UserMessage.ErrorNotification): PendingIntent? {
        if (message.kind != net.bible.android.control.activity.ActivityKind.SYNC) return null
        // Through the calculator's PIN gate when the disguise is on, like every other notification tap.
        val intent = net.bible.service.device.notificationActivityIntent(this,
            net.bible.android.view.ScreenLauncher.intentFor(this, net.bible.android.view.Screen.SyncSettings))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, SYNC_ERROR_REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    var sqliteVersion = ""

    private fun logSqliteVersion() {
        try {
            // The bundled SQLite: what openSqlite uses, and (from D1 Task 17) Room too.
            openSqlite(":memory:").use { db ->
                db.queryRows("select sqlite_version() AS sqlite_version") { it.getText(0) }.forEach { sqliteVersion += it }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Couldn't figure out SQLite version due to error: ", e)
        }
        Log.i(TAG, "SQLite version: $sqliteVersion")
    }

    /** Fix batch 5 §1.2: the Application's own Resources follow `locale_pref` live -- no process restart. */
    @Volatile private var uiResources: Resources? = null
    private var lastFontScale = 1f
    private var lastNightMode = 0

    override fun getResources(): Resources = uiResources ?: super.getResources()

    /**
     * Override locale.  If user has selected a different ui language to the devices default language
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        lastFontScale = newBase.resources.configuration.fontScale
        lastNightMode = newBase.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        // #4176: before the content providers (androidx.startup, WorkManager, ...) and onCreate, so that a crash there
        // is recorded and the next start can offer the report. Tests keep the JVM's handler.
        if (!isRunningTests) StartupCrashGuard.install(newBase)
        // C5: application.applicationContext is not usable yet; read the preference off newBase.
        StartupCrashGuard.markStep("ui-locale")
        applyUiLocale(LocaleHelper.getOverrideLanguage(newBase), refresh = false)
        // #4403: after this method the framework installs the content providers, then calls onCreate.
        StartupCrashGuard.markStep("content-providers")
    }

    /**
     * The snapshot in [uiResources] carries the configuration (orientation, density, ...) it was built
     * from, so a system configuration change rebuilds it -- otherwise it would go stale.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyUiLocale(LocaleHelper.getOverrideLanguage(baseContext), refresh = false)
        val nightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (newConfig.fontScale != lastFontScale || nightMode != lastNightMode) {
            lastFontScale = newConfig.fontScale
            // Widget colours that are fixed when drawn: all of them before Android 12, the Speak widgets' bar on every version.
            lastNightMode = nightMode
            // A running Glance session reads fontScale on composition, but needs an explicit redraw request.
            org.koin.mp.KoinPlatform.getKoinOrNull()?.get<AppCoroutineScope>()?.launch {
                runCatching { WidgetUpdater.refreshAll(this@BibleApplication) }
            }
        }
    }

    /** Held in a field: SharedPreferences keeps listeners weakly. */
    private val localeListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        // key == null is what Editor.clear() reports on API 30+
        if (key == "locale_pref" || key == null) applyUiLocale(prefs.getString("locale_pref", "") ?: "")
    }

    fun applyUiLocale(language: String, refresh: Boolean = true) {
        val locale = LocaleHelper.uiLocaleFor(language)
        Locale.setDefault(locale)
        uiResources = if (language.isEmpty()) null else {
            val c = Configuration(baseContext.resources.configuration).apply { setLocale(locale) }
            val res = baseContext.createConfigurationContext(c).resources
            // Self-heal: a cached Resources for an equal override can come back with a locale a configuration
            // update clobbered (Robolectric does this; the platform merges overrides, so it never triggers there).
            if (res.configuration.firstLocale != locale) {
                @Suppress("DEPRECATION")
                res.updateConfiguration(c, res.displayMetrics)
            }
            res
        }
        if (refresh) {
            createChannels() // re-creating an existing channel id renames it
            // The speak widget and the TTS notification resolve their reset title on demand (F114);
            // re-draw what is showing.
            SpeakWidgetManager.instance?.refreshTexts()
            TextToSpeechNotificationManager.refreshInstanceForLocale()
            // The in-app transport bar caches its (localized) status text; rebuild it.
            SpeakTransportServiceImpl.instance?.refreshForLocale()
        }
    }

    private fun upgradeSharedPreferences() {
        val prefs = CommonUtils.realSharedPreferences
        val prevInstalledVersion = prefs.getInt("version", -1)
        val newInstall = prevInstalledVersion == -1

        val editor = prefs.edit()
        if (prevInstalledVersion < CommonUtils.applicationVersionNumber && !newInstall) {
            // there was a problematic Chinese index architecture before ver 24 so delete any old indexes
            if (prevInstalledVersion < 24) {
                Log.i(TAG, "Deleting old Chinese indexes")
                val chineseLanguage = Language("zh")

                val books = SwordDocumentFacade.documents
                for (book in books) {
                    if (chineseLanguage == book.language) {
                        try {
                            val bookIndexer = BookIndexer(book)
                            // Delete the book, if present
                            if (bookIndexer.isIndexed) {
                                Log.i(TAG, "Deleting index for " + book.initials)
                                bookIndexer.deleteIndex()
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error deleting index", e)
                        }

                    }
                }
            }
            // clear old split screen config because it has changed a lot
            if (prevInstalledVersion < 154) {
                editor.remove("screen1_weight")
                editor.remove("screen2_minimized")
                editor.remove("split_screen_pref")
            }

            // clear setting temporarily used for window state
            if (prevInstalledVersion < 157) {
                val appPrefs = appStateSharedPreferences
                if (appPrefs.contains("screenStateArray")) {
                    Log.i(TAG, "Removing screenStateArray")
                    appPrefs.edit()
                            .remove("screenStateArray")
                            .apply()
                }
            }
        }

        if(prevInstalledVersion <= 350 && !newInstall) {
            val oldPrefValue = appStateSharedPreferences.getBoolean("night_mode_pref", false)
            val pref2value = appStateSharedPreferences.getString("night_mode_pref2", "false")
            val pref3value = when(pref2value) {
                "true" -> "manual"
                "false" -> "manual"
                "automatic" -> "automatic"
                else -> "manual"
            }
            val prefValue = when(pref2value) {
                "automatic" -> oldPrefValue
                "true" -> true
                "false" -> false
                else -> oldPrefValue
            }
            editor.putBoolean("night_mode_pref", prefValue).apply()
            editor.putString("night_mode_pref3", pref3value).apply()
        }

        keepNightModeOnUpgrade(prefs, newInstall)

        Log.i(TAG, "Finished all Upgrading")
        editor.putInt("version", CommonUtils.applicationVersionNumber).apply()
    }

    open fun getLocalizedResources(language: String): Resources {
        val app = application
        val oldConf = app.resources.configuration
        val newConf = Configuration(oldConf)
        newConf.setLocale(Locale(language))
        return app.createConfigurationContext(newConf).resources
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (BuildVariant.Appearance.isDiscrete) {
                CommonUtils.createDiscreteNotificationChannel()
            } else {
                val errorChannel = NotificationChannel(
                    ERROR_NOTIFICATION_CHANNEL,
                    getString(R.string.error_notification_channel_name), NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                notificationManager.createNotificationChannel(errorChannel)

                val speakChannel = NotificationChannel(
                    SPEAK_NOTIFICATIONS_CHANNEL,
                    getString(R.string.notification_channel_tts_status), NotificationManager.IMPORTANCE_LOW
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                notificationManager.createNotificationChannel(speakChannel)

                val syncChannel = NotificationChannel(
                    SYNC_NOTIFICATION_CHANNEL,
                    getString(R.string.cloud_sync_title), NotificationManager.IMPORTANCE_NONE
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                notificationManager.createNotificationChannel(syncChannel)

                val progressChannel = NotificationChannel(
                    PROGRESS_NOTIFICATION_CHANNEL,
                    getString(R.string.notification_channel_progress_status), NotificationManager.IMPORTANCE_LOW
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                notificationManager.createNotificationChannel(progressChannel)

                val aiAgentChannel = NotificationChannel(
                    AI_AGENT_NOTIFICATION_CHANNEL,
                    getString(R.string.ai_agent_notification_channel_name), NotificationManager.IMPORTANCE_LOW
                ).apply {
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                }
                notificationManager.createNotificationChannel(aiAgentChannel)
            }
        }
    }

    companion object {
        // The SharedPreferences FILE name this has always used (it was MainBibleActivity's). Renaming it would orphan every user's saved state.
        private const val saveStateTag = "MainBibleActivity"

        lateinit var application: BibleApplication
            private set

        private const val TAG = "BibleApplication"
    }
}
