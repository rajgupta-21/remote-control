package dev.remotecontrol.ui.screens

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.remotecontrol.ui.components.smallPhone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySectionsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun noSwitchWhenTheComputerHasOnlyBoards() {
        rule.smallPhone { LibrarySections(LibrarySection.Boards, available = listOf(LibrarySection.Boards), onSection = {}) }
        rule.onNodeWithTag("library-sections").assertDoesNotExist()
    }

    @Test fun switchingSectionsReportsIt() {
        var picked: LibrarySection? = null
        rule.smallPhone { LibrarySections(LibrarySection.Boards, available = listOf(LibrarySection.Boards, LibrarySection.Knowledge), onSection = { picked = it }) }
        rule.onNodeWithText("Knowledge").performClick()
        assertEquals(LibrarySection.Knowledge, picked)
    }

    @Test fun sectionsFollowTheComputersFeatures() {
        assertEquals(listOf(LibrarySection.Boards), librarySections(knowledge = false))
        assertEquals(listOf(LibrarySection.Boards, LibrarySection.Knowledge), librarySections(knowledge = true))
    }

    @Test fun rulesSectionOnlyWithTheRulesFeature() {
        assertEquals(listOf(LibrarySection.Boards), librarySections(knowledge = false, rules = false))
        assertEquals(listOf(LibrarySection.Boards, LibrarySection.Rules), librarySections(knowledge = false, rules = true))
    }
}
