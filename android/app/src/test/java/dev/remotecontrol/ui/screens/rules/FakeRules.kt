package dev.remotecontrol.ui.screens.rules

import dev.remotecontrol.model.MemoryDoc
import dev.remotecontrol.model.RememberedItem
import dev.remotecontrol.model.RuleFile
import dev.remotecontrol.model.RulesAddReply
import dev.remotecontrol.model.RulesList
import dev.remotecontrol.model.RulesText
import dev.remotecontrol.net.RcException
import dev.remotecontrol.rules.RulesSource

class FakeRules(
    var global: RulesText = RulesText("/h/.claude/CLAUDE.md", "# Rules\n- be kind\n", 1),
    var projectExists: Boolean = false,
    val memories: MutableList<RememberedItem> = mutableListOf(RememberedItem("never-restart.md", "Never restart rc", "cuts you off", "feedback")),
) : RulesSource {
    val calls = mutableListOf<String>()
    var writeError: RcException? = null
    override suspend fun list(project: String) = RulesList(
        RuleFile(global.path, true, listOf("Rules"), global.mtime), RuleFile("$project/CLAUDE.md", projectExists), memories.toList(),
    ).also { calls += "list" }
    override suspend fun read(scope: String, project: String) = global.also { calls += "read:$scope" }
    override suspend fun write(scope: String, project: String, text: String, baseMtime: Long?): dev.remotecontrol.model.RulesWriteReply {
        calls += "write:$scope:$baseMtime"
        writeError?.let { throw it }
        global = global.copy(text = text, mtime = (baseMtime ?: 0) + 1); return dev.remotecontrol.model.RulesWriteReply(global.mtime)
    }
    override suspend fun add(project: String, text: String) = RulesAddReply("global", global.path).also { calls += "add:$text" }
    override suspend fun readMemory(project: String, file: String) = MemoryDoc("Never restart rc", "feedback", "You drive Claude from your phone.").also { calls += "readMemory:$file" }
    override suspend fun deleteMemory(project: String, file: String) { calls += "deleteMemory:$file"; memories.removeAll { it.file == file } }
}
