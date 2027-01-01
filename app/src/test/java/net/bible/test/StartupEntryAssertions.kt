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

package net.bible.test

import android.content.Context
import android.content.Intent
import net.bible.android.view.activity.StartupActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

/**
 * [intent] starts the app's startup screen on a device: its component is declared in the merged manifest and enabled,
 * and it (or the target of its alias) is a [StartupActivity]. A comparison of class names alone missed an undeclared
 * component (#4479).
 */
fun assertOpensStartup(context: Context, intent: Intent?) {
    assertNotNull("nothing was started", intent)
    assertNotNull("not an explicit start: $intent", intent!!.component)
    val info = context.packageManager.resolveActivity(Intent().setComponent(intent.component), 0)?.activityInfo
    assertNotNull("${intent.component} is not declared (or not enabled) in the merged manifest", info)
    val target = Class.forName(info!!.targetActivity ?: info.name)
    assertTrue("${intent.component} opens ${target.name}", StartupActivity::class.java.isAssignableFrom(target))
}
