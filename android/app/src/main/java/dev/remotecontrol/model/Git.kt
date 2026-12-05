package dev.remotecontrol.model

import kotlinx.serialization.Serializable

@Serializable data class RepoFile(val path: String, val status: String, val staged: Boolean, val added: Int = 0, val removed: Int = 0)
@Serializable data class RepoStatus(
    val branch: String? = null, val detached: Boolean = false, val upstream: String? = null,
    val ahead: Int = 0, val behind: Int = 0, val hasRemote: Boolean = false, val hasCommits: Boolean = true,
    val files: List<RepoFile> = emptyList(),
)
@Serializable data class ShaReply(val sha: String = "")
@Serializable data class PushReply(val branch: String = "", val setUpstream: Boolean = false)
@Serializable data class PullReply(val updated: Boolean = false)
@Serializable data class StashEntry(val ref: String, val message: String, val time: Long = 0)
@Serializable data class StashReply(val stashes: List<StashEntry> = emptyList())
@Serializable data class BranchInfo(val name: String, val remote: Boolean = false, val upstream: String? = null, val ahead: Int = 0, val behind: Int = 0, val time: Long = 0)
@Serializable data class BranchesReply(val current: String? = null, val branches: List<BranchInfo> = emptyList())
/** One commit in the history; [time] is unix seconds, [refs] are labels like "HEAD -> main", "origin/main", "tag: v1". */
@Serializable data class LogCommit(val sha: String, val parents: List<String> = emptyList(), val author: String = "", val time: Long = 0, val subject: String = "", val refs: List<String> = emptyList(), val body: String = "")
@Serializable data class LogReply(val commits: List<LogCommit> = emptyList(), val next: String? = null)
@Serializable data class CommitFile(val path: String, val status: String, val added: Int = 0, val removed: Int = 0)
@Serializable data class ShowReply(val commit: LogCommit, val files: List<CommitFile> = emptyList(), val diff: String = "", val truncated: Boolean = false)
@Serializable data class UrlReply(val url: String = "")
@Serializable data class MessageReply(val message: String = "")
