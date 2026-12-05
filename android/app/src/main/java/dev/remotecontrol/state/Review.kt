package dev.remotecontrol.state

/** A note left on one line of a diff, sent to the agent later as part of a review. */
data class ReviewComment(val path: String, val line: Int, val text: String)

/** The message sent to the agent for a batch of review comments. */
fun reviewPrompt(list: List<ReviewComment>): String =
    "Review comments:\n" + list.joinToString("\n") { "- ${it.path}:${it.line} — ${it.text}" }
