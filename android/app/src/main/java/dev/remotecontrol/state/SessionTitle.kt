package dev.remotecontrol.state

/** How a name typed in the new-session sheet reaches the daemon. */
sealed interface TitlePlan {
    data object None : TitlePlan
    /** The daemon accepts `title` in `newSession`. */
    data class InRequest(val title: String) : TitlePlan
    /** Older daemon: create, then `renameSession`. */
    data class RenameAfter(val title: String) : TitlePlan
}

fun titlePlan(name: String?, daemonTakesTitle: Boolean): TitlePlan {
    val t = name?.trim().orEmpty()
    return when {
        t.isEmpty() -> TitlePlan.None
        daemonTakesTitle -> TitlePlan.InRequest(t)
        else -> TitlePlan.RenameAfter(t)
    }
}
