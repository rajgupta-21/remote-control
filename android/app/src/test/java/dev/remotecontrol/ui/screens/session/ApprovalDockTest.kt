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
}
