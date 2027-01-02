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

package net.bible.android.view.activity

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import net.bible.android.activity.R
import net.bible.android.activity.databinding.SpinnerBinding
import net.bible.android.control.report.ErrorReportControl
import net.bible.android.control.report.StartupCrashGuard
import net.bible.android.view.activity.backup.BackupNavigation
import net.bible.android.view.activity.base.CrashSafeModeActivity
import net.bible.android.view.activity.base.CustomTitlebarActivityBase
import net.bible.android.view.activity.base.Dialogs
import net.bible.android.view.activity.base.mountAppDialogOverlay
import net.bible.android.view.activity.base.firstTime
import net.bible.android.view.Screen
import net.bible.android.view.ScreenLauncher
import net.bible.service.installzip.InstallZipProgress
import net.bible.sharedcore.event.Subscription
import net.bible.android.view.activity.installzip.composeForwardIntent
import net.bible.android.view.activity.nav.NavHostComposeActivity
import net.bible.android.view.widget.VerseWidgetConfigActivity
import net.bible.service.cloudsync.drivebrowser.OAuthRedirectInbox
import net.bible.service.common.BuildVariant
import net.bible.service.common.CommonUtils
import net.bible.service.common.CommonUtils.checkPoorTranslations
import net.bible.service.db.openAskingOnCorruption
import net.bible.service.db.DatabaseContainer
import net.bible.service.sword.SwordDocumentFacade
import net.bible.service.sword.hasUsableBible
import net.bible.service.sword.unlockLockedBiblesIfNoneUsable
import net.bible.sharedcore.nav.NavRoutes
import net.bible.sharedcore.ui.dialog.AppDialogController
import net.bible.sharedcore.ui.dialog.AppDialogRequest
import net.bible.sharedcore.ui.dialog.AppDialogResult
import org.koin.java.KoinJavaComponent


var comingFromStartupActivity = false

/**
 * Boot only (slice 8 approach A): splash, checks, DB init, crash check, calculator, poor
 * translations, unlock attempt, then [handOff].
 *
 * @author Martin Denham [mjdenham at gmail dot com]
 */
open class StartupActivity : CustomTitlebarActivityBase() {
    private lateinit var spinnerBinding: SpinnerBinding
    private var installProgress: Subscription? = null
    private val dialogs: AppDialogController get() = KoinJavaComponent.get(AppDialogController::class.java)

    override val doNotInitializeApp = true

    /** A Google sign-in was interrupted ([OAuthRedirectOutcome.STALE]) and the calculator is on: said after the PIN. */
    private var signInInterrupted = false

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_SIGN_IN_INTERRUPTED, signInInterrupted)
        super.onSaveInstanceState(outState)
    }

    private fun showSignInInterrupted() =
        Toast.makeText(this, R.string.google_drive_signin_interrupted, Toast.LENGTH_LONG).show()

    private suspend fun checkForExternalStorage(): Boolean {
        var time = 0L
        val delayMillis = 50L
        val timeout = 15000L
        var success = true
        while(Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            delay(delayMillis)
            time += delayMillis;
            if(time > timeout) {
                Log.e(TAG, "waitForBibleView timed out")
                success = false
                break
            }
        }
        if(!success) {
            Dialogs.showMsg2(this@StartupActivity, R.string.no_sdcard_error)
            finish()
        }
        return success
    }

    /**
     * Task 29 (Startup:112): the WebView-too-old warning, raised through [AppDialogController]
     * instead of an `AlertDialog.Builder`. `Ok` -> proceed; `Cancel` (the "Close" button; back/scrim
     * are disabled via `cancellable = false`, same as the old `setCancelable(false)`) -> close the app.
     */
    private suspend fun checkWebView(): Boolean {
        val info = WebViewCompat.getCurrentWebViewPackage(applicationContext)
        Log.i(TAG, "checkWebView: WebView version ${info?.packageName} ${info?.versionName}")

        val request = webViewTooOldRequest(this, info?.packageName, info?.versionName) ?: return true
        return when (dialogs.await(request)) {
            AppDialogResult.Ok -> true
            else -> {
                finish()
                false
            }
        }
    }

    /** Called when the activity is first created.  */
    @SuppressLint("ApplySharedPref")
    override fun onCreate(savedInstanceState: Bundle?) {
        Log.i(TAG, "StartupActivity.onCreate")
        super.onCreate(savedInstanceState)
        // #4176: crash safe mode; the report screen has taken over.
        if (routedAwayAtStart) return
        // A recreate() re-runs onCreate with the same intent: route Google's redirect only on the first creation.
        if (savedInstanceState == null) {
            when (routeOAuthRedirect(intent)) {
                OAuthRedirectOutcome.DELIVERED -> {
                    returnToSignInTask()
                    return
                }
                // The message names the app's sign-in: not before the PIN.
                OAuthRedirectOutcome.STALE -> if (CommonUtils.showCalculator) signInInterrupted = true else showSignInInterrupted()
                OAuthRedirectOutcome.FROM_HISTORY, OAuthRedirectOutcome.NOT_A_REDIRECT -> {}
            }
            if (isInterruptedSignInRestart(intent)) signInInterrupted = true
            if (restartedAsLauncherStart()) return
        } else {
            signInInterrupted = savedInstanceState.getBoolean(EXTRA_SIGN_IN_INTERRUPTED)
        }
        spinnerBinding = SpinnerBinding.inflate(layoutInflater)
        installProgress = InstallZipProgress.messages.subscribeOnMain { spinnerBinding.progressText.text = it }
        if(CommonUtils.isDiscrete) {
            spinnerBinding.imageView.setImageResource(
                R.drawable.ic_calculator_color
            )
            spinnerBinding.splashTitleText.text = getString(R.string.app_name_calculator)
        }
        setContentView(spinnerBinding.root)
        mountAppDialogOverlay()
        supportActionBar!!.hide()

        lifecycleScope.launch {
            if (!checkForExternalStorage()) return@launch
            // With the calculator on, nothing of the app may show before the PIN: the check follows the calculator.
            if(!CommonUtils.showCalculator) {
                ErrorReportControl.checkCrash(this@StartupActivity)
            }
            // fixNightMode() for StartupActivity needs to be here
            if(firstTime) {
                firstTime = false
                delay(250)
                recreate()
                return@launch
            }

            // #4176: "Backup & Restore" from the crash safe mode: before the databases are opened, as in checkCrash.
            // This runs before the calculator, and this activity is exported: see mayOpenBackupFirst.
            val openBackup = intent.getBooleanExtra(CrashSafeModeActivity.EXTRA_OPEN_BACKUP, false)
            intent.removeExtra(CrashSafeModeActivity.EXTRA_OPEN_BACKUP)
            if (openBackup && mayOpenBackupFirst(intent)) BackupNavigation.backupPopup(this@StartupActivity)

            // switch back to ui thread to continue
            postBasicInitialisationControl()
        }
    }

    /**
     * Google's redirect reached the pending browser sign-in: the screen that started it continues there. When this
     * activity was opened in a task of its own (the App Link started from the browser), bring the app's other task,
     * which holds that screen, to the front; never start the reading host here, it would re-route the user.
     */
    private fun returnToSignInTask() {
        try {
            getSystemService(ActivityManager::class.java)?.appTasks
                ?.firstOrNull { it.taskInfo.persistentIdCompat() != taskId }
                ?.moveToFront()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Could not bring the sign-in task to the front", e)
        }
        finish()
    }

    /**
     * #4450: a task keeps the intent that started it as its identity, and Android answers an equal intent by bringing
     * the task to the front without starting anything. In a task started by a link, that link (a shared verse, the verse
     * widget) would do nothing when opened again. Such a start is therefore replaced by a launcher start that carries
     * the link as an extra ([launcherStartFor]); extras are not part of the identity. True when this activity was replaced.
     *
     * The replacement needs a new task: `FLAG_ACTIVITY_CLEAR_TASK` empties a task but leaves its identity as it was.
     */
    private fun restartedAsLauncherStart(): Boolean {
        // A file to install (after the damaged-data question) is no link; it needs its URI grant and its own route.
        if (intent.action != Intent.ACTION_VIEW || screenToReopen(intent, NavRoutes.READING) != null) return false
        // With a live reading host in another task the link goes there, as it is (bootHandoffIntent).
        if (!isTaskRoot || hasAnotherLiveTask()) return false
        startActivity(launcherStartFor(this, intent).apply {
            if (signInInterrupted) putExtra(EXTRA_SIGN_IN_INTERRUPTED, true)
        })
        finishAndRemoveTask()
        return true
    }

    /**
     * Whether another task of the app is live: a caller can force a new one (`FLAG_ACTIVITY_NEW_DOCUMENT`). A screen of
     * the app inside another app's task is not seen. The verse widget's configuration does not count: its task of its
     * own never holds a reading host.
     */
    private fun hasAnotherLiveTask(): Boolean = try {
        getSystemService(ActivityManager::class.java)?.appTasks.orEmpty().map { it.taskInfo }.any {
            it.numActivities > 0 && it.persistentIdCompat() != taskId &&
                it.baseActivity?.className != VerseWidgetConfigActivity::class.java.name
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "Could not read the app's tasks", e)
        true
    }

    @Suppress("DEPRECATION")
    private fun ActivityManager.RecentTaskInfo.persistentIdCompat(): Int =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) taskId else persistentId

    override fun onDestroy() {
        installProgress?.cancel()
        super.onDestroy()
    }

    /**
     * Opens the databases. Damaged user-data files (#4112) are not emptied silently: the user is asked
     * ([ErrorReportControl.showCorruptDatabaseDialog]) and the open is retried after a reset or a restore.
     * False when the user chose to close the app (the activity is finished).
     */
    private suspend fun initializeDatabase(): Boolean {
        val opened = openAskingOnCorruption(
            // #4176: a crash or a native death in the open is a startup crash: the next start offers the report.
            open = { withContext(Dispatchers.IO) { StartupCrashGuard.phase(StartupCrashGuard.PHASE_DATABASES) { DatabaseContainer.openForUse() } } },
            ask = { ErrorReportControl.showCorruptDatabaseDialog(this, it) },
            reset = { withContext(Dispatchers.IO) { DatabaseContainer.resetCorruptDatabases(it) } },
            resetFailed = { ErrorReportControl.showCorruptDatabaseResetFailed(this, it) },
        )
        if (opened == null) finish()
        return opened != null
    }

    private suspend fun postBasicInitialisationControl() = withContext(Dispatchers.Main) {
        val passed = runStartupGates(
            webView = { checkWebView() },
            calculator = { checkCalculator() },
            databases = { initializeDatabase() },
            discreteCrashCheck = {
                if (CommonUtils.showCalculator) ErrorReportControl.checkCrash(this@StartupActivity)
            },
        )
        if (!passed) return@withContext
        if (signInInterrupted) {
            signInInterrupted = false
            showSignInInterrupted()
        }
        if (SwordDocumentFacade.bibles.isEmpty()) {
            Log.i(TAG, "No bibles: the handoff opens the first-run welcome")
            // only show the splash screen if user has no bibles
            if(!checkPoorTranslations(this@StartupActivity)) return@withContext
        } else {
            spinnerBinding.progressText.text = getString(R.string.initializing_app)
        }
        handOff()
    }

    /**
     * The boot handoff (slice 8 §2, §4 gate a). The unlock attempt `gotoMainBibleActivity` made, then the
     * ONE predicate chooses the start route -- READING, or WELCOME (the Compose first-run welcome, which
     * the every-Bible-locked path now joins instead of the deleted classic XML one, M1). Initialising the
     * app belongs to READING only: WELCOME starts uninitialised (spec §3.1 rule 2). `comingFromStartupActivity`
     * is set for both, exactly as before: the host's first `onResume` must not raise the calculator the user
     * has just passed here.
     */
    private fun handOff() {
        lifecycleScope.launch(Dispatchers.Main) {
            unlockLockedBiblesIfNoneUsable(net.bible.service.sword.BookUnlocker { CommonUtils.unlockDocument(this@StartupActivity, it) })
            val route = startRouteForBoot(hasUsableBible())
            if (route == NavRoutes.READING) {
                StartupCrashGuard.phase(StartupCrashGuard.PHASE_INITIALIZE_APP) { CommonUtils.initializeAppCoroutine() }
            }
            comingFromStartupActivity = true
            startActivity(bootHandoffIntent(this@StartupActivity, intent, route))
            finish()
        }
    }

    private suspend fun checkCalculator(): Boolean {
        if(CommonUtils.showCalculator) {
            Log.i(TAG, "Going to Calculator")
            val handlerIntent = ScreenLauncher.intentFor(this, Screen.Calculator)
            while(true) {
                when(awaitIntent(handlerIntent).resultCode) {
                    RESULT_OK -> break
                    RESULT_CANCELED -> {
                        finish()
                        return false
                    }
                }
            }
        }
        return true
    }

    companion object {
        private val TAG = "StartupActivity"
    }
}

/**
 * The startup gates in their one order; false as soon as one of them ends the start (it finished the activity).
 * The calculator (discrete flavour, or `show_calculator`) comes before the databases: nothing of the app, including
 * the damaged-data question (#4112), may show before the PIN, just as the discrete crash check runs after it.
 */
internal suspend fun runStartupGates(
    webView: suspend () -> Boolean,
    calculator: suspend () -> Boolean,
    databases: suspend () -> Boolean,
    discreteCrashCheck: suspend () -> Unit,
): Boolean {
    if (!webView()) return false
    // When enabled, go to the calculator first, even when there are no Bible documents already installed.
    if (!calculator()) return false
    if (!databases()) return false
    discreteCrashCheck()
    return true
}

/** Slice 8 §4 gate (a): the start route, from the one predicate. */
internal fun startRouteForBoot(usable: Boolean): String = if (usable) NavRoutes.READING else NavRoutes.WELCOME

/** What [routeOAuthRedirect] did with the launching intent. */
internal enum class OAuthRedirectOutcome { NOT_A_REDIRECT, DELIVERED, STALE, FROM_HISTORY }

/**
 * Takes Google's Drive sign-in redirect (`https://read.andbible.org/oauth2/drive?...`) out of the launch before it can be
 * read as a verse link. A redirect replayed from Recents is ignored; one with no sign-in waiting for it (the process died
 * while the browser was in front) is [OAuthRedirectOutcome.STALE].
 */
internal fun routeOAuthRedirect(launching: Intent?): OAuthRedirectOutcome {
    if (launching?.action != Intent.ACTION_VIEW || !OAuthRedirectInbox.isOAuthRedirect(launching.data)) {
        return OAuthRedirectOutcome.NOT_A_REDIRECT
    }
    if ((launching.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return OAuthRedirectOutcome.FROM_HISTORY
    val url = launching.dataString ?: return OAuthRedirectOutcome.STALE
    return if (OAuthRedirectInbox.deliver(url)) OAuthRedirectOutcome.DELIVERED else OAuthRedirectOutcome.STALE
}

/**
 * The link [launching] asks to open: a VIEW intent's data, or what [launcherStartFor] carried over from one. Null for a
 * Recents relaunch, which re-delivers the original intent (replaying it would jump back to the old link), and for
 * Google's sign-in redirect.
 */
private fun linkToOpen(launching: Intent?): String? {
    if (launching == null || (launching.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null
    val link = if (launching.action == Intent.ACTION_VIEW) launching.dataString else launching.getStringExtra("openLink")
    return link?.takeUnless { OAuthRedirectInbox.isOAuthRedirect(Uri.parse(it)) }
}

/**
 * The component that starts the app, for an explicit start of [StartupActivity] (which itself is not declared). It is
 * the launcher's, because the only other declared name, [net.bible.android.activity.StartupActivity], is disabled while
 * the standard build shows the calculator icon (`CommonUtils.changeAppIconAndName`).
 */
internal fun startupComponent(context: Context): ComponentName =
    context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
        ?: ComponentName(context, net.bible.android.activity.StartupActivity::class.java)

/**
 * Whether [launching] comes from the web: it opens a web address (in any letter case), or it carries the BROWSABLE
 * category or a selector, which a browser or an in-app web view may pass on with a link of another kind. The app's own
 * recovery start ([damagedDataRecoveryIntent]) copies neither.
 */
private fun isWebLink(launching: Intent): Boolean =
    launching.hasCategory(Intent.CATEGORY_BROWSABLE) || launching.selector != null || launching.action == Intent.ACTION_VIEW &&
        launching.data?.scheme.let { it.equals("http", ignoreCase = true) || it.equals("https", ignoreCase = true) }

/**
 * Whether the crash safe mode's request to open Backup & Restore may be followed, which happens before the calculator.
 * Never with the calculator on: safe mode does not start then, so the request is not its own, and nothing of the app may
 * show before the PIN. Nor for a start from the web, or a Recents relaunch, which would repeat an old request.
 */
private fun mayOpenBackupFirst(launching: Intent): Boolean = !CommonUtils.showCalculator && !isWebLink(launching) &&
    (launching.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

/**
 * The route of the screen that [launching] asks to reopen after the damaged-data question (`damagedDataRecoveryIntent`):
 * the install screen of a shared or opened file (rebuilt from the values read out of the request, so that the host
 * never gets the string as it was sent), or a search when the app starts on [bootRoute] reading. Null for any
 * other route and for a malformed one: [StartupActivity] is exported, so another app can send anything here. Files can
 * come from outside anyway, but not in the discrete build. Null also for a Recents relaunch, which would repeat the
 * request, and for a start from the web ([isWebLink]): the link filter is BROWSABLE and a browser's `intent:` link can
 * add extras, so a tapped link must not choose a screen.
 */
private fun screenToReopen(launching: Intent, bootRoute: String): String? {
    if ((launching.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0 || isWebLink(launching)) return null
    val route = launching.getStringExtra(NavHostComposeActivity.EXTRA_ROUTE) ?: return null
    return when (route.substringBefore('?')) {
        NavRoutes.INSTALL_ZIP_PATTERN.substringBefore('?') ->
            if (BuildVariant.Appearance.isDiscrete) null else rebuiltInstallZipRoute(route)
        NavRoutes.READING_SEARCH_PATTERN.substringBefore('?') ->
            route.takeIf { bootRoute == NavRoutes.READING && runCatching { NavRoutes.readReadingSearch(it) }.isSuccess }
        else -> null
    }
}

/**
 * [route] built again from its install arguments; null when one cannot be decoded. It is parsed behind a prefix as the
 * host's navigation parses it: alone, a ':' further on would end a "scheme" and hide the query.
 */
private fun rebuiltInstallZipRoute(route: String): String? = runCatching {
    val uri = Uri.parse("android-app://androidx.navigation/$route")
    // Every value of a repeated name must decode.
    val files = uri.getQueryParameters(NavRoutes.ARG_INSTALL_URIS).map(NavRoutes::decodeInstallZipUris)
    NavRoutes.installZip(uri.getQueryParameters(NavRoutes.ARG_INSTALL_ACTION).firstOrNull(), files.firstOrNull().orEmpty())
        // A route the app built comes out as it was; one that grows could pass the size limit of an Intent.
        .takeIf { it.length <= route.length }
}.getOrNull()

/** On the launcher start that replaces an interrupted sign-in's redirect; also the key in the saved state. */
private const val EXTRA_SIGN_IN_INTERRUPTED = "net.bible.android.signInInterrupted"

private fun isInterruptedSignInRestart(launching: Intent): Boolean =
    launching.getBooleanExtra(EXTRA_SIGN_IN_INTERRUPTED, false) && !isWebLink(launching) &&
        (launching.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

/** The home screen's start of the app, in a task of its own, carrying the link of [launching] (#4450). */
internal fun launcherStartFor(context: Context, launching: Intent): Intent {
    return Intent.makeMainActivity(startupComponent(context)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        linkToOpen(launching)?.let { putExtra("openLink", it) }
    }
}

/**
 * Reuse the reading host for external links; a WELCOME host keeps the link until a Bible is usable. Google's sign-in
 * redirect is never handed off as a link. A file or search that met damaged data goes on to its own screen.
 */
internal fun bootHandoffIntent(context: Context, launching: Intent?, route: String): Intent {
    val screen = launching?.let { screenToReopen(it, route) }
    if (screen != null) {
        // The copy keeps the shared file and the grant to read it.
        return composeForwardIntent(launching, context)
            .putExtra(NavHostComposeActivity.EXTRA_ROUTE, screen)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply {
                // A link that still waited beside the search. Not for an install: there the data is the file itself.
                if (screen.substringBefore('?') == NavRoutes.READING_SEARCH_PATTERN.substringBefore('?')) {
                    linkToOpen(launching)?.let { putExtra("openLink", it) }
                }
            }
    }
    val handlerIntent = NavHostComposeActivity.intentFor(context, route)
    val link = linkToOpen(launching)
    if (link != null) {
        handlerIntent.putExtra("openLink", link)
        handlerIntent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    } else {
        handlerIntent.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return handlerIntent
}

/** Task 29: the lowest WebView major version `checkWebView` accepts without warning. */
internal const val MINIMUM_WEBVIEW_MAJOR_VERSION = 83 // tested with Android Emulator API 30 and looks to function OK

/**
 * Task 29: `checkWebView`'s branch-mapping, extracted so it is testable without a `StartupActivity`
 * (run-1 note: `StartupActivity` could not be built under Robolectric) -- pure given [packageName] /
 * [versionName] (as read from `WebViewCompat.getCurrentWebViewPackage`) and a [context] to resolve
 * strings. `null` means "proceed silently": Huawei's WebView does not follow Chromium version
 * numbering, and an unparseable [versionName] can't be checked -- both matched the old code's early
 * `return true`. Otherwise, the same [R.string.old_webview] HTML message (rendered by `AbHtmlText`,
 * so no `htmlToSpan` conversion is needed here) as a non-cancellable `Confirm`.
 */
internal fun webViewTooOldRequest(context: Context, packageName: String?, versionName: String?): AppDialogRequest.Confirm? {
    if (packageName == "com.huawei.webview") return null
    val versionNum = versionName?.split(".")?.first()?.split(" ")?.first()?.toIntOrNull() ?: return null
    if (versionNum >= MINIMUM_WEBVIEW_MAJOR_VERSION) return null

    val playUrl = "https://play.google.com/store/apps/details?id=$packageName"
    val playLink = "<a href=\"$playUrl\">${context.getString(R.string.play)}</a>"
    val msg = context.getString(
        R.string.old_webview, versionName, MINIMUM_WEBVIEW_MAJOR_VERSION.toString(), context.getString(if (CommonUtils.isDiscrete) R.string.app_name_calculator else R.string.app_name_medium), playLink,
    )
    return AppDialogRequest.Confirm(
        title = context.getString(R.string.old_webview_question),
        message = msg,
        confirmText = context.getString(R.string.proceed_anyway),
        dismissText = context.getString(R.string.close),
        cancellable = false,
    )
}
