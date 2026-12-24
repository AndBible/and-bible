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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pins the `snap` (build) and `snap-publish` (Snap Store upload) jobs of `.github/workflows/desktop.yml`. Read as text
 * like [FlathubWorkflowTest]. It does not require `packaging/snap/snapcraft.yaml` to exist: the build job only has to
 * point at that directory.
 */
class SnapWorkflowTest {
    private val workflow = File("../.github/workflows/desktop.yml").readText()
    private val secret = "SNAPCRAFT_STORE_CREDENTIALS"

    private val jobsSection = workflow.substringAfter("\njobs:\n")
    private val jobKeys = Regex("""(?m)^  ([a-z][a-z0-9-]*):\s*$""").findAll(jobsSection).toList()

    private fun job(name: String): String {
        val index = jobKeys.indexOfFirst { it.groupValues[1] == name }
        assertTrue(index >= 0, "job $name exists")
        val end = jobKeys.getOrNull(index + 1)?.range?.first ?: jobsSection.length
        return jobsSection.substring(jobKeys[index].range.first, end)
    }

    private fun steps(job: String): List<String> {
        val body = job.substringAfter("\n    steps:\n")
        val starts = Regex("""(?m)^      - """).findAll(body).map { it.range.first }.toList()
        return starts.mapIndexed { i, start -> body.substring(start, starts.getOrNull(i + 1) ?: body.length) }
    }

    private fun jobLine(job: String, key: String): String? =
        Regex("""(?m)^    $key:\s*(.*)$""").find(job)?.groupValues?.get(1)?.trim()

    private val build get() = job("snap")
    private val publish get() = job("snap-publish")
    private val publishStep get() = steps(publish).single { it.contains("name: Publish to the Snap Store") }

    @Test
    fun buildJobFollowsLinuxPackagesAndNeedsNoSecretOrEnvironment() {
        assertEquals("linux-packages", jobLine(build, "needs"))
        assertEquals("ubuntu-24.04", jobLine(build, "runs-on"))
        assertEquals(null, jobLine(build, "environment"), "a build must not wait for an approval")
        assertEquals(null, jobLine(build, "if"), "pull requests and manual runs build too")
        assertFalse(build.contains("secrets."), "the build sees no secret")
        assertTrue(build.contains("packaging/snap"), "builds from packaging/snap")
        assertTrue(build.contains("snapcraft pack --destructive-mode"))
        assertTrue(build.contains("name: andbible-desktop-tarball"), "reuses the linux-packages tarball")
        val upload = steps(build).single { it.contains("upload-artifact") }
        assertTrue(upload.contains("*.snap") && upload.contains("if-no-files-found: error"))
        assertTrue(upload.contains("name: andbible-desktop-snap"))
    }

    @Test
    fun workflowTriggersOnSnapPackagingChanges() {
        val on = workflow.substringBefore("\njobs:\n")
        assertEquals(2, Regex("""packaging/snap/\*\*""").findAll(on).count(), "push and pull_request paths")
        assertTrue(on.contains("workflow_dispatch:"), "manual build-only runs")
    }

    @Test
    fun publishRunsOnlyForEnabledPushedBetaAndProductionTags() {
        val condition = assertNotNull(jobLine(publish, "if"))
        assertTrue(condition.startsWith("vars.SNAP_ENABLED == 'true' &&"), condition)
        assertTrue(condition.contains("github.event_name == 'push'"), condition)
        assertTrue(condition.contains("github.ref_type == 'tag'"), condition)
        assertTrue(condition.contains("startsWith(github.ref_name, 'beta-')"), condition)
        assertTrue(condition.contains("startsWith(github.ref_name, 'production-')"), condition)
        assertFalse(condition.contains("test-"), condition)
        assertFalse(workflow.contains("secrets.SNAP_ENABLED"), "the gate is a variable")
        assertEquals("snap", jobLine(publish, "needs"))
        assertEquals("And Bible Builds", jobLine(publish, "environment"))
    }

    @Test
    fun credentialsReachOnlyThePublishStep() {
        val withSecret = steps(publish).filter { it.contains(secret) }
        assertEquals(1, withSecret.size)
        assertEquals(publishStep, withSecret.single())
        assertEquals(1, Regex("""secrets\.$secret""").findAll(workflow).count(), "named once in the whole workflow")
        assertTrue(publishStep.contains("$secret: \${{ secrets.$secret }}"), "passed through the step's env")
        assertFalse(publish.substringBefore("\n    steps:").contains("secrets."), "no secret above the steps")
        assertFalse(jobLine(publish, "env") != null, "no job-level env")
        assertFalse(Regex("""(?i)echo[^\n]*(secrets\.$secret|\$\{?$secret)""").containsMatchIn(publishStep), "never echoed")
    }

    @Test
    fun missingCredentialsFailTheJobNeverSkipIt() {
        assertTrue(publishStep.contains("\${$secret:?"), "the step fails with a message")
        assertFalse(Regex("""(?m)^\s*if:.*secrets\.""").containsMatchIn(workflow), "no `if:` reads secrets")
    }

    @Test
    fun betaGoesToBetaAndProductionToStableAlwaysUploadingTheFreshSnap() {
        val step = publishStep
        assertTrue(Regex("""beta-\*\) channel=beta""").containsMatchIn(step))
        assertTrue(Regex("""production-\*\) channel=stable""").containsMatchIn(step))
        assertTrue(step.contains("*) echo \"Unexpected tag"), "any other tag is refused")
        assertTrue(step.contains("snapcraft upload --release=\"\$channels\""), "plain upload to the mapped channels")
        assertTrue(step.contains("channels=\"\$channel\""), "the mapped channel is the default")
        assertFalse(step.contains("list-revisions"), "no lookup of earlier revisions")
        assertFalse(Regex("""snapcraft\s+release""").containsMatchIn(step), "no promotion of an existing revision")
        assertTrue(step.contains("Snap published:"), "prints the line github-release.sh reads")
    }

    /** Users of a filled beta channel do not follow stable, so production must reach them, but never as a downgrade. */
    @Test
    fun productionAlsoGoesToABetaChannelThatHoldsNoNewerVersion() {
        assertTrue(publishStep.contains("if [[ \"\$channel\" == stable ]]; then"), "beta tags never touch another channel")
        assertTrue(publishStep.contains("(( BASH_REMATCH[1] <= \${REF_NAME#production-} )); then channels=stable,beta"))
        assertTrue(publishStep.contains("released to stable only"), "an unreadable beta channel does not stop the release")
    }

    @Test
    fun buildStagesTheTarballOutsideTheWorkTreeWithPrepareSnap() {
        val step = steps(build).single { it.contains("name: Build the snap") }
        val download = steps(build).single { it.contains("download-artifact") }
        assertTrue(download.contains("path: \${{ runner.temp }}/"), "tarball lands outside the work tree")
        assertTrue(step.contains("packaging/snap/prepare-snap.sh \"\${tarballs[0]}\" \"\$WORKDIR\""), "staged by prepare-snap.sh")
        assertTrue(step.indexOf("prepare-snap.sh") < step.indexOf("cd \"\$WORKDIR\""), "stages before packing")
        assertTrue(step.indexOf("cd \"\$WORKDIR\"") < step.indexOf("snapcraft pack --destructive-mode"), "packs in the work dir")
        assertFalse(workflow.contains("DESKTOP_RELEASE_KIND"), "the kind is baked into the tarball")
        assertFalse(step.contains("--preserve-env"))
        assertFalse(build.contains("packaging/snap/dist"))
        assertFalse(workflow.contains("unsquashfs"), "no step needs squashfs-tools")
    }

    @Test
    fun noRunBlockInterpolatesUntrustedExpressions() {
        listOf(build, publish).forEach { job ->
            Regex("""(?ms)^ {8}run: \|?(.*?)(?=^ {6}- |\z|^ {8}\w+:)""").findAll(job).forEach { m ->
                assertFalse(m.groupValues[1].contains("\${{ github.ref_name"), "ref_name in run: ${m.groupValues[1]}")
                assertFalse(m.groupValues[1].contains("\${{ inputs."), "inputs in run")
                assertFalse(m.groupValues[1].contains("\${{"), "expression in run: pass it through env")
            }
        }
    }

    @Test
    fun noOtherJobNeedsThePublishJob() {
        jobKeys.map { it.groupValues[1] }.filter { it != "snap-publish" }.forEach { name ->
            assertFalse(jobLine(job(name), "needs")?.contains("snap-publish") == true, "job $name must not need snap-publish")
        }
        assertFalse(job("release-assets").contains("snap"), "release assets never depend on the snap")
    }

    @Test
    fun releaseScriptGatesSnapOnTheVariableAndNeverChangesTheExitCode() {
        val script = File("../scripts/github-release.sh").readText()
        assertTrue(script.contains("variable get SNAP_ENABLED"))
        assertTrue(script.contains("case \"\$SNAP_ON:\$TAG_NAME\" in"))
        assertTrue(script.contains("true:beta-*|true:production-*)"))
        assertTrue(script.contains("Snap: disabled (SNAP_ENABLED not true)"))
        assertTrue(Regex("""SNAP_ON" == true \]\]; then\s+report_snap_result [^\n]*\|\| true""").containsMatchIn(script))
    }
}
