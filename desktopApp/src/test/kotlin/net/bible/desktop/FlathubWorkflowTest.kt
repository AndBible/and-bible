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
 * Pins the safety properties of the `flathub-update` job of `.github/workflows/desktop.yml`, which opens the update
 * pull request against `flathub/org.andbible.AndBible`. Like [WindowsStoreWorkflowTest] it reads the workflow as text:
 * the job cannot run before Flathub accepts the first submission, so these checks are its regression net.
 */
class FlathubWorkflowTest {
    private val workflow = File("../.github/workflows/desktop.yml").readText()
    private val secret = "FLATHUB_REPO_TOKEN"

    private val jobsSection = workflow.substringAfter("\njobs:\n")
    private val jobKeys = Regex("""(?m)^  ([a-z][a-z0-9-]*):\s*$""").findAll(jobsSection).toList()
    private val jobNames = jobKeys.map { it.groupValues[1] }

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

    private val flathub get() = job("flathub-update")
    private val updateStep get() = steps(flathub).single { it.contains("name: Open the Flathub update pull request") }

    @Test
    fun jobRunsOnlyForPushedBetaAndProductionTags() {
        val condition = assertNotNull(jobLine(flathub, "if"), "the job has an if:")
        assertTrue(condition.contains("github.event_name == 'push'"), condition)
        assertTrue(condition.contains("github.ref_type == 'tag'"), condition)
        assertTrue(condition.contains("startsWith(github.ref_name, 'beta-')"), condition)
        assertTrue(condition.contains("startsWith(github.ref_name, 'production-')"), condition)
        assertFalse(condition.contains("test-"), "test tags never reach Flathub: $condition")
        assertFalse(condition.contains("pull_request") && !condition.contains("!="), condition)
        assertEquals("flatpak", jobLine(flathub, "needs"), "the offline build of this commit must have passed")
        assertEquals("And Bible Builds", jobLine(flathub, "environment"))
    }

    @Test
    fun jobIsParkedBehindTheFlathubEnabledVariable() {
        // Flathub is parked: unset variable = skipped, never failed (docs/desktop-release.md, "Flathub").
        val condition = assertNotNull(jobLine(flathub, "if"))
        assertTrue(condition.startsWith("vars.FLATHUB_ENABLED == 'true' &&"), condition)
        assertFalse(workflow.contains("secrets.FLATHUB_ENABLED"), "the gate is a variable, not a secret")
    }

    @Test
    fun flatpakBuildJobsAreParkedToo() {
        // Parked Flathub must not spend CI on the flatpak build (up to two hours) for every run and tag.
        for (name in listOf("flatpak-sources", "flatpak")) {
            assertEquals("vars.FLATHUB_ENABLED == 'true'", jobLine(job(name), "if"), name)
        }
        // Only flathub-update (itself gated) may depend on them: skipping them must not skip a release job.
        val dependents = Regex("""(?m)^  ([a-z-]+):\n(?:(?!^  [a-z-]+:\n).*\n)*?    needs:\s*(.*)$""").findAll(workflow)
            .filter { Regex("""\bflatpak(-sources)?\b""").containsMatchIn(it.groupValues[2]) }.map { it.groupValues[1] }.toSet()
        assertEquals(setOf("flatpak", "flathub-update"), dependents)
        assertFalse(job("release-assets").contains("flatpak"), "the GitHub release carries no flatpak bundle")
    }

    @Test
    fun releaseScriptSkipsFlathubUnlessEnabled() {
        val script = File("../scripts/github-release.sh").readText()
        assertTrue(script.contains("variable get FLATHUB_ENABLED"), "reads the repository variable")
        assertTrue(script.contains("case \"\$FLATHUB_ON:\$TAG_NAME\" in"), "the waiter starts only when enabled")
        assertTrue(script.contains("true:beta-*|true:production-*)"))
        assertTrue(script.contains("Flathub: disabled (FLATHUB_ENABLED not true)"), "plain disabled line")
        assertTrue(Regex("""(?s)FLATHUB_ON" == true \]\]; then\s+report_flathub_result""").containsMatchIn(script), "result report only when enabled")
    }

    @Test
    fun noJobSkipOnMissingToken() {
        // A missing token must fail the job, never skip it.
        assertFalse(flathub.contains("secrets.$secret != ''") || flathub.contains("secrets.$secret == ''"), "no secret-based condition")
        assertFalse(Regex("""(?m)^\s*if:.*secrets\.""").containsMatchIn(flathub), "no `if:` reads secrets")
        assertTrue(updateStep.contains("\${GH_TOKEN:?"), "the step fails with a message when the token is empty")
        assertTrue(updateStep.contains(secret), "the message names the secret")
    }

    @Test
    fun tokenReachesOnlyThePushStep() {
        val withSecret = steps(flathub).filter { it.contains(secret) }
        assertEquals(1, withSecret.size, "the token is used by exactly one step")
        assertTrue(withSecret.single().contains("name: Open the Flathub update pull request"))
        assertTrue(withSecret.single().contains("GH_TOKEN: \${{ secrets.$secret }}"), "passed through the step's env")
        val stepText = withSecret.single()
        assertEquals(1, Regex("""secrets\.$secret""").findAll(stepText).count())
        // Named nowhere else in the workflow except that step (and its comments).
        val outside = workflow.replace(stepText, "")
        assertFalse(outside.contains("secrets.$secret"), "no other use of the secret")
        assertFalse(Regex("""(?i)echo[^\n]*(GH_TOKEN|secrets\.$secret)""").containsMatchIn(stepText), "never echoed")
        assertFalse(jobLine(flathub, "env") != null, "no job-level env")
        assertFalse(flathub.substringBefore("\n    steps:").contains("secrets."), "no secret above the steps")
        // The token is not written into a remote URL.
        assertFalse(stepText.contains("x-access-token"), "git credentials come from gh, not a URL")
    }

    @Test
    fun noPullRequestReach() {
        val on = workflow.substringBefore("\njobs:\n")
        assertTrue(on.contains("pull_request:"), "the workflow still runs for pull requests")
        val condition = assertNotNull(jobLine(flathub, "if"))
        assertTrue(condition.contains("github.event_name == 'push'"), "pull_request events never satisfy the condition: $condition")
        // flatpak (the dependency) may run for pull requests; this job is skipped with it.
        assertEquals("flatpak", jobLine(flathub, "needs"))
        val perms = flathub.substringBefore("\n    steps:")
        assertTrue(perms.contains("permissions:") && perms.contains("contents: read"), "the workflow token is read-only: $perms")
    }

    @Test
    fun betaTargetsBetaAndProductionTargetsMaster() {
        val step = updateStep
        assertTrue(step.contains("beta-*)") && step.contains("base=beta"), "beta-* uses the beta base")
        assertTrue(step.contains("production-*)") && step.contains("base=master"), "production-* uses master")
        val betaCase = step.substringAfter("beta-*)").substringBefore(";;")
        val prodCase = step.substringAfter("production-*)").substringBefore(";;")
        assertTrue(betaCase.contains("base=beta") && !betaCase.contains("master"), betaCase)
        assertTrue(prodCase.contains("base=master") && !prodCase.contains("beta"), prodCase)
        assertTrue(step.contains("*) echo") && step.contains("exit 1"), "any other tag is refused")
        assertTrue(step.contains("--base \"\$base\"") || step.contains("--base \$base"), "the PR uses that base")
        assertTrue(step.contains("--branch \"\$base\"") || step.contains("-b \"\$base\""), "the checkout is of that base")
        assertTrue(step.contains("update-\$REF_NAME"), "branch is update-<tag>")
        assertTrue(step.contains("flathub/org.andbible.AndBible"))
        assertTrue(step.contains("packaging/flatpak/flathub-update.sh"))
        assertTrue(step.contains("\"\$SOURCE_SHA\""), "pinned to the workflow's commit")
    }

    @Test
    fun autoMergeIsAttemptedAndItsFailureTolerated() {
        val step = updateStep
        val merge = step.lines().single { it.contains("gh pr merge") }
        assertTrue(merge.contains("--auto") && merge.contains("--squash"), merge)
        assertTrue(merge.contains("||"), "failure of the auto-merge request is tolerated: $merge")
        assertTrue(step.contains("::warning::"), "the tolerated failure is visible as a warning")
        assertTrue(step.indexOf("gh pr create") < step.indexOf("gh pr merge"), "merge only after the PR exists")
    }

    @Test
    fun aRerunWithNothingToCommitSucceeds() {
        val step = updateStep
        val check = step.indexOf("git diff --cached --quiet")
        assertTrue(check > step.indexOf("git add -A"), "staged changes are checked after git add")
        assertTrue(check < step.indexOf("git commit"), "...and before the commit")
        val branch = step.substring(check, step.indexOf("git commit"))
        assertTrue(branch.contains("already up to date") && branch.contains("exit 0"), branch)
    }

    @Test
    fun theWaitingJobIsApprovedByTheReleaseScript() {
        // The job uses the approval-gated environment but only asks after the flatpak build, so the host script must approve it later.
        val script = File("../scripts/github-release.sh").readText()
        assertTrue(script.contains("approve_flathub_deployment()"), "a dedicated approval function exists")
        assertTrue(script.contains("select(.name == \"flathub-update\")"), "it follows the flathub-update job")
        assertTrue(Regex("(?s)beta-\\*\\|production-\\*\\).*?approve_flathub_deployment \"\\\$TAG_NAME\"").containsMatchIn(script), "started for release tags")
    }

    @Test
    fun releaseAssetsAndOthersDoNotDependOnFlathub() {
        assertTrue(jobNames.contains("flathub-update") && jobNames.contains("release-assets"), "jobs: $jobNames")
        jobNames.filter { it != "flathub-update" }.forEach { name ->
            val needs = jobLine(job(name), "needs")
            assertFalse(needs?.contains("flathub-update") == true, "job $name must not need flathub-update")
        }
        assertFalse(job("release-assets").contains("needs.flathub-update"), "release-assets never reads its result")
    }
}
