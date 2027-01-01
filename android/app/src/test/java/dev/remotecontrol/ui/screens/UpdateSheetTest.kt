package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.Event
import dev.remotecontrol.model.UpdateCommit
import dev.remotecontrol.model.UpdateInfo
import dev.remotecontrol.model.UpdateStarted
import dev.remotecontrol.net.RcException
import dev.remotecontrol.state.UpdateRun
import dev.remotecontrol.state.onDisconnect
import dev.remotecontrol.state.onHello
import dev.remotecontrol.state.withProgress
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class UpdateSheetTest {
    @get:Rule val rule = createComposeRule()

    private val behind = UpdateInfo(
        current = "a1b2c3d", latest = "f00ba47", branch = "origin/main", behind = 2,
        commits = listOf(UpdateCommit("f00ba47", "Fix the lid timer"), UpdateCommit("e1e1e1e", "Add rc update")),
    )
    private fun p(step: String, ok: Boolean? = null, message: String? = null, to: String? = null) = Event.UpdateProgress(step, ok, message, to)
    private fun runOf(vararg steps: Event.UpdateProgress) = steps.fold(null as UpdateRun?) { r, e -> r.withProgress(e, 1_000) }

    private fun show(
        check: suspend () -> UpdateInfo = { behind },
        apply: suspend (Boolean) -> UpdateStarted = { UpdateStarted("a1b2c3d", "f00ba47") },
        runs: MutableStateFlow<UpdateRun?> = MutableStateFlow(null),
    ) = rule.smallPhone { UpdateSheet(onDismiss = {}, check = check, apply = apply, runs = runs, now = { 1_000 }) }

    @Test fun showsCheckingWhileTheComputerLooks() {
        val never = CompletableDeferred<UpdateInfo>()
        show(check = { never.await() })
        rule.onNodeWithTag("update-checking", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Checking for updates…", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun availableListsTheCommits() {
        show()
        rule.onNodeWithText("2 new changes", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Fix the lid timer", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Add rc update", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("update-now", useUnmergedTree = true).assertIsEnabled()
    }

    @Test fun updateNowSendsNoForce() {
        var forced: Boolean? = null
        show(apply = { f -> forced = f; UpdateStarted("a1b2c3d", "f00ba47") })
        rule.onNodeWithTag("update-now", useUnmergedTree = true).performClick()
        rule.waitUntil(3_000) { forced != null }
        assertEquals(false, forced)
    }

    @Test fun busyOffersUpdateAnywayWhichForces() {
        var forced: Boolean? = null
        show(check = { behind.copy(busy = true) }, apply = { f -> forced = f; UpdateStarted("a1b2c3d", "f00ba47") })
        rule.onNodeWithText("An agent is working", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onAllNodesWithText("Update now", useUnmergedTree = true).assertCountEquals(0)
        rule.onNodeWithTag("update-anyway", useUnmergedTree = true).performClick()
        rule.waitUntil(3_000) { forced != null }
        assertEquals(true, forced)
    }

    @Test fun dirtyCheckoutBlocksTheUpdate() {
        show(check = { behind.copy(dirty = true) })
        rule.onNodeWithText("has local changes", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("update-now", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test fun upToDateIsTheEmptyState() {
        show(check = { behind.copy(behind = 0, latest = "a1b2c3d", commits = emptyList()) })
        rule.onNodeWithText("rc is up to date", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Version a1b2c3d on origin/main", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun checkErrorOffersTryAgain() {
        var calls = 0
        show(check = { calls++; throw RcException("unsupported", "rc does not run from a git checkout") })
        rule.onNodeWithText("Couldn't check for updates", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("rc does not run from a git checkout.", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Try again", useUnmergedTree = true).performClick()
        rule.waitUntil(3_000) { calls == 2 }
    }

    @Test fun refusedApplyShowsTheReason() {
        show(apply = { throw RcException("conflict", "rc is already up to date") })
        rule.onNodeWithTag("update-now", useUnmergedTree = true).performClick()
        rule.onNodeWithText("Couldn't start the update", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("rc is already up to date.", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun updatingShowsLiveSteps() {
        val runs = MutableStateFlow(runOf(p("fetch"), p("pull")))
        show(runs = runs)
        rule.onNodeWithText("Updating rc…", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("step-fetch-done", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("step-pull-active", useUnmergedTree = true).assertIsDisplayed()
        runs.value = runs.value.withProgress(p("typecheck"), 1_000)
        rule.onNodeWithTag("step-pull-done", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Checking the new code", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun failedShowsTheMessageAndTheRollback() {
        show(runs = MutableStateFlow(runOf(p("fetch"), p("pull"), p("typecheck"), p("rollback"), p("rollback", ok = true), p("done", ok = false, message = "typecheck failed: src/x.ts(4,2)"))))
        rule.onNodeWithText("The update didn't finish", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Failed at: Checking the new code. Something went wrong. Try again in a moment.", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("rc went back to the version it had before, so nothing changed.", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("step-typecheck-failed", useUnmergedTree = true).assertExists()
    }

    @Test fun restartDisconnectIsExpectedThenDone() {
        val runs = MutableStateFlow(runOf(p("fetch"), p("pull"), p("typecheck"), p("health"), p("restart", ok = true, to = "f00ba47")))
        show(runs = runs)
        rule.onNodeWithText("Restarting rc on the new version…", useUnmergedTree = true).assertIsDisplayed()
        runs.value = runs.value!!.onDisconnect()
        rule.onNodeWithText("Restarting… reconnecting", useUnmergedTree = true).assertIsDisplayed()
        rule.onAllNodesWithText("Couldn't", substring = true, useUnmergedTree = true).assertCountEquals(0)
        runs.value = runs.value!!.onHello("f00ba47")
        rule.onNodeWithTag("update-done", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Updated to f00ba47", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun startedByHandSaysRestartToFinish() {
        show(runs = MutableStateFlow(runOf(p("fetch"), p("pull"), p("done", ok = true, to = "f00ba47", message = "Updated — restart rc to finish (it was started by hand)."))))
        rule.onNodeWithText("Updated to f00ba47", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("restart rc to finish", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun staleRunIsIgnoredAndTheSheetChecks() {
        val stale = runOf(p("fetch"), p("pull"))!!.copy(startedAt = -100_000_000, lastAt = -100_000_000)
        show(runs = MutableStateFlow(stale))
        rule.onNodeWithText("2 new changes", useUnmergedTree = true).assertIsDisplayed()
    }
}
