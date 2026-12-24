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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the safety properties of `.github/workflows/ms-store-listing.yml`, which updates the Microsoft Store listing
 * through the submission API (`scripts/release/ms_store_listing.py`). The API cannot be called from CI tests, so
 * these text checks are its regression net, like [WindowsStoreWorkflowTest]: manual trigger only, the offline build
 * and its tests before the API job, the approval environment, the secret confined to one step, and the refusal of a
 * pending submission before anything is created.
 */
class MsStoreListingWorkflowTest {
    private val workflow = File("../.github/workflows/ms-store-listing.yml").readText()
    private val script = File("../scripts/release/ms_store_listing.py").readText()
    private val secret = "WINDOWS_STORE_CLIENT_SECRET"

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

    /** The body of a Python function of the script, up to the next top-level definition. */
    private fun pythonFunction(name: String): String {
        val start = script.indexOf("\ndef $name(")
        assertTrue(start >= 0, "function $name exists")
        val next = Regex("""\n(def |class |# -)""").find(script, start + 1)?.range?.first ?: script.length
        return script.substring(start, next)
    }

    private val build get() = job("build-listing")
    private val update get() = job("update-listing")

    @Test
    fun onlyAManualRunStartsIt() {
        val on = workflow.substringAfter("\non:\n").substringBefore("\npermissions:")
        assertTrue(on.contains("workflow_dispatch:"), on)
        for (trigger in listOf("push:", "pull_request", "schedule:", "workflow_run:", "release:")) {
            assertFalse(on.contains(trigger), "no $trigger trigger: $on")
        }
        assertTrue(Regex("""(?s)mode:.*options: \[draft, submit, commit-draft, fill-draft]\s*\n\s*default: draft""").containsMatchIn(on),
            "mode is a choice with draft as default: $on")
        assertTrue(workflow.contains("permissions: {contents: read}"))
    }

    @Test
    fun theApiJobNeedsTheApprovalEnvironmentAndTheTestedBuild() {
        assertEquals("And Bible Builds", jobLine(update, "environment"))
        assertEquals("build-listing", jobLine(update, "needs"))
        // The API job runs after a green build only, in every mode: commit-draft rebuilds the payload to compare.
        val condition = assertNotNull(jobLine(update, "if"))
        assertTrue(condition.contains("!cancelled()"), condition)
        assertTrue(condition.contains("needs.build-listing.result == 'success'"), condition)
        assertFalse(condition.contains("skipped"), "no mode skips the build: $condition")
        assertFalse(condition.contains("always()"), "a failed build never reaches the API: $condition")
        assertNull(jobLine(build, "if"), "the build runs in every mode")
        val download = steps(update).single { it.contains("actions/download-artifact@") }
        assertFalse(download.contains("if:"), "every mode downloads the payload: $download")
        assertNull(jobLine(build, "environment"), "the offline build needs no approval and gets no credentials")
        assertFalse(build.contains("secrets.") || build.contains("vars."), "the offline job reads no secret or variable")
        val buildSteps = steps(build)
        val tests = buildSteps.indexOfFirst { it.contains("test_ms_store_listing.py") }
        val dryRun = buildSteps.indexOfFirst { it.contains("ms_store_listing.py build") }
        assertTrue(tests >= 0 && dryRun > tests, "unit tests run before the dry-run build")
        assertTrue(buildSteps[dryRun].contains("--dry-run"))
        assertTrue(buildSteps.any { it.contains("git submodule update --init --checkout --depth 1 store-screenshots") },
            "the screenshots submodule (update = none) is checked out")
        assertTrue(buildSteps.any { it.contains("--require-hashes") }, "PyYAML is installed only by pinned hash")
    }

    @Test
    fun secretReachesOnlyTheApplyStep() {
        val withSecret = (steps(build) + steps(update)).filter { it.contains(secret) }
        assertEquals(1, withSecret.size, "the Store secret is used by exactly one step")
        val step = withSecret.single()
        assertTrue(step.contains("name: Update the Microsoft Store listing"), step)
        assertTrue(step.contains("$secret: \${{ secrets.$secret }}"), step)
        assertTrue(step.contains("ms_store_listing.py apply"), step)
        assertEquals(step.split(secret).size, workflow.split(secret).size, "the workflow names the secret only there")
        assertFalse(Regex("""(?i)echo[^\n]*\$$secret""").containsMatchIn(step), "the secret is never echoed")
        // Inputs reach shell code through env only, never by ${{ }} interpolation inside `run:`.
        for (s in steps(build) + steps(update)) {
            val run = s.substringAfter("run: ", "")
            assertFalse(run.contains("\${{ inputs."), "input interpolated into a script: $s")
        }
        for (checkout in (steps(build) + steps(update)).filter { it.contains("actions/checkout@") }) {
            assertTrue(checkout.contains("persist-credentials: false"), checkout)
        }
    }

    @Test
    fun aPendingSubmissionIsRefusedBeforeAnythingIsCreated() {
        val apply = pythonFunction("apply_listing")
        val refusal = apply.indexOf("refusal = pending_refusal(app)")
        val create = apply.indexOf("api.create_submission()")
        assertTrue(refusal >= 0 && create > refusal, "the pending check runs before the create call")
        assertTrue(apply.contains("raise Refused(refusal)"))
        val check = pythonFunction("pending_refusal")
        assertTrue(check.contains("pendingApplicationSubmission"), check)
        // The tool only ever deletes the submission it created in the same run, and never after commit.
        val deletes = Regex("""delete_submission\((\w+)(?:, quick=(?:True|signalled))?\)""").findAll(apply).map { it.groupValues[1] }.toList()
        assertEquals(listOf("sid"), deletes)
        // A commit call that fails may still have reached certification: the flag is set before the call.
        val flag = apply.indexOf("commit_attempted = True")
        val commit = apply.indexOf("api.commit(sid)")
        assertTrue(flag >= 0 && commit > flag, "commit_attempted is set before the commit call")
        assertTrue(apply.contains("if not commit_attempted:"), apply)
        // Creating and committing are sent once: a lost answer can hide a success.
        assertTrue(script.contains("""self.call("POST", "/submissions", retry=False)"""))
        assertTrue(script.contains("""self.call("POST", f"/submissions/{sid}/commit", retry=False)"""))
        // commit-draft commits only the product's pending submission named by the maintainer.
        assertTrue(apply.contains("if pending != submission_id:"), apply)
    }

    @Test
    fun onlyListingsChange() {
        val merge = pythonFunction("merge_listings")
        val assignments = Regex("""merged\["(\w+)"]\s*=""").findAll(merge).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("listings"), assignments, "merge_listings writes nothing but listings")
        val update = assertNotNull(Regex("""api\.update_submission\(sid, (\w+)\)""").find(pythonFunction("apply_listing")))
        assertEquals("merged", update.groupValues[1])
    }

    @Test
    fun cancelReachesPythonDirectly() {
        val step = steps(update).single { it.contains("name: Update the Microsoft Store listing") }
        val run = step.substringAfter("run: ")
        // The runner signals the step's own process; python must be it (exec, no pipe), or the SIGTERM handler that
        // deletes the half-made submission never runs.
        assertTrue(Regex("""(?m)^\s*exec python3 -u scripts/release/ms_store_listing\.py apply\b""").containsMatchIn(run), run)
        // Python writes the log file itself (no tee), so the ::add-mask:: line never reaches apply.log or the summary.
        assertFalse(run.contains("tee"), run)
        assertTrue(run.contains("""--log-file "${'$'}RUNNER_TEMP/apply.log""""), run)
        for (line in run.lines().filter { it.contains("ms_store_listing.py") }) {
            assertFalse(line.contains("|"), "python is not piped: $line")
        }
        assertFalse(run.contains("GITHUB_STEP_SUMMARY"), "the summary is written by a separate always() step")
        val summary = steps(update).single { it.contains("GITHUB_STEP_SUMMARY") }
        assertTrue(summary.contains("if: always()"), summary)
        assertFalse(summary.contains(secret), summary)
        assertTrue(script.contains("signal.signal(signal.SIGTERM, _terminate)"))
        assertTrue(script.contains("signal.signal(signal.SIGINT, _terminate)"))
        // A second signal during the cleanup must not abort the delete.
        val apply = pythonFunction("apply_listing")
        assertTrue(apply.indexOf("_ignore_cancel_signals()") in 0 until apply.indexOf("api.delete_submission(sid, quick=signalled)"), apply)
        // Only a cancel signal takes the quick (unretried) path; a normal failure retries the delete.
        assertTrue(apply.contains("signalled = isinstance(failure, (KeyboardInterrupt, SystemExit))"), apply)
    }

    @Test
    fun commitDraftProvesOwnershipByContentNotByName() {
        val apply = pythonFunction("apply_listing")
        // friendlyName is generated by the Store, so no decision may rest on it.
        assertFalse(apply.contains("name.startswith"), apply)
        assertFalse(apply.contains("""get("friendlyName")"""), apply)
        // The pending submission must match the payload rebuilt from the repo before it is committed.
        val verify = apply.indexOf("_verify(api.get_submission(submission_id)")
        assertTrue(verify >= 0 && verify < apply.indexOf("api.commit(submission_id)"), apply)
        assertTrue(apply.contains("raise Refused(f\"Submission {submission_id} does not match"), apply)
        // The mask line is emitted inside the try, right after the create, before any other output.
        val mask = apply.indexOf("""log(f"::add-mask::{upload_url}")""")
        assertTrue(mask > apply.indexOf("commit_attempted = False"), apply)
        assertTrue(mask < apply.indexOf("""log(f"Created submission"""), apply)
    }
}
