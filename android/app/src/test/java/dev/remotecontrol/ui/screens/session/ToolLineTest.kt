package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.model.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolLineTest {
    private fun run(id: String, title: String = "Run Command", command: String? = "ls", status: String = "completed") =
        Item.Tool(id, "execute", title, status, command = command)
    private fun read(id: String) = Item.Tool(id, "read", "Read a.kt", "completed")
    private fun text(id: String) = Item.AgentText.of(id, "ok")

    @Test fun genericTitleShowsTheCommand() = assertEquals("ls -la", commandSummary(run("1", command = "ls -la")))
    @Test fun specificTitleIsKept() = assertNull(commandSummary(run("1", title = "npm test")))
    @Test fun noCommandNoSummary() = assertNull(commandSummary(run("1", command = null)))

    @Test fun threeToolsInARowFoldIntoOneGroup() {
        val out = groupTools(listOf(text("a"), run("1"), run("2"), read("3"), text("b")))
        assertEquals(3, out.size)
        assertEquals(listOf("1", "2", "3"), (out[1] as ToolGroup).tools.map { it.id })
    }

    @Test fun twoToolsStayAsTheyAre() = assertEquals(4, groupTools(listOf(text("a"), run("1"), run("2"), text("b"))).size)

    @Test fun aFailedToolIsNeverHidden() {
        val out = groupTools(listOf(run("1"), run("2", status = "failed"), run("3")))
        assertEquals(3, out.size)
    }

    @Test fun groupSummaryCountsCommandsAndFiles() =
        assertEquals("Ran 2 commands · read 1 file", ToolGroup(listOf(run("1"), run("2"), read("3"))).summary())
}
