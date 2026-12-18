package dev.remotecontrol.model

import kotlinx.serialization.Serializable

/** One rules file on the computer (CLAUDE.md); [sections] are its `#`/`##` headings. Feature `rules`. */
@Serializable data class RuleFile(val path: String = "", val exists: Boolean = false, val sections: List<String> = emptyList(), val mtime: Long? = null)

/** One thing Claude Code remembered about the project (a file in its memory folder). */
@Serializable data class RememberedItem(val file: String, val name: String = "", val description: String = "", val type: String = "")

/** `rulesList`: the rules for every project, for this project, and what the AI remembered. */
@Serializable data class RulesList(val global: RuleFile = RuleFile(), val project: RuleFile = RuleFile(), val memories: List<RememberedItem> = emptyList())

/** `rulesRead`: a rules file's text and the version it is at. */
@Serializable data class RulesText(val path: String = "", val text: String = "", val mtime: Long? = null)
/** `rulesWrite`: the new version; [warning] when CLAUDE.md saved but kiro's copy couldn't be written. */
@Serializable data class RulesWriteReply(val mtime: Long? = null, val warning: String? = null)
/** `rulesAdd`: where the daemon put the rule ("global" or "project"). */
@Serializable data class RulesAddReply(val scope: String = "global", val path: String = "")
/** `memoryRead`. */
@Serializable data class MemoryDoc(val name: String = "", val type: String = "", val text: String = "")
