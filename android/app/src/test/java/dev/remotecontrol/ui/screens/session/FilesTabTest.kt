package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.BlameLine
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.model.FileCommit
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.model.GrepMatch
import dev.remotecontrol.model.ReadReply
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

internal object FakeFiles : FileSource {
    override suspend fun list(path: String) = listOf(FileEntry("src", "src", dir = true))
    override suspend fun files(q: String) = listOf("src/lib/cart.ts", "src/app/cart/page.tsx").filter { "cart" in it && q.length >= 2 }
    override suspend fun code(q: String) = listOf(GrepMatch("src/lib/cart.ts", 12, "export function calcTotal(cart) {"))
    override suspend fun read(path: String) = ReadReply((1..10).joinToString("\n") { "val x$it = $it" })
    override suspend fun diff(path: String) = DiffReply("")
    override suspend fun blame(path: String) = (1..10).map { BlameLine(it, if (it < 5) "abc1234" else "def5678", if (it < 5) "Ana" else "Ben", 1_700_000_000, "s") }
    override suspend fun log(path: String) = listOf(FileCommit("abc1234", "Ana", 1_700_000_000, "Add cart totals"))
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class FilesTabTest {
    @get:Rule val rule = createComposeRule()

    private fun waitFor(text: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun typingShowsFileAndCodeResults() {
        rule.smallPhone { FilesTab("s1", emptyList(), source = FakeFiles) }
        rule.onNodeWithTag("files-search").performTextInput("cart")
        waitFor("page.tsx")
        rule.onNodeWithText("cart.ts").assertIsDisplayed()
        waitFor("calcTotal")
        rule.onNodeWithText("src/lib/cart.ts:12").assertIsDisplayed()
    }

    @Test fun tappingTwoLinesSelectsTheRange() {
        rule.smallPhone { FileViewScreen("s1", "src/a.kt", highlightLine = null, onClose = {}, onAsk = {}, onAttach = {}, source = FakeFiles) }
        waitFor("val x6")
        rule.onNodeWithText("val x6 = 6", substring = true).performClick()
        rule.onNodeWithText("val x8 = 8", substring = true).performClick()
        rule.onNodeWithText("Ask about lines 6–8").assertIsDisplayed()
    }

    @Test fun blameShowsAuthors() {
        rule.smallPhone { FileViewScreen("s1", "src/a.kt", highlightLine = null, onClose = {}, onAsk = {}, onAttach = {}, source = FakeFiles) }
        rule.onNodeWithText("Blame").performClick()
        waitFor("Ben")
        rule.onAllNodesWithText("Ana", substring = true).fetchSemanticsNodes().let { assert(it.isNotEmpty()) }
    }
}
