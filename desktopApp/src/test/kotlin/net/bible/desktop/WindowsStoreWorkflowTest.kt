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
 * Pins the safety properties of the `windows-store` job of `.github/workflows/desktop.yml`, which submits the MSIX
 * to the Microsoft Store. The job cannot run before the first manual Store publication, so these text checks are
 * its regression net: which tags reach it, that the Store secret is confined to the submit step, that a beta build
 * never becomes a production submission (and the reverse), and that a Store failure cannot hold back the release.
 * Like [DesktopBetaBuildWorkflowTest] it reads the workflow as text.
 */
class WindowsStoreWorkflowTest {
    private val workflow = File("../.github/workflows/desktop.yml").readText()
    private val secret = "WINDOWS_STORE_CLIENT_SECRET"
    private val productId = "9MZ52K1LQRBZ"

    private val jobsSection = workflow.substringAfter("\njobs:\n")
    private val jobKeys = Regex("""(?m)^  ([a-z][a-z0-9-]*):\s*$""").findAll(jobsSection).toList()
    private val jobNames = jobKeys.map { it.groupValues[1] }

    /** The text of top-level job [name], from its key line to the next job key. */
    private fun job(name: String): String {
        val jobs = jobsSection
        val keys = jobKeys
        val index = keys.indexOfFirst { it.groupValues[1] == name }
        assertTrue(index >= 0, "job $name exists")
        val end = keys.getOrNull(index + 1)?.range?.first ?: jobs.length
        return jobs.substring(keys[index].range.first, end)
    }

    /** The job's steps: each starts at a `      - ` line and runs to the next one. */
    private fun steps(job: String): List<String> {
        val body = job.substringAfter("\n    steps:\n")
        val starts = Regex("""(?m)^      - """).findAll(body).map { it.range.first }.toList()
        return starts.mapIndexed { i, start -> body.substring(start, starts.getOrNull(i + 1) ?: body.length) }
    }

    private fun jobLine(job: String, key: String): String? =
        Regex("""(?m)^    $key:\s*(.*)$""").find(job)?.groupValues?.get(1)?.trim()

    private val store get() = job("windows-store")

    private val submitStep
        get() = steps(store).single { it.contains("name: Submit to the Microsoft Store") }

    @Test
    fun storeJobRunsOnlyForBetaAndProductionTags() {
        val condition = assertNotNull(jobLine(store, "if"), "the store job has an if:")
        assertTrue(condition.contains("startsWith(github.ref_name, 'beta-')"), condition)
        assertTrue(condition.contains("startsWith(github.ref_name, 'production-')"), condition)
        assertFalse(condition.contains("test-"), "test tags never reach the Store: $condition")
        // A manual run or a pull request on a branch has no tag, whatever its ref name looks like.
        assertTrue(condition.contains("github.ref_type == 'tag'"), condition)
        assertTrue(condition.contains("github.event_name == 'push'"), condition)
        assertEquals("windows", jobLine(store, "needs"), "the store job waits for the build only, not for signing")
        assertEquals("And Bible Builds", jobLine(store, "environment"))
        assertEquals("60", jobLine(store, "timeout-minutes"))
    }

    @Test
    fun secretReachesOnlyTheSubmitStep() {
        val withSecret = steps(store).filter { it.contains(secret) }
        assertEquals(1, withSecret.size, "the Store secret is used by exactly one step")
        assertTrue(withSecret.single().contains("name: Submit to the Microsoft Store"))
        assertTrue(withSecret.single().contains("secrets.$secret"))
        // Not at job level, not in another job, not in a comment outside the step.
        assertEquals(withSecret.single().split(secret).size, workflow.split(secret).size, "the workflow names the secret only in that step")
        // Passed as an environment variable, never echoed.
        assertFalse(Regex("""(?i)(write-host|write-output|echo)[^\n]*$secret""").containsMatchIn(submitStep))
    }

    @Test
    fun betaGoesToFlightAndProductionIsCommitted() {
        val step = submitStep
        assertTrue(step.contains("'$productId'"), "the product ID is a constant of the workflow")
        assertTrue(step.contains("vars.WINDOWS_STORE_BETA_FLIGHT_ID"))
        assertTrue(step.contains("\$beta = \$env:REF_NAME -like 'beta-*'"), "mode comes from the tag prefix")
        val publishes = Regex("""(?m)^\s*Invoke-MsStore publish (.*)$""").findAll(step).map { it.groupValues[1] }.toList()
        assertEquals(3, publishes.size, "one publish per mode (flight, public beta, production): $publishes")
        val flight = publishes.single { it.contains("--flightId") }
        assertFalse(step.contains("--noCommit"), "no submission is left uncommitted any more")
        val production = publishes.last()
        assertEquals(publishes[1], production, "public beta and production share the committed main-submission publish")
        assertTrue(flight.contains("\$env:WINDOWS_STORE_BETA_FLIGHT_ID"), flight)
        assertFalse(production.contains("--flightId"), "production never targets the flight: $production")
        assertTrue(flight.contains("--appId \$productId") && production.contains("--appId \$productId"))
        // The beta publish is in the `if (\$beta)` branch, the production one in the else branch.
        val betaPublishAt = step.indexOf(flight)
        val elseAt = step.indexOf("} else {", betaPublishAt)
        assertTrue(elseAt > betaPublishAt && step.lastIndexOf("Invoke-MsStore publish $production") > elseAt, "production publish is in the else branch")
    }

    /** The arguments of the public beta publish: the first publish without `--flightId`. */
    private val publicBetaPublish
        get() = Regex("""(?m)^\s*Invoke-MsStore publish (\S+ --appId \S+)\s*$""").findAll(submitStep).first().groupValues[1]

    @Test
    fun publicBetaPublishesToTheMainSubmissionCommitted() {
        val step = submitStep
        // No --flightId and no --noCommit: committed, to the main submission.
        assertEquals("\$env:MSIX_PATH --appId \$productId", publicBetaPublish)
        val publicAt = step.indexOf("Invoke-MsStore publish $publicBetaPublish\n")
        val flightAt = step.indexOf("--flightId \$env:WINDOWS_STORE_BETA_FLIGHT_ID")
        val productionAt = step.indexOf("Invoke-MsStore publish $publicBetaPublish\n", publicAt + 1)
        assertTrue(flightAt < publicAt && publicAt < productionAt, "order: flight, public beta, production")
        assertTrue(step.substring(flightAt, publicAt).contains("} elseif (\$beta) {"), "the public beta is the beta branch that is not the flight")
        assertTrue(step.contains("\$toFlight = \$beta -and \$betaTarget -eq 'flight'"), "only an explicit or default flight target uses the flight")
    }

    @Test
    fun unsetTargetMeansNoneAndInvalidValuesFail() {
        val step = submitStep
        assertTrue(step.contains("vars.WINDOWS_STORE_BETA_TARGET"))
        assertTrue(step.contains("\$betaTarget = if (\$env:WINDOWS_STORE_BETA_TARGET) { \$env:WINDOWS_STORE_BETA_TARGET } else { 'none' }"), "unset = none")
        assertTrue(step.contains("-cnotin @('public', 'flight')"), "the submit step only ever sees the two submitting values")
        val check = steps(store).single { it.contains("name: Check Store configuration") }
        // The configuration check rejects a bad value early, and names the variable.
        assertTrue(check.contains("vars.WINDOWS_STORE_BETA_TARGET") && check.contains("-cnotin @('public', 'flight', 'none')"))
        assertTrue(check.contains("else { 'none' }"), "unset = none")
        assertTrue(check.contains("'submit=false'") || check.contains("\"submit=false\""), "none skips the job's remaining steps cleanly")
        assertTrue(check.contains("exit 0"), "none ends the step green")
        assertTrue(check.contains("throw \"WINDOWS_STORE_BETA_TARGET is"), "the message names the variable")
        // The value check lives inside the beta-only branch: a production tag never depends on the variable.
        val betaBranch = check.indexOf("if (\$env:REF_NAME -like 'beta-*') {")
        assertTrue(betaBranch in 0 until check.indexOf("-cnotin"), "the target check is inside the beta-only branch")
        // The flight ID is required for the flight target only.
        assertTrue(check.contains("if (\$betaTarget -eq 'flight') { \$required += 'WINDOWS_STORE_BETA_FLIGHT_ID' }"))
        // Every other step runs only when the check decided to submit (the secret step, the CLI install, the credential cleanup).
        assertTrue(check.contains("\"submit=true\""), "the config step must write submit=true or production tags skip the Store silently")
        steps(store).filter { !it.contains("name: Check Store configuration") }.forEach {
            assertTrue(Regex("(?m)^\\s+if: (always\\(\\) && )?steps\\.config\\.outputs\\.submit == 'true'\\s*$").containsMatchIn(it) || it.contains("if: steps.submit.outputs.already_public == 'true'"), "step is gated on the decision: ${it.lines().first()}")
        }
        assertTrue(submitStep.contains("if: steps.config.outputs.submit == 'true'"), "the submit step itself is gated on the decision")
    }

    @Test
    fun publicBetaIsGuardedLikeProduction() {
        val step = submitStep
        val appCheck = step.indexOf("pendingApplicationSubmission")
        val flightCheck = step.indexOf("pendingFlightSubmission")
        assertTrue(step.contains("if (\$toFlight) {"), "the flight is inspected only for the flight target")
        // The `else` of that if (apps get) covers production and the public beta, before any publish.
        val elseAt = step.indexOf("} else {", flightCheck)
        assertTrue(elseAt in flightCheck until appCheck, "apps get is the else branch of the flight guard")
        assertTrue(step.substring(elseAt, appCheck).contains("apps get \$productId"))
        assertTrue(appCheck < step.indexOf("Invoke-MsStore publish"), "the main submission is checked before any publish")
        assertTrue(step.contains("\$what = if (\$beta) { 'public' } else { 'production' }"))
    }

    @Test
    fun aPendingSubmissionIsNeverDeleted() {
        val step = submitStep
        // `msstore publish` itself deletes the pending submission of its target, so the job looks first and stops.
        val flightCheck = step.indexOf("pendingFlightSubmission")
        val appCheck = step.indexOf("pendingApplicationSubmission")
        val firstPublish = step.indexOf("Invoke-MsStore publish")
        assertTrue(flightCheck in 0 until firstPublish && appCheck in 0 until firstPublish, "pending checks run before any publish")
        assertTrue(step.contains("Publish or delete it in Partner Center"))
        assertFalse(Regex("""Invoke-MsStore (submission|flights) (submission )?delete""").containsMatchIn(step), "the job has no delete command")
        assertTrue(step.contains("lastPublishedApplicationSubmission"), "the first publication stays manual")
    }

    @Test
    fun releaseAssetsDoNotDependOnStore() {
        val releaseNeeds = assertNotNull(jobLine(job("release-assets"), "needs"))
        assertFalse(releaseNeeds.contains("windows-store"), releaseNeeds)
        val signNeeds = assertNotNull(jobLine(job("windows-sign"), "needs"))
        assertFalse(signNeeds.contains("windows-store"), signNeeds)
        // Nothing waits for the Store job.
        assertTrue(jobNames.containsAll(listOf("windows", "windows-sign", "windows-store", "release-assets")), "jobs: $jobNames")
        jobNames.filter { it != "windows-store" }.forEach { name ->
            val needs = jobLine(job(name), "needs")
            assertFalse(needs?.contains("windows-store") == true, "job $name must not need windows-store")
        }
    }

    @Test
    fun theManifestIsCheckedAgainstTheTagBeforeSubmitting() {
        val check = steps(store).single { it.contains("id: package") }
        assertTrue(check.contains("SykerSoftware.AndBibleBibleStudy"))
        assertTrue(check.contains("CN=0BD0F79B-515F-4A81-8416-B8A107ED0154"))
        assertTrue(check.contains("0xF6"), "the publisher display name is built with the real ö")
        assertTrue(check.contains("\"\$(\$props['versionMajorMinor']).\$(\$props['versionCode']).0\""), "version comes from version.properties at the tag")
        assertTrue(check.contains("-notin @('', '-beta')") && check.contains("-ne ''"), "tag prefix and versionNameSuffix must agree")
        assertTrue(check.contains("Expected exactly one MSIX"))
        assertTrue(check.contains("'^(?:beta|production)-(\\d+)\$'") && check.contains("\$Matches[1] -ne \$props['versionCode']"), "the number in the tag must equal versionCode")
        val names = steps(store).mapNotNull { Regex("""name: (.*)""").find(it)?.groupValues?.get(1) }
        assertTrue(names.indexOf("Check the MSIX against the tag") < names.indexOf("Submit to the Microsoft Store"))
        assertTrue(names.indexOf("Check Store configuration") < names.indexOf("Submit to the Microsoft Store"))
        assertFalse(submitStep.contains("2>\$null"), "CLI errors must reach the job log")
        assertTrue(submitStep.contains("MSIX_PATH: \${{ steps.package.outputs.msix }}"))
    }

    @Test
    fun theCliIsPinnedAndItsCredentialsAreRemoved() {
        val install = steps(store).single { it.contains("name: Install the Microsoft Store Developer CLI") }
        assertTrue(Regex("""MSSTORE_VERSION: v\d+\.\d+\.\d+""").containsMatchIn(install))
        assertTrue(Regex("""MSSTORE_SHA256: [0-9a-f]{64}""").containsMatchIn(install))
        assertTrue(install.contains("Get-FileHash"))
        val cleanup = steps(store).last()
        assertTrue(cleanup.contains("name: Remove Store CLI credentials") && cleanup.contains("if: always()"))
        assertTrue(cleanup.contains("MicrosoftStoreCli:user="))
        // A missing variable or secret fails loudly instead of skipping.
        assertTrue(steps(store).single { it.contains("name: Check Store configuration") }.contains("throw"))
        assertTrue(submitStep.contains("is not set in the environment"))
    }

    private val checkStep get() = steps(store).single { it.contains("id: package") }

    @Test
    fun betaTagAcceptsEmptyOrBetaSuffix() {
        val line = checkStep.lines().single { it.contains("-like 'beta-*'") && it.contains("throw") }
        assertTrue(line.contains("\$suffix -notin @('', '-beta')"), "beta accepts '' and '-beta': $line")
        assertFalse(line.contains("-ne '-beta'"), line)
    }

    @Test
    fun productionTagStillNeedsEmptySuffix() {
        val line = checkStep.lines().single { it.contains("-like 'production-*'") && it.contains("throw") }
        assertTrue(line.contains("\$suffix -ne ''"), line)
    }

    @Test
    fun productionSkipsAlreadyPublishedVersion() {
        val step = submitStep
        val pending = step.indexOf("throw \"The product already has a pending")
        val compare = step.indexOf("Get-MsStoreJson submission get \$productId")
        val skip = step.indexOf("already_public=true")
        val firstPublish = step.indexOf("Invoke-MsStore publish")
        assertTrue(pending in 0 until compare, "a leftover pending submission fails before the skip is considered")
        assertTrue(compare in 0 until skip && skip < firstPublish, "compare, then skip, before any publish")
        assertFalse(step.contains("[regex]::Matches"), "versions come from parsed JSON, not a regex over text")
        val block = step.substring(step.lastIndexOf("if (-not \$beta) {", compare), firstPublish)
        assertTrue(block.contains("submission get"), "the production-only block encloses the lookup")
        assertTrue(block.contains("applicationPackages") && block.contains("fileStatus -ne 'PendingDelete'"), block)
        assertTrue(block.contains("-contains \$env:MSIX_VERSION"), "published version is compared with the MSIX version")
        assertTrue(block.contains("lastPublishedApplicationSubmission.id"), "a submission id must be the last published one")
        assertFalse(block.contains("(-not \$sub.id)"), "a submission without an id is unknown, not provably published")
        assertTrue(block.contains("\$sub.id -and"), "the id must exist and equal the last published one: $block")
        assertTrue(block.contains("catch"), "any parse failure falls through to the publish")
        assertTrue(step.substring(skip, firstPublish).contains("exit 0"), "the skip exits 0 without publishing")
        assertTrue(step.contains("MSIX_VERSION: \${{ steps.package.outputs.version }}"))
        // The next step is the one Task 2's Store line looks for: named 'Already published by beta-<n>', prints the line.
        val report = steps(store).single { it.contains("name: Already published by beta-") }
        assertTrue(report.contains("if: steps.submit.outputs.already_public == 'true'"), report)
        assertTrue(report.contains("Production version already public (published by beta-"), report)
        assertTrue(steps(store).any { it.contains("id: submit") && it.contains("Submit to the Microsoft Store") })
        assertFalse(report.contains(secret))
    }
}
