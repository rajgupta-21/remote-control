package dev.remotecontrol.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.remotecontrol.ui.components.Segmented

/** What the Library tab holds: what the agent made (boards and designs) and what it knows (the knowledge graph). */
enum class LibrarySection(val label: String) { Boards("Boards"), Knowledge("Knowledge"), Rules("Rules") }

/** The sections this computer offers: Knowledge with the knowledge graph feature, Rules with the rules feature. */
fun librarySections(knowledge: Boolean, rules: Boolean = false): List<LibrarySection> =
    LibrarySection.entries.filter { (it != LibrarySection.Knowledge || knowledge) && (it != LibrarySection.Rules || rules) }

/** [librarySections] for this computer. */
fun librarySections(m: dev.remotecontrol.model.Machine?): List<LibrarySection> =
    librarySections(m?.has(dev.remotecontrol.model.Feature.KNOWLEDGE) == true, m?.has(dev.remotecontrol.model.Feature.RULES) == true)

/** The switch under the Library title; nothing when there is only one section. */
@Composable
fun LibrarySections(section: LibrarySection, available: List<LibrarySection>, onSection: (LibrarySection) -> Unit, modifier: Modifier = Modifier) {
    if (available.size < 2) return
    Box(modifier.testTag("library-sections")) {
        Segmented(available.map { it.label }, available.indexOf(section).coerceAtLeast(0)) { i -> if (available[i] != section) onSection(available[i]) }
    }
}
