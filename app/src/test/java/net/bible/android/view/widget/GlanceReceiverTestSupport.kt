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

import android.content.BroadcastReceiver
import org.koin.dsl.onClose

/**
 * Runs a Glance receiver callback the way a real broadcast does, and waits for its work.
 *
 * Glance's `onDeleted`/`onUpdate` call `goAsync()` and finish the result from a `Dispatchers.Default` coroutine. Called
 * directly (not by a broadcast) `goAsync()` is null and that coroutine throws an NPE after the test ended, which fails
 * whichever test runs next on that JVM (`UncaughtExceptionsBeforeTest`). Robolectric's `createWidget` has the same
 * problem and also reaches WorkManager, so tests use `bindAppWidgetIdIfAllowed` to place a widget instead.
 */
internal fun BroadcastReceiver.callAsBroadcast(timeoutMs: Long = 10_000, call: () -> Unit) {
    // Reflective: ShadowBroadcastPendingResult is package-private in Robolectric 4.14.1 (gradle/libs.versions.toml).
    val create = Class.forName("org.robolectric.shadows.ShadowBroadcastPendingResult").declaredMethods
        .first { it.name == "create" }.apply { isAccessible = true }
    val pending = create.invoke(null, 0, null, null, false) as BroadcastReceiver.PendingResult
    BroadcastReceiver::class.java.getMethod("setPendingResult", BroadcastReceiver.PendingResult::class.java).invoke(this, pending)
    call()
    // The shadow's finish() completes this future (the framework's own mFinished flag is never set under Robolectric).
    val finished = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowBroadcastPendingResult>(pending).future
    val end = System.nanoTime() + timeoutMs * 1_000_000
    while (!finished.isDone) {
        if (System.nanoTime() > end) throw java.util.concurrent.TimeoutException("the broadcast was not finished")
        org.robolectric.shadows.ShadowLooper.idleMainLooper() // a receiver may work on the main thread
        Thread.sleep(10)
    }
}

/** Places a widget of [receiver] without delivering `APPWIDGET_UPDATE` (see [callAsBroadcast]). */
internal fun android.content.Context.placeWidget(id: Int, receiver: Class<*>) {
    val manager = android.appwidget.AppWidgetManager.getInstance(this)
    val component = android.content.ComponentName(this, receiver)
    org.robolectric.Shadows.shadowOf(manager).addInstalledProvider(android.appwidget.AppWidgetProviderInfo().apply { provider = component })
    manager.bindAppWidgetIdIfAllowed(id, component)
}

/**
 * Puts the app's own producer binding back after a test replaced it. A new definition, never the earlier instance: the
 * fixture drops the instance after each test because it holds that test's coroutine scope, and one handed out by a
 * definition would survive that and fail later tests of the same JVM.
 */
internal fun rebindSpeakWidgetStateProducer() = org.koin.core.context.loadKoinModules(org.koin.dsl.module {
    single { net.bible.android.control.widget.SpeakWidgetStateProducer(get<net.bible.sharedcore.platform.AppCoroutineScope>(), get(), get()) }
        .onClose { it?.close() }
})
