package dev.remotecontrol.ui.screens.session

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.PermOption
import dev.remotecontrol.model.PermissionRequest
import dev.remotecontrol.ui.components.RcScreen
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ApprovalDockTest {
    @get:Rule val rule = createComposeRule()

    private val opts = listOf(PermOption("a", "Allow", "allow_once"), PermOption("al", "Always", "allow_always"), PermOption("d", "Deny", "reject_once"))
    private fun req(id: String, cmd: String) = PermissionRequest(id, "t$id", cmd.lineSequence().first(), "execute", cmd, opts)
    private val longCmd = (1..60).joinToString(" \\\n") { "  --flag-number-$it=some/long/value/$it" }.let { "npx vitest run src/lib/cart.test.ts \\\n$it" }

    /** The bug: a long command pushed Deny/Allow off screen. Here the keyboard has left only 380 dp. */
    @Test fun longCommandWithKeyboardUpKeepsBothButtonsOnScreen() {
        var answered = ""
        rule.smallPhone(fontScale = 1.3f) {
            Box(Modifier.size(360.dp, 380.dp)) {
                RcScreen(bottom = { ApprovalDock(listOf(req("r1", longCmd)), "storefront", "Claude", { _, o -> answered = o }, { _, _, _ -> }, compact = true) }) {
                    Text("chat")
                }
            }
        }
        rule.onNodeWithText("Deny").assertIsDisplayed()
        rule.onNodeWithText("Allow").assertIsDisplayed().performClick()
        assertEquals("a", answered)
    }

    @Test fun expandingTheCommandStillKeepsTheButtons() {
        rule.smallPhone(fontScale = 1.3f) {
            Box(Modifier.size(360.dp, 560.dp)) {
                RcScreen(bottom = { ApprovalDock(listOf(req("r1", longCmd)), "storefront", "Claude", { _, _ -> }, { _, _, _ -> }) }) { Text("chat") }
            }
        }
        rule.onNodeWithText("Show all 61 lines").performClick()
        rule.onNodeWithText("Allow").assertIsDisplayed()
        rule.onNodeWithText("Deny").assertIsDisplayed()
    }

    @Test fun twoApprovalsAreSteppedThroughInOrder() {
        var pending by mutableStateOf(listOf(req("r1", "rm -rf build"), req("r2", "npm install left-pad")))
        rule.smallPhone {
            ApprovalDock(pending, "storefront", "Claude", { rid, _ -> pending = pending.filterNot { it.requestId == rid } }, { _, _, _ -> })
        }
        rule.onNodeWithText("1 of 2").assertIsDisplayed()
        rule.onNodeWithText("rm -rf build").assertIsDisplayed()
        rule.onNodeWithText("Allow").performClick()
        rule.onNodeWithText("npm install left-pad").assertIsDisplayed()
    }

    @Test fun replyInsteadDeniesAndSendsTheNote() {
        var got: Triple<String, String, String>? = null
        rule.smallPhone {
            ApprovalDock(listOf(req("r1", "rm -rf build")), "storefront", "Claude", { _, _ -> }, { r, o, t -> got = Triple(r, o, t) }, initialNote = "only clean dist")
        }
        rule.onNodeWithText("Reply instead").performClick()
        rule.onNodeWithText("Send to Claude").performClick()
        assertEquals(Triple("r1", "d", "only clean dist"), got)
    }

    private fun buttonsFullSizeAt(h: Int) {
        var answered = ""
        rule.smallPhone(fontScale = 1.3f) {
            Box(Modifier.size(360.dp, h.dp)) {
                RcScreen(maxBottomFraction = APPROVAL_BOTTOM_FRACTION, bottom = { ApprovalDock(listOf(req("r1", longCmd)), "storefront", "Claude", { _, o -> answered = o }, { _, _, _ -> }, compact = true) }) { Text("chat") }
            }
        }
        // The button's text is merged into the clickable button node, so these are the button's bounds.
        val btn = rule.onNodeWithText("Allow").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("Allow button is ${btn.height}px tall at $h dp", btn.height >= 40f)
        rule.onNodeWithText("Deny").assertIsDisplayed()
        rule.onNodeWithText("Allow").performClick()
        assertEquals("a", answered)
    }

    /** Review fix: at realistic keyboard heights the buttons must be full size, not squashed. */
    @Test fun buttonsKeepTheirFullHeightWith300dpLeft() = buttonsFullSizeAt(300)
    @Test fun buttonsKeepTheirFullHeightWith260dpLeft() = buttonsFullSizeAt(260)

    /** Review fix: a fast double tap must not approve the next, different request. */
    @Test fun doubleTapDoesNotApproveTheNextRequest() {
        var pending by mutableStateOf(listOf(req("r1", "npm test"), req("r2", "rm -rf build")))
        val answered = mutableListOf<String>()
        rule.smallPhone {
            ApprovalDock(pending, "storefront", "Claude", { rid, _ -> answered += rid; pending = pending.filterNot { it.requestId == rid } }, { _, _, _ -> })
        }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("Allow").performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText("Allow").performClick()
        assertEquals(listOf("r1"), answered)
        rule.mainClock.advanceTimeBy(600)
        rule.onNodeWithText("Allow").performClick()
        assertEquals(listOf("r1", "r2"), answered)
    }

    /** Review fix: the typed reply survives rotation. */
    @Test fun replyNoteSurvivesRecreation() {
        val restore = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        restore.setContent { dev.remotecontrol.ui.theme.RcTheme { ApprovalDock(listOf(req("r1", "rm -rf build")), "storefront", "Claude", { _, _ -> }, { _, _, _ -> }) } }
        rule.onNodeWithText("Reply instead").performClick()
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("only dist")
        restore.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("only dist").assertIsDisplayed()
    }
}
