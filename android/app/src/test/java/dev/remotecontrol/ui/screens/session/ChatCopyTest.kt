package dev.remotecontrol.ui.screens.session

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Item
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.state.Store
import dev.remotecontrol.ui.components.CopyChoice
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Copying from the chat: the tool-line long-press menu and the code block copy icon. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class ChatCopyTest {
    @get:Rule val rule = createComposeRule()

    private val sum = SessionSummary(
        id = "s1", title = "Fix checkout total rounding", cwd = "/p/storefront", project = "storefront", branch = "feat/checkout",
        cli = "claude", askBefore = AskBefore.risky, state = SessionState.working, createdAt = "x", updatedAt = "x",
    )
    private lateinit var clip: ClipboardManager

    private fun show(vararg items: Item) = rule.smallPhone {
        clip = LocalClipboardManager.current
        ChatTab(SessionUi(sum, timeline = items.toList()))
    }

    private val longPath = "/home/me/projects/storefront/src/features/checkout/components/summary/CheckoutOrderSummaryTotalsCalculator.tsx"

    @Test fun longPressOnToolLineCopiesTheFullFileNameAndPath() {
        Store.errors.value = null
        show(Item.Tool("t1", "read", "Read $longPath", "completed", paths = listOf(longPath), output = "1 export function total() {}"))
        rule.onNodeWithText("Read $longPath").performTouchInput { longClick() }
        // The menu shows the whole title, not the ellipsized one-line version.
        rule.onNodeWithTag("copy-menu-full").assertTextEquals("Read $longPath")
        rule.onNodeWithText("Copy file name").performClick()
        assertEquals("CheckoutOrderSummaryTotalsCalculator.tsx", clip.getText()?.text)
        assertEquals("Copied", Store.errors.value)

        rule.onNodeWithText("Read $longPath").performTouchInput { longClick() }
        rule.onNodeWithText("Copy path").performClick()
        assertEquals(longPath, clip.getText()?.text)
        // Long-press opened the menu only; the output stayed closed.
        rule.onNodeWithText("1 export function total() {}").assertDoesNotExist()
    }

    @Test fun longPressOnARunCommandCopiesTheCommand() {
        show(Item.Tool("t1", "execute", "`npm test -- --run src/features/checkout/summary.test.ts`", "completed"))
        rule.onNodeWithText("`npm test -- --run src/features/checkout/summary.test.ts`").performTouchInput { longClick() }
        rule.onNodeWithText("Copy command").performClick()
        assertEquals("npm test -- --run src/features/checkout/summary.test.ts", clip.getText()?.text)
    }

    @Test fun tapStillExpandsTheOutputAndDoesNotOpenTheMenu() {
        show(Item.Tool("t1", "execute", "npm test", "completed", output = "PASS cart.test.ts"))
        rule.onNodeWithText("npm test").performClick()
        rule.onNodeWithText("PASS cart.test.ts").assertIsDisplayed()
        rule.onNodeWithText("Copy full title").assertDoesNotExist()
        rule.onNodeWithText("npm test").performClick()
        rule.onNodeWithText("PASS cart.test.ts").assertDoesNotExist()
    }

    @Test fun screenReadersGetACopyActionOnToolLines() {
        show(Item.Tool("t1", "edit", "Edit src/lib/cart.ts", "completed"))
        val actions = rule.onNodeWithText("Edit src/lib/cart.ts").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val copy = actions.single { it.label == "Copy" }
        rule.runOnIdle { copy.action() }
        rule.onNodeWithText("Copy path").assertIsDisplayed()
    }

    @Test fun codeBlockCopyIconCopiesTheExactCode() {
        val code = "fun total(items: List<Int>) =\n    items.sum()  // keep spaces\n\tdone()"
        show(Item.AgentText.of("a1", "Here is the fix:\n\n```kotlin\n$code\n```\n\nThat should do it."))
        rule.onNodeWithContentDescription("Copy code").performClick()
        assertEquals(code, clip.getText()?.text)
    }

    @Test fun messagesStillRenderInsideTheirSelectionContainers() {
        show(Item.UserMsg("u1", "fix the rounding"), Item.AgentText.of("a1", "Done, see **cart.ts**."), Item.Notice("n1", "Turn ended", false))
        rule.onNodeWithText("fix the rounding").assertIsDisplayed()
        rule.onNodeWithText("Done, see cart.ts.").assertIsDisplayed()
        rule.onNodeWithText("Turn ended").assertIsDisplayed()
    }

    @Test fun copyChoicesFindTheFileInTheTitleWhenThereAreNoPaths() {
        val c = toolCopyChoices(Item.Tool("t1", "read", "Read `src/lib/cart.ts`", "completed"))
        assertEquals(listOf(
            CopyChoice("Copy file name", "cart.ts"), CopyChoice("Copy path", "src/lib/cart.ts"), CopyChoice("Copy full title", "Read `src/lib/cart.ts`"),
        ), c)
        // A bare file name: "Copy path" already is the name, so no separate "Copy file name".
        assertEquals(listOf("Copy path", "Copy full title"), toolCopyChoices(Item.Tool("t2", "read", "Read README.md", "completed")).map { it.label })
        assertEquals("README.md", pathInTitle("Read README.md"))
        assertEquals(null, pathInTitle("Fetch https://example.com/a/b"))
        // A command's title is the command itself, so it isn't offered twice.
        val run = toolCopyChoices(Item.Tool("t3", "execute", "npm test", "completed"))
        assertEquals(listOf("Copy command"), run.map { it.label })
        assertTrue(toolCopyChoices(Item.Tool("t4", "edit", "Edit 2 files", "completed", paths = listOf("a/x.ts", "b/y.ts"))).any { it.label == "Copy paths" && it.text == "a/x.ts\nb/y.ts" })
    }
}
