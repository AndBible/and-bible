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
package net.bible.android.view.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.bible.android.control.widget.VerseCandidates
import net.bible.android.control.widget.VerseWidgetConfig
import net.bible.android.control.widget.VerseWidgetSources
import net.bible.android.view.Screen
import net.bible.android.view.ScreenLauncher
import net.bible.android.view.util.locale.LocaleHelper
import net.bible.service.common.CommonUtils
import net.bible.sharedui.AbAppTheme
import org.koin.mp.KoinPlatform
import kotlin.random.Random

/**
 * Configuration of a Verse widget: opened by the launcher when the widget is placed (and, API 31+, when it is
 * reconfigured) and by a tap on a widget that has no verse to show. A translucent host for [VerseWidgetConfigScreen].
 */
class VerseWidgetConfigActivity : ComponentActivity() {
    private var options by mutableStateOf<VerseConfigOptions?>(null)
    internal val optionsLoaded: Boolean get() = options != null
    private var existing: VerseWidgetConfig? = null
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    /** False while the calculator is on and its PIN has not been given (#4176): no options are loaded or shown. */
    private var unlocked = false
    private var askingPin = false
    private var loading: Job? = null
    private val askPin = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        askingPin = false
        if (it.resultCode == Activity.RESULT_OK) {
            unlocked = true
            loadOptions()
        } else finish()
    }

    /** Follows the in-app language, like [net.bible.android.view.activity.base.ActivityBase]. */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.localized(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // #4176: crash safe mode; nothing of the app is initialised.
        if (net.bible.android.view.activity.base.CrashSafeModeActivity.routeIfSafeMode(this)) return
        appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out must leave the widget unplaced.
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || !isVerseWidget(appWidgetId)) { finish(); return }
        existing = VerseWidgetConfigStore.load(this, appWidgetId)
        setContent {
            AbAppTheme {
                options?.let { o ->
                    VerseWidgetConfigScreen(
                        options = o, existing = existing, newSeed = Random.nextLong(),
                        onSave = ::save, onCancel = { finish() },
                    )
                }
            }
        }
        unlocked = !CommonUtils.showCalculator || savedInstanceState?.getBoolean(STATE_UNLOCKED) == true
        askingPin = savedInstanceState?.getBoolean(STATE_ASKING_PIN) == true
        if (unlocked) loadOptions()
    }

    override fun onStart() {
        super.onStart()
        if (unlocked || askingPin || isFinishing) return
        askingPin = true
        askPin.launch(ScreenLauncher.intentFor(this, Screen.Calculator))
    }

    /** Left with the calculator on: the PIN is asked again on return, as on the app's other screens; a rotation keeps it. */
    override fun onStop() {
        super.onStop()
        if (!unlocked || isChangingConfigurations || !CommonUtils.showCalculator) return
        unlocked = false
        loading?.cancel()
        options = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Before Android 9 this runs before onStop.
        outState.putBoolean(STATE_UNLOCKED, unlocked && isChangingConfigurations)
        outState.putBoolean(STATE_ASKING_PIN, askingPin)
    }

    private fun loadOptions() {
        loading = lifecycleScope.launch {
            val ok = withContext(Dispatchers.Main.immediate) { CommonUtils.initializeAppForHeadlessEntry() }
            if (!ok) { finish(); return@launch }
            // Resolve on Main (main-bound singletons, #4175); only the reads run on IO.
            val koin = KoinPlatform.getKoin()
            val candidates = koin.get<VerseCandidates>()
            val sources = koin.get<VerseWidgetSources>()
            options = withContext(Dispatchers.IO) {
                val default = candidates.defaultBible()
                VerseConfigOptions(
                    labels = candidates.labels(),
                    bibles = candidates.bibles(),
                    defaultBible = default,
                    hasReadingPlan = default != null && sources.readingPlanPassage(default) != null,
                )
            }
        }
    }

    /** Only a Verse widget is configured here; a launcher or another app could send any id. */
    private fun isVerseWidget(id: Int): Boolean =
        AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.className == VerseWidgetReceiver::class.java.name

    private fun save(config: VerseWidgetConfig) {
        VerseWidgetConfigStore.save(this, appWidgetId, config)
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        val app = applicationContext
        val id = appWidgetId
        // Draw it at once; the activity may be gone before the update finishes, so use the app scope.
        KoinPlatform.getKoin().get<net.bible.sharedcore.platform.AppCoroutineScope>().launch {
            runCatching { VerseGlanceWidget().update(app, GlanceAppWidgetManager(app).getGlanceIdBy(id)) }
        }
        finish()
    }

    private companion object {
        const val STATE_UNLOCKED = "unlocked"
        const val STATE_ASKING_PIN = "askingPin"
    }
}
