package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.smallPhone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class DiffScreenTest {
    @get:Rule val rule = createComposeRule()

    private val files = listOf(ChangeFile("src/lib/cart.ts", "M", 2, 1, true), ChangeFile("src/app/page.tsx", "M", 1, 0, true))
    private val diff = "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -12,3 +12,4 @@ export function calcTotal\n ctx\n-  return sum.toFixed(3);\n+  return formatCents(cents);\n+  // done\n ctx2\n"
    private val load: suspend (String) -> DiffReply = { DiffReply(diff) }

    @Test fun nextFileShowsTheSecondFile() {
        rule.smallPhone { DiffScreen("s1", files, "src/lib/cart.ts", onClose = {}, onAsk = {}, loadDiff = load) }
        rule.onNodeWithText("cart.ts").assertIsDisplayed()
        rule.onNodeWithText("Next file").performClick()
        rule.onNodeWithText("page.tsx").assertIsDisplayed()
    }

    @Test fun markReviewedTogglesTheStore() {
        rule.smallPhone { DiffScreen("s-rev", files, "src/lib/cart.ts", onClose = {}, onAsk = {}, loadDiff = load) }
        rule.onNodeWithText("Mark reviewed").performClick()
        assertTrue(runBlocking { "src/lib/cart.ts" in Store.reviewed.first()["s-rev"].orEmpty() })
    }

    @Test fun askOnAHunkPrefillsTheQuestion() {
        var asked = ""
        rule.smallPhone { DiffScreen("s1", files, "src/lib/cart.ts", onClose = {}, onAsk = { asked = it }, loadDiff = load, parseOn = kotlinx.coroutines.Dispatchers.Unconfined) }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Ask").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Ask").performClick()
        assertEquals("In src/lib/cart.ts around line 12: ", asked)
    }

    @Test fun aFiveThousandLineDiffOpens() {
        val big = "diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -0,0 +1,5000 @@ big\n" + (1..5000).joinToString("\n") { "+line $it with some code(x, y)" } + "\n"
        rule.smallPhone { DiffScreen("s1", files, "src/lib/cart.ts", onClose = {}, onAsk = {}, loadDiff = { DiffReply(big) }) }
        // Parsing runs on Dispatchers.Default, which the idle wait doesn't track; 5 s is the "doesn't freeze" budget.
        rule.waitUntil(5_000) { rule.onAllNodesWithText("big", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("big", substring = true).assertIsDisplayed()
    }
}
