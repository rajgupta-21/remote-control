package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.R
import dev.remotecontrol.model.PermissionRequest

/** One small fact about what an approval would do, shown under the command. */
data class Hint(val icon: Int, val text: String)

private val NETWORK = Regex("""\b(curl|wget|https?://|npm (i|install|publish)\b|pnpm (add|install)|yarn add|pip3? install|git (push|pull|fetch|clone)|brew install|apt(-get)? install)""")
private val DESTRUCTIVE = Regex("""(\brm\s+-[a-z]*[rf]|git reset --hard|git clean -[a-z]*f|\bDROP\s+(TABLE|DATABASE)\b|\bmkfs\b|>\s*/dev/sd|git push\s+.*--force)""", RegexOption.IGNORE_CASE)

/** What the request touches: always the project, plus network / destructive / which file it writes. */
fun riskHints(req: PermissionRequest, project: String): List<Hint> {
    val what = req.detail ?: req.title
    val out = mutableListOf(Hint(R.drawable.ic_folder, project))
    when (req.kind) {
        "execute" -> {
            if (DESTRUCTIVE.containsMatchIn(what)) out += Hint(R.drawable.ic_trash, "destructive")
            else if (NETWORK.containsMatchIn(what)) out += Hint(R.drawable.ic_globe, "uses the network")
        }
        "fetch" -> out += Hint(R.drawable.ic_globe, "uses the network")
        "edit", "delete", "move" -> out += Hint(R.drawable.ic_edit, "writes ${what.lineSequence().first().trim()}")
    }
    return out
}
