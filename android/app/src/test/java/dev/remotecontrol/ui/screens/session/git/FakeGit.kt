package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.model.BranchInfo
import dev.remotecontrol.model.BranchesReply
import dev.remotecontrol.model.LogCommit
import dev.remotecontrol.model.LogReply
import dev.remotecontrol.model.RepoFile
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.model.ShowReply
import dev.remotecontrol.model.StashEntry

class FakeGit(var st: RepoStatus = RepoStatus(
    branch = "feat/checkout", upstream = "origin/feat/checkout", ahead = 2, hasRemote = true,
    files = listOf(RepoFile("src/lib/cart.ts", "M", true, 18, 7), RepoFile("src/app/page.tsx", "M", false, 9, 12)),
)) : GitSource {
    val calls = mutableListOf<String>()
    var prError: Throwable? = null
    var pages: Map<String?, LogReply>? = null
    val commits = listOf(
        LogCommit("m".repeat(40), listOf("a".repeat(40), "b".repeat(40)), "Claude", 0, "Merge side", listOf("HEAD -> feat/checkout")),
        LogCommit("a".repeat(40), listOf("r".repeat(40)), "Claude", 0, "fix(cart): compute totals in integer cents"),
        LogCommit("b".repeat(40), listOf("r".repeat(40)), "you", 0, "side work", listOf("origin/side")),
        LogCommit("r".repeat(40), emptyList(), "you", 0, "init"),
    )
    override suspend fun status() = st.also { calls += "status" }
    override suspend fun stage(paths: List<String>) { calls += "stage $paths" }
    override suspend fun unstage(paths: List<String>) { calls += "unstage $paths" }
    override suspend fun commit(message: String, amend: Boolean, push: Boolean): String { calls += "commit $message $amend $push"; return "abc1234" }
    override suspend fun push() { calls += "push" }
    override suspend fun pull(): Boolean { calls += "pull"; return true }
    override suspend fun fetch() { calls += "fetch" }
    override suspend fun stash(action: String, ref: String?, message: String?): List<StashEntry> { calls += "stash $action $ref"; return listOf(StashEntry("stash@{0}", "WIP on main: wip", 0)) }
    override suspend fun branches() = BranchesReply("feat/checkout", listOf(BranchInfo("feat/checkout"), BranchInfo("main"), BranchInfo("origin/main", remote = true)))
    override suspend fun createBranch(name: String) { calls += "create $name" }
    override suspend fun switch(name: String) { calls += "switch $name" }
    override suspend fun log(cursor: String?): LogReply { calls += "log $cursor"; return pages?.get(cursor) ?: LogReply(commits) }
    override suspend fun show(sha: String) = ShowReply(commits.first { it.sha == sha })
    override suspend fun revertCommit(sha: String): String { calls += "revert $sha"; return "x" }
    override suspend fun cherryPick(sha: String): String { calls += "pick $sha"; return "x" }
    override suspend fun createPr(): String { prError?.let { throw it }; calls += "pr"; return "https://github.com/o/r/pull/1" }
    override suspend fun suggest() = "fix(cart): compute totals in integer cents"
}
