package dev.remotecontrol.state

import dev.remotecontrol.model.ChangeFile
import dev.remotecontrol.ui.screens.session.groupByFolder
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewTest {
    @Test fun reviewPromptListsEachCommentOnItsOwnLine() {
        val text = reviewPrompt(listOf(ReviewComment("src/a.ts", 12, "use cents"), ReviewComment("b.ts", 3, "rename")))
        assertEquals("Review comments:\n- src/a.ts:12 — use cents\n- b.ts:3 — rename", text)
    }

    @Test fun groupByFolderPutsSessionFilesFirstThenSortsFoldersAndNames() {
        val files = listOf(
            ChangeFile("src/z.ts", "M", fromSession = true),
            ChangeFile("README.md", "M", fromSession = true),
            ChangeFile("src/a.ts", "A", fromSession = true),
            ChangeFile("lib/x.ts", "M", fromSession = true),
            ChangeFile("aaa/other.ts", "M", fromSession = false),
        )
        val g = groupByFolder(files)
        assertEquals(listOf("./", "lib", "src", "aaa"), g.map { it.first })
        assertEquals(listOf("src/a.ts", "src/z.ts"), g[2].second.map { it.path })
    }
}
