package dev.remotecontrol.ui.screens.knowledge

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.data.Appearance
import dev.remotecontrol.knowledge.KnowledgeCache
import dev.remotecontrol.model.AppState
import dev.remotecontrol.model.AskBefore
import dev.remotecontrol.model.Conn
import dev.remotecontrol.model.Feature
import dev.remotecontrol.model.KJob
import dev.remotecontrol.model.KSettings
import dev.remotecontrol.model.KStep
import dev.remotecontrol.model.KUpdate
import dev.remotecontrol.model.KVault
import dev.remotecontrol.model.Machine
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.net.RcException
import dev.remotecontrol.ui.components.smallPhone
import dev.remotecontrol.ui.screens.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h640dp")
class KnowledgeSettingsScreenTest {
    @get:Rule val rule = createComposeRule()
    private val state = AppState(conn = Conn.Online(10), machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE)))

    @Before fun reset() = KnowledgeCache.clear()

    private fun waitForTag(tag: String) = rule.waitUntil(3_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(t: String) = rule.waitUntil(3_000) { rule.onAllNodesWithText(t, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun show(src: FakeKnowledge) = rule.smallPhone { KnowledgeSettingsScreen(state, onBack = {}, source = src, pollMs = 20) }

    @Test fun showsTheMockupsSectionsAndCounts() {
        show(FakeKnowledge(KSettings(enabled = true)))
        waitForText("Build a knowledge graph")
        listOf("Turns chats, code and designs into linked notes", "WHAT GOES IN", "Chats", "Code structure (AST)", "Designs & boards", "Project notes",
            "WHEN TO UPDATE", "After each chat", "Daily", "When I ask", "USE IT", "Give new sessions memory", "Keep an Obsidian vault",
            "Markdown notes with [[links]] in ~/rc-knowledge").forEach { rule.onNodeWithText(it).assertExists() }
        waitForText("notes")
        rule.onNodeWithText("6").performScrollTo().assertIsDisplayed() // notes
        rule.onNodeWithText("5").assertExists() // links
        rule.onNodeWithText("2").assertExists() // chats
        rule.onNodeWithText("Built and stored on your computer. Extracting ideas from chats uses Claude, so it counts toward your usage.").assertExists()
    }

    @Test fun masterSwitchSendsOnlyThatKey() {
        val src = FakeKnowledge(KSettings(enabled = false))
        show(src)
        waitForTag("kset-enabled")
        rule.onNodeWithTag("kset-rebuild").performScrollTo().assertIsNotEnabled() // nothing to rebuild while off
        rule.onNodeWithTag("kset-enabled").performScrollTo().performClick()
        rule.waitUntil(3_000) { src.calls.any { it.startsWith("set:") } }
        assertEquals("""set:{"enabled":true}""", src.calls.first { it.startsWith("set:") })
        rule.waitUntil(3_000) { "graph" in src.calls } // turning on loads the counts
        assertTrue(KnowledgeCache.get("m")!!.enabled)
    }

    @Test fun togglesAndUpdateModeArePatches() {
        val src = FakeKnowledge(KSettings(enabled = true))
        show(src)
        waitForTag("kset-notes")
        rule.onNodeWithTag("kset-notes").performScrollTo().performClick()
        rule.onNodeWithTag("kset-update").performScrollTo()
        rule.onNodeWithText("Daily").performClick()
        rule.onNodeWithTag("kset-memory").performScrollTo().performClick()
        rule.waitUntil(3_000) { src.calls.count { it.startsWith("set:") } == 3 }
        assertEquals(
            listOf("""set:{"projectNotes":true}""", """set:{"update":"daily"}""", """set:{"memory":true}"""),
            src.calls.filter { it.startsWith("set:") },
        )
        assertEquals(KUpdate.DAILY, src.settings.update)
    }

    @Test fun aFailedSaveUndoesTheSwitch() {
        val src = FakeKnowledge(KSettings(enabled = true)).apply { setError = RcException("bad_request", "Vault path must be inside your home folder") }
        show(src)
        waitForTag("kset-vault")
        rule.onNodeWithTag("kset-vault").performScrollTo().performClick()
        waitForText("Vault path must be inside your home folder")
        rule.onNodeWithTag("kset-vault-path").assertDoesNotExist() // switched back off
    }

    @Test fun withNotesTheVaultRowsBecomeNotesFolderAndExport() {
        val src = FakeKnowledge(KSettings(enabled = true))
        rule.smallPhone { KnowledgeSettingsScreen(state.copy(machine = Machine("m", "mac", features = listOf(Feature.KNOWLEDGE, Feature.NOTES))), onBack = {}, source = src, pollMs = 20) }
        waitForTag("kset-vault-path")
        rule.onNodeWithText("Keep an Obsidian vault").assertDoesNotExist()
        rule.onNodeWithText("Notes folder").assertExists() // always shown, whatever the switch says
        rule.onNodeWithText("Also export rc's notes to the vault").assertExists()
        rule.onNodeWithTag("kset-personal-copy").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("The AI can read these notes. rc blocks its note tools from changing them, and blocks file edits it asks permission for. In 'Accept edits' or 'Bypass permissions' mode, file edits are not blocked.").assertExists()
        rule.onNodeWithTag("kset-vault").performScrollTo().performClick()
        rule.waitUntil(3_000) { src.calls.any { it.startsWith("set:") } }
        assertEquals("""set:{"vault":{"enabled":true}}""", src.calls.first { it.startsWith("set:") })
    }

    @Test fun withoutNotesThereIsNoPersonalProjectsCopy() {
        show(FakeKnowledge(KSettings(enabled = true)))
        waitForTag("kset-vault")
        rule.onNodeWithTag("kset-personal-copy").assertDoesNotExist()
    }

    @Test fun vaultFolderCanBeChanged() {
        val src = FakeKnowledge(KSettings(enabled = true, vault = KVault(true, "~/rc-knowledge")))
        show(src)
        waitForTag("kset-vault-path")
        rule.onNodeWithTag("kset-vault-path").performScrollTo().performClick()
        rule.onNodeWithTag("kvault-field").performTextClearance()
        rule.onNodeWithTag("kvault-field").performTextInput("~/notes/rc")
        rule.onNodeWithTag("kvault-save").performClick()
        rule.waitUntil(3_000) { src.calls.any { it.startsWith("set:") } }
        assertEquals("""set:{"vault":{"enabled":true,"path":"~/notes/rc"}}""", src.calls.first { it.startsWith("set:") })
    }

    @Test fun rebuildPollsTheJobAndRefreshesCounts() {
        val src = FakeKnowledge(KSettings(enabled = true)).apply {
            jobs = mutableListOf(KJob(steps = listOf(KStep("Read 12 messages", "running"))), KJob("committed", listOf(KStep("Read 12 messages", "done"))))
        }
        show(src)
        waitForTag("kset-rebuild")
        rule.onNodeWithTag("kset-rebuild").performScrollTo().performClick()
        rule.waitUntil(3_000) { src.calls.count { it == "job:r1" } >= 2 }
        rule.waitUntil(3_000) { src.calls.count { it == "graph" } >= 2 }
        assertTrue("rebuild" in src.calls)
    }

    @Test fun deleteAsksWithANamedConfirmation() {
        val src = FakeKnowledge(KSettings(enabled = true))
        show(src)
        waitForText("6")
        rule.onNodeWithTag("kset-delete").performScrollTo().performClick()
        rule.onNodeWithText("Delete the knowledge graph?").assertIsDisplayed()
        rule.onNodeWithText("This removes 6 notes and 5 links", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertFalse("delete" in src.calls)
        rule.onNodeWithTag("kset-delete").performClick()
        rule.onNodeWithTag("kset-delete-confirm").performClick()
        rule.waitUntil(3_000) { "delete" in src.calls }
        rule.waitUntil(3_000) { rule.onAllNodesWithText("0").fetchSemanticsNodes().size >= 3 }
    }

    // ---- Settings → Knowledge graph ----

    @Test fun settingsRowOnlyWithTheFeature() {
        var opened = 0
        rule.smallPhone {
            SettingsScreen(state, NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {}, onKnowledge = { opened++ })
        }
        rule.onNodeWithTag("knowledge-settings").performScrollTo().performClick()
        assertEquals(1, opened)
        rule.onNodeWithTag("tab-Knowledge").assertExists()
    }

    @Test fun noSettingsRowForAnOlderComputer() {
        rule.smallPhone {
            SettingsScreen(state.copy(machine = Machine("m", "mac")), NotifyPrefs(), Appearance(), AskBefore.risky, onPair = {}, onNavigate = {}, onNotify = {}, onAppearance = {}, onAskDefault = {})
        }
        rule.onNodeWithTag("knowledge-settings").assertDoesNotExist()
        rule.onNodeWithTag("tab-Knowledge").assertDoesNotExist()
    }
}
