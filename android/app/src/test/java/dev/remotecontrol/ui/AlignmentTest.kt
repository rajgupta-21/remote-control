package dev.remotecontrol.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.screens.session.FakeFiles
import dev.remotecontrol.ui.screens.session.FileSource
import dev.remotecontrol.ui.screens.session.FilesTab
import dev.remotecontrol.ui.screens.FakeSchedules
import dev.remotecontrol.ui.screens.SchedulesPane
import dev.remotecontrol.ui.screens.board.FakeBoards
import dev.remotecontrol.ui.screens.design.DesignScreen
import dev.remotecontrol.ui.screens.knowledge.FakeKnowledge
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.ui.screens.knowledge.KnowledgeScreen
import dev.remotecontrol.ui.screens.rules.FakeRules
import dev.remotecontrol.ui.screens.rules.RulesScreen
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.R
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.SessionState
import dev.remotecontrol.model.SessionSummary
import dev.remotecontrol.model.SessionUi
import dev.remotecontrol.ui.components.ChatComposer
import dev.remotecontrol.ui.components.GroupItem
import dev.remotecontrol.ui.components.RcIcon
import dev.remotecontrol.ui.components.StatusDot
import dev.remotecontrol.ui.screens.ComputerScreen
import dev.remotecontrol.ui.screens.HomeScreen
import dev.remotecontrol.ui.screens.SessionsScreen
import dev.remotecontrol.ui.theme.Rc
import dev.remotecontrol.ui.theme.RcTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Things that must stand on one line do. Every check here comes from a fault seen in a picture of the real screen. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AlignmentTest {
    @get:Rule val rule = createComposeRule()
    private val width = 411.dp
    private val now = java.time.Instant.now().toString()
    private fun s(id: String, st: SessionState) = SessionUi(SessionSummary(id, "Task $id", "/p/shop", "shop", cli = "claude", state = st, createdAt = now, updatedAt = now))
    private val state = AppState(Conn.Online(48), Machine("m", "Mac"), listOf(s("a", SessionState.error), s("b", SessionState.working)).associateBy { it.summary.id })
    private fun same(what: String, a: Dp, b: Dp) = assertEquals(what, a.value, b.value, 0.6f)
    /** A header button is 48 dp wide with a 16 dp icon in the middle: its icon ends on the gutter like the cards below it. */
    private fun iconEndsOnGutter(description: String) =
        same("$description icon", width - Rc.gutter, rule.onNodeWithContentDescription(description).getUnclippedBoundsInRoot().right - 16.dp)

    @Test fun homeSearchEndsOnTheGutter() {
        rule.setContent { RcTheme { HomeScreen(state, null, null, {}, {}, {}, laptopSessions = { emptyList() }) } }
        iconEndsOnGutter("Search")
    }
    @Test fun sessionsNewEndsOnTheGutter() {
        rule.setContent { RcTheme { SessionsScreen(state, {}, {}, {}) } }
        iconEndsOnGutter("New session")
        same("failed", width - Rc.gutter - Rc.itemPadH, rule.onNodeWithText("failed", useUnmergedTree = true).getUnclippedBoundsInRoot().right)
    }
    @Test fun computerSettingsEndsOnTheGutter() {
        rule.setContent { RcTheme { ComputerScreen(state, {}) } }
        iconEndsOnGutter("Settings")
        same("Switch", width - Rc.gutter - Rc.itemPadH, rule.onNodeWithText("Switch", useUnmergedTree = true).getUnclippedBoundsInRoot().right)
    }
    @Test fun rowTitlesStartOnOneLineWithADotOrAnIcon() {
        rule.setContent { RcTheme { Column {
            GroupItem("dot row", leading = { StatusDot(SessionState.idle) })
            GroupItem("icon row", leading = { RcIcon(R.drawable.ic_clock) })
        } } }
        same("titles", rule.onNodeWithText("dot row", useUnmergedTree = true).getUnclippedBoundsInRoot().left, rule.onNodeWithText("icon row", useUnmergedTree = true).getUnclippedBoundsInRoot().left)
    }
    @Test fun messageBoxPartsStandOnOneLine() {
        rule.setContent { RcTheme { ChatComposer("", {}, "Reply", true, {}, emptyList(), {}, {}) } }
        fun mid(b: androidx.compose.ui.unit.DpRect) = (b.top + b.bottom) / 2
        val plus = mid(rule.onNodeWithContentDescription("Attach").getUnclippedBoundsInRoot())
        same("text", plus, mid(rule.onNodeWithText("Reply").getUnclippedBoundsInRoot()))
        same("send", plus, mid(rule.onNodeWithContentDescription("Send").getUnclippedBoundsInRoot()))
    }

    // ---- the Library pages, Schedules and Files ----

    private val library = AppState(Conn.Online(48), Machine("m", "Mac", features = listOf(Feature.BOARDS, Feature.KNOWLEDGE, Feature.RULES)))
    private fun waitFor(text: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun titleStandsLikeTheOtherTabs() = rule.onAllNodesWithText("Library")[0].getUnclippedBoundsInRoot().let { same("Library title", 32.dp, (it.top + it.bottom) / 2) }

    @Test fun boardsHeader() {
        rule.setContent { RcTheme { DesignScreen(library, "/p/shop", {}, {}, boardsSource = FakeBoards()) } }
        iconEndsOnGutter("New design"); titleStandsLikeTheOtherTabs()
    }
    @Test fun knowledgeHeader() {
        KnowledgeCache.clear()
        rule.setContent { RcTheme { KnowledgeScreen(library, {}, {}, source = FakeKnowledge()) } }
        waitFor("tap a dot")
        iconEndsOnGutter("Search notes"); titleStandsLikeTheOtherTabs()
        same("hint", Rc.gutter, rule.onNodeWithText("tap a dot", substring = true).getUnclippedBoundsInRoot().left)
        same("zoom", width - Rc.gutter, rule.onNodeWithContentDescription("Zoom in").getUnclippedBoundsInRoot().right)
    }
    @Test fun rulesHeaderAndMemories() {
        rule.setContent { RcTheme { RulesScreen(library, "/p/shop", {}, {}, { _, _ -> }, { _, _ -> }, source = FakeRules()) } }
        waitFor("Never restart rc")
        titleStandsLikeTheOtherTabs()
        same("hint", Rc.gutter, rule.onNodeWithText("rc puts it in", substring = true).getUnclippedBoundsInRoot().left)
        // the word stands 8 dp inside its coloured tag; the tag ends on the line
        same("memory tag", width - Rc.gutter - Rc.itemPadH - Rc.space.s, rule.onNodeWithText("feedback", useUnmergedTree = true).getUnclippedBoundsInRoot().right)
    }
    /** A list that could not be read is not an empty list. */
    @Test fun designsThatCouldNotBeLoadedDoNotSayThereAreNone() {
        rule.setContent { RcTheme { DesignScreen(library, "/p/shop", {}, {}, boardsSource = FakeBoards()) } }
        waitFor("Couldn't load the designs")
        rule.onAllNodesWithText("No designs yet").assertCountEquals(0)
        rule.onNodeWithText("Try again").assertExists()
    }
    @Test fun noSchedulesOffersOneWayToMakeOne() {
        rule.setContent { RcTheme { SchedulesPane(emptyList(), {}, FakeSchedules()) } }
        waitFor("No schedules yet")
        rule.onAllNodesWithText("New schedule").assertCountEquals(1)
        rule.onAllNodesWithText("Create a schedule").assertCountEquals(0)
    }
    private class Folder(val fail: Boolean) : FileSource by FakeFiles {
        override suspend fun list(path: String) = if (fail) throw RcException("timeout", "x") else listOf(FileEntry("src", "src", dir = true), FileEntry("build.gradle", "build.gradle", dir = false))
    }
    @Test fun foldersAndFilesStartOnOneLine() {
        rule.setContent { RcTheme { FilesTab("s", emptyList(), source = Folder(false)) } }
        waitFor("build.gradle")
        same("file name", rule.onNodeWithText("src", useUnmergedTree = true).getUnclippedBoundsInRoot().left, rule.onNodeWithText("build.gradle", useUnmergedTree = true).getUnclippedBoundsInRoot().left)
    }
    @Test fun aFolderThatCouldNotBeReadDoesNotSayItIsEmpty() {
        rule.setContent { RcTheme { FilesTab("s", emptyList(), source = Folder(true)) } }
        waitFor("Couldn't load this folder")
        rule.onAllNodesWithText("This folder is empty", substring = true).assertCountEquals(0)
        rule.onNodeWithText("Try again").assertExists()
    }

    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    @Test fun meterNamesStayInOnePieceOnASmallPhoneWithLargeText() {
        rule.setContent { RcTheme(textSize = dev.remotecontrol.ui.theme.TextSize.large) { dev.remotecontrol.ui.screens.ComputerHealth(dev.remotecontrol.model.MachineStats(23, 61, 84, true)) } }
        fun height(t: String) = rule.onNodeWithText(t).getUnclippedBoundsInRoot().let { it.bottom - it.top }
        same("Memory", height("CPU"), height("Memory"))
        same("Charging", height("CPU"), height("Charging"))
    }
}
