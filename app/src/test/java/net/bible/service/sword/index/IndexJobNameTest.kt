/*
 * Copyright (c) 2020-2026 Sykerö Software / Tuomas Airaksinen and the AndBible contributors.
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
package net.bible.service.sword.index

import com.nhaarman.mockitokotlin2.any
import com.nhaarman.mockitokotlin2.doReturn
import com.nhaarman.mockitokotlin2.mock
import net.bible.android.TEST_SDK
import net.bible.android.TestBibleApplication
import net.bible.android.control.search.FtsTestSupport
import net.bible.sharedcore.platform.CoreStrings
import org.crosswire.common.progress.JobManager
import org.crosswire.common.progress.WorkEvent
import org.crosswire.common.progress.WorkListener
import org.crosswire.jsword.book.Books
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #4277: the progress job of an index build is named by the app's [CoreStrings], not by JSword's untranslatable JSMsg. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestBibleApplication::class, sdk = [TEST_SDK])
class IndexJobNameTest {
    private val kjv get() = Books.installed().getBook("KJV")!!

    @After fun cleanUp() {
        FtsTestSupport.manager.jobNameProvider = null
        FtsTestSupport.manager.indexPolicy = null // configureForApp set AndroidIndexPolicy; restore the default
        FtsTestSupport.dropIndex(kjv)
    }

    @Test fun indexBuildJobIsNamedByTheAppStrings() {
        FtsTestSupport.dropIndex(kjv)
        val strings = mock<CoreStrings> { on { creatingIndexFor(any()) } doReturn "MARKER-from-app-strings" }
        FtsTestSupport.manager.configureForApp { strings }
        val names = java.util.Collections.synchronizedList(ArrayList<String>())
        val listener = object : WorkListener {
            override fun workProgressed(ev: WorkEvent) { names += ev.job.jobName }
            override fun workStateChanged(ev: WorkEvent) { names += ev.job.jobName }
        }
        JobManager.addWorkListener(listener)
        try {
            FtsTestSupport.manager.scheduleIndexCreation(kjv)
        } finally {
            JobManager.removeWorkListener(listener)
        }
        val indexJobNames = names.toSet()
        assertEquals(setOf("MARKER-from-app-strings"), indexJobNames)
        assertFalse(indexJobNames.any { it.contains("Processing") })
    }
}
