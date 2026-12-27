package net.bible.android.view.widget

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.color.ColorProviders
import net.bible.android.control.widget.ListeningRow
import net.bible.android.platform.AndroidWidgetStrings
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper
import com.github.takahirom.roborazzi.captureRoboImage
import android.widget.RemoteViews
import androidx.glance.appwidget.AppWidgetId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Colour variants a widget golden is captured in; [mono] ones are grey-only. */
enum class WidgetMode(val suffix: String, val colors: ColorProviders) {
    LIGHT("light", WidgetColors.light),
    DARK("dark", WidgetColors.dark),
    MONO("mono", WidgetColors.mono),
    MONO_DARK("mono_dark", WidgetColors.monoDark),
}

/** Where a widget golden is written, relative to the `:app` module directory. */
fun widgetGoldenPath(name: String, mode: WidgetMode) = "src/test/roborazzi/widgets/${name}_${mode.suffix}.png"

/**
 * Renders Glance [content] to `RemoteViews` through Glance's own composition path, applies it into a
 * [FrameLayout] of [widthDp] x [heightDp] and captures it with Roborazzi as
 * `widgets/<name>_<mode>.png`. Returns the inflated view so a test can assert on its layout.
 */
fun captureWidget(
    context: Context,
    name: String,
    widthDp: Int,
    heightDp: Int,
    mode: WidgetMode,
    content: @Composable () -> Unit,
): View = renderWidget(context, widthDp, heightDp, mode, content) { it.captureRoboImage(widgetGoldenPath(name, mode)) }

/** Renders [content] like [captureWidget] without writing a golden, for tests that assert on the view tree. */
fun renderWidget(
    context: Context,
    widthDp: Int,
    heightDp: Int,
    mode: WidgetMode = WidgetMode.LIGHT,
    content: @Composable () -> Unit,
): View = renderWidget(context, widthDp, heightDp, mode, content) {}

private fun renderWidget(
    context: Context,
    widthDp: Int,
    heightDp: Int,
    mode: WidgetMode,
    content: @Composable () -> Unit,
    afterLayout: (View) -> Unit,
): View {
    val widget = object : GlanceAppWidget() {
        override val sizeMode = SizeMode.Single
        override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
            AbWidgetTheme(mode.colors) { content() }
        }
    }
    val options = Bundle().apply {
        putInt("appWidgetMinWidth", widthDp); putInt("appWidgetMaxWidth", widthDp)
        putInt("appWidgetMinHeight", heightDp); putInt("appWidgetMaxHeight", heightDp)
    }
    val remoteViews = renderToRemoteViews(widget, context, options, listOf(DpSize(widthDp.dp, heightDp.dp)))
    val density = context.resources.displayMetrics.density
    val w = (widthDp * density).toInt()
    val h = (heightDp * density).toInt()
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    // Like a launcher: a collection's inline adapter is only attached inside an AppWidgetHostView.
    val host = AppWidgetHostView(activity)
    val view = remoteViews.apply(activity, host)
    host.addView(view, ViewGroup.LayoutParams(w, h))
    activity.setContentView(host, ViewGroup.LayoutParams(w, h))
    fun layOut() {
        host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, w, h)
    }
    layOut()
    // A lazy list binds its adapter and rows from work queued on the main looper.
    ShadowLooper.idleMainLooper()
    layOut()
    afterLayout(host)
    return view
}

/**
 * Glance's `runComposition` is not visible to Kotlin callers (library-restricted), so it is called
 * reflectively; its signature is `(GlanceAppWidget, Context, GlanceId, Bundle, List<DpSize>, Any?)`.
 */
@Suppress("UNCHECKED_CAST")
internal fun renderToRemoteViews(widget: GlanceAppWidget, context: Context, options: Bundle, sizes: List<DpSize>): RemoteViews {
    val method = Class.forName("androidx.glance.appwidget.AppWidgetComposerKt").declaredMethods
        .single { it.name == "runComposition" && it.parameterTypes.size == 6 }
    val flow = method.invoke(null, widget, context, AppWidgetId(-1), options, sizes, null) as Flow<RemoteViews>
    return runBlocking { flow.first() }
}

/** The Listening list with [rows], filled through the real rows factory (its service cannot be bound in a unit test). */
fun listeningViews(context: Context, rows: List<ListeningRow>, widthDp: Int, mode: WidgetMode = WidgetMode.LIGHT): RemoteViews {
    val compact = widthDp < LISTENING_WIDE_DP
    val frame = ListeningListWidget.frame(context, AndroidWidgetStrings(context), rows.isEmpty(), compact, mode.colors)
    if (rows.isEmpty()) return frame
    val factory = ListeningListRowsFactory(context, compact, load = { rows }, colors = { mode.colors })
    factory.onDataSetChanged()
    return listWithRows(context, (0 until factory.count).map { factory.getViewAt(it) }, frame)
}

/**
 * Draws [views] in an [AppWidgetHostView] with an executor, the way the Android launcher does. That path differs from a
 * plain `apply`: it drops the adapter of a list inside nested `RemoteViews` (#4345).
 */
fun renderAsLauncher(context: Context, widthDp: Int, heightDp: Int, views: RemoteViews, afterLayout: (View) -> Unit = {}): AppWidgetHostView {
    val density = context.resources.displayMetrics.density
    val w = (widthDp * density).toInt()
    val h = (heightDp * density).toInt()
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    val host = AppWidgetHostView(activity)
    host.setExecutor { it.run() }
    host.setPadding(0, 0, 0, 0)
    activity.setContentView(host, ViewGroup.LayoutParams(w, h))
    host.updateLikeLauncher(views)
    repeat(2) {
        ShadowLooper.idleMainLooper()
        host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, w, h)
    }
    afterLayout(host)
    return host
}

/** The framework's own `updateAppWidget`: Robolectric's shadow replaces it with a plain `apply` without a host. */
fun AppWidgetHostView.updateLikeLauncher(views: RemoteViews) {
    org.robolectric.shadow.api.Shadow.directlyOn<Any?, AppWidgetHostView>(
        this, AppWidgetHostView::class.java, "updateAppWidget",
        org.robolectric.util.ReflectionHelpers.ClassParameter.from(RemoteViews::class.java, views),
    )
    ShadowLooper.idleMainLooper()
}
