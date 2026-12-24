package net.bible.android

import android.content.res.Configuration
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import net.bible.android.view.widget.placeWidget
import net.bible.sharedcore.platform.AppCoroutineScope
import net.bible.test.KoinFactorySnapshot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

/** A system font-size change must request fresh RemoteViews, even without a SpeakWidgetManager. */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = TestBibleApplication::class, sdk = [TEST_SDK],
    shadows = [WidgetFontScaleChangeTest.WidgetUpdates::class],
    instrumentedPackages = ["androidx.glance.appwidget.GlanceAppWidgetKt"],
)
class WidgetFontScaleChangeTest {
    /** Stop at the external Glance/WorkManager boundary, not at our application's coroutine launch. */
    @org.robolectric.annotation.Implements(
        className = "androidx.glance.appwidget.GlanceAppWidgetKt", isInAndroidSdk = false,
    )
    class WidgetUpdates {
        companion object {
            val requested = mutableListOf<Class<*>>()

            @JvmStatic
            @org.robolectric.annotation.Implementation
            fun updateAll(
                widget: androidx.glance.appwidget.GlanceAppWidget,
                context: android.content.Context,
                continuation: kotlin.coroutines.Continuation<Unit>,
            ): Any {
                requested += widget.javaClass
                return Unit
            }
        }
    }

    /** Counts the redraws a switch to dark mode asks for. */
    private fun redrawsOfANightSwitch(): Int {
        val app = BibleApplication.application
        val koin = KoinPlatform.getKoin()
        val original = KoinFactorySnapshot.of<AppCoroutineScope>(koin)
        var launched = 0
        val scope = AppCoroutineScope(SupervisorJob() + object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { launched++ }
        })
        val override = module { single<AppCoroutineScope> { scope } }
        koin.loadModules(listOf(override))
        fun configure(night: Int) = app.onConfigurationChanged(Configuration(app.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        })
        try {
            configure(Configuration.UI_MODE_NIGHT_NO)
            launched = 0
            configure(Configuration.UI_MODE_NIGHT_YES)
            configure(Configuration.UI_MODE_NIGHT_YES)
            return launched
        } finally {
            configure(Configuration.UI_MODE_NIGHT_NO)
            koin.unloadModules(listOf(override))
            original.restore()
        }
    }

    /** Before Android 12 a drawing has fixed colours: rows fetched after the switch would not match the card. */
    @Config(sdk = [30])
    @Test fun aNightSwitchRedrawsTheWidgetsOnOlderAndroid() = assertEquals(1, redrawsOfANightSwitch())

    /** The launcher resolves most colours from Android 12 on, but the Speak widgets' progress bar is a bitmap. */
    @Test fun aNightSwitchRedrawsTheWidgets() = assertEquals(1, redrawsOfANightSwitch())

    @Test fun fontScaleChangesRequestOneWidgetUpdateButOtherConfigurationChangesDoNot() {
        val app = BibleApplication.application
        val koin = KoinPlatform.getKoin()
        val original = KoinFactorySnapshot.of<AppCoroutineScope>(koin)
        val pending = mutableListOf<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { pending += block }
        }
        val scope = AppCoroutineScope(SupervisorJob() + dispatcher)
        val override = module { single<AppCoroutineScope> { scope } }
        koin.loadModules(listOf(override))
        WidgetUpdates.requested.clear()
        val listening = net.bible.android.view.widget.ListeningListWidget
        val originalUpdate = listening.updateAll
        val originalRedraw = net.bible.android.view.widget.WidgetUpdater.redraw
        net.bible.android.view.widget.WidgetUpdater.redraw = { widget, _, _ -> WidgetUpdates.requested += widget.javaClass }
        app.placeWidget(1, net.bible.android.activity.SpeakWidgetManager.LargeSpeakControlWidget::class.java)
        app.placeWidget(2, net.bible.android.activity.SpeakWidgetManager.SpeakTextControlWidget::class.java)
        listening.updateAll = { WidgetUpdates.requested += listening.javaClass }
        try {
            val config = Configuration(app.resources.configuration)
            app.onConfigurationChanged(config)
            assertEquals("unchanged font scale needs no redraw", 0, pending.size)
            config.fontScale = 1.3f
            app.onConfigurationChanged(config)
            assertEquals("font scale change must enqueue a widget redraw", 1, pending.size)
            app.onConfigurationChanged(Configuration(config).apply { orientation = Configuration.ORIENTATION_LANDSCAPE })
            assertEquals("repeated scale and orientation changes need no duplicate redraw", 1, pending.size)
            config.fontScale = 1f
            app.onConfigurationChanged(config)
            assertEquals("returning to the original scale must redraw too", 2, pending.size)
            while (pending.isNotEmpty()) pending.removeAt(0).run()
            val allWidgets = listOf<Class<*>>(
                net.bible.android.view.widget.SpeakGlanceWidget::class.java,
                net.bible.android.view.widget.SpeakTextGlanceWidget::class.java,
                net.bible.android.view.widget.ListeningListWidget::class.java,
                net.bible.android.view.widget.VerseGlanceWidget::class.java,
            )
            assertEquals("both scale changes request all four widget updates", allWidgets + allWidgets, WidgetUpdates.requested)
        } finally {
            listening.updateAll = originalUpdate
            net.bible.android.view.widget.WidgetUpdater.redraw = originalRedraw
            scope.cancel()
            while (pending.isNotEmpty()) pending.removeAt(0).run()
            koin.unloadModules(listOf(override))
            original.restore()
            WidgetUpdates.requested.clear()
        }
    }
}
