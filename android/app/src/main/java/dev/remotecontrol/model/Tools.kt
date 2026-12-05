package dev.remotecontrol.model

/** Coding tools the laptop has installed (kiro-cli, Claude Code, …), in the daemon's order. */
fun installedTools(clis: List<CliInfo>): List<CliInfo> = clis.filter { it.installed }

fun CliInfo.ready(): Boolean = installed && loggedIn != false

/** The tool to preselect: the last one used if it's ready, else the first ready one, else the first installed. */
fun defaultTool(clis: List<CliInfo>, last: String?): CliInfo? {
    val tools = installedTools(clis)
    return tools.firstOrNull { it.id == last && it.ready() } ?: tools.firstOrNull { it.ready() } ?: tools.firstOrNull()
}
