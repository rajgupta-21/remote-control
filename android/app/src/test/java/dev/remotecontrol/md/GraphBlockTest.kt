package dev.remotecontrol.md

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.theme.RcTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GraphBlockTest {
    @get:Rule val rule = createComposeRule()

    private val mermaid = "Flow:\n```mermaid\ngraph TD\nA[Start] --> B{Ok?}\nB -->|yes| C[Ship]\nB -->|no| A\n```"

    @Test fun mermaidBlockIsDrawnAsAGraphAndCanShowItsSource() {
        rule.setContent { RcTheme { MarkdownView(mermaid) } }
        rule.onNodeWithTag("md-graph").assertExists()
        rule.onNodeWithText("graph TD", substring = true).assertDoesNotExist()
        rule.onNodeWithTag("graph-source").performClick()
        rule.onNodeWithText("graph TD", substring = true).assertExists()
    }

    @Test fun ordinaryCodeStaysACodeBlock() {
        rule.setContent { RcTheme { MarkdownView("```kotlin\nval a = b -> c\n```\n```\nnot -> a graph\nplain line\n```") } }
        rule.onAllNodesWithTag("md-graph").assertCountEquals(0)
        rule.onAllNodesWithTag("code-copy").assertCountEquals(2)
    }
}
