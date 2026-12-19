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
package net.bible.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Production release pipeline spec 7.5: a `production-*` GitHub release is a normal release marked latest, while
 * `beta-*` and the other tags stay prereleases. build-apk.yml creates the draft, desktop.yml's release-assets job
 * publishes it, so both must agree.
 */
class ReleaseLatestWorkflowTest {
    private val apk = File("../.github/workflows/build-apk.yml").readText()
    private val desktop = File("../.github/workflows/desktop.yml").readText()

    private val createStep: String
        get() {
            val start = apk.indexOf("- name: Create draft release")
            return apk.substring(start, apk.indexOf("- name: Publish release", start))
        }

    @Test
    fun onlyProductionTagsAreNotPrereleases() {
        val line = createStep.lines().single { it.trim().startsWith("prerelease:") }
        assertTrue(line.contains("!startsWith(github.ref_name, 'production-')"), "prerelease unless production-*: $line")
        assertFalse(line.trim().endsWith("true"), line)
    }

    @Test
    fun productionDraftIsMarkedLatestAndOthersAreNot() {
        val line = createStep.lines().single { it.trim().startsWith("make_latest:") }
        assertTrue(line.contains("startsWith(github.ref_name, 'production-')"), line)
    }

    @Test
    fun releaseAssetsPublishKeepsProductionLatest() {
        val start = desktop.indexOf("gh release upload \"\$TAG\" release/*")
        val publish = desktop.substring(start, desktop.indexOf("fi\n", start) + 2)
        assertTrue(publish.contains("--draft=false"), publish)
        assertTrue(publish.contains("production-") && publish.contains("--latest"), "production publish passes --latest: $publish")
    }
}
