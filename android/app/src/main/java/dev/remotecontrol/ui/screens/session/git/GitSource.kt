package dev.remotecontrol.ui.screens.session.git

import dev.remotecontrol.model.BranchesReply
import dev.remotecontrol.model.LogReply
import dev.remotecontrol.model.RepoStatus
import dev.remotecontrol.model.ShowReply
import dev.remotecontrol.model.StashEntry
import dev.remotecontrol.state.Store

/** Everything the Git tab asks the computer. Tests pass a fake. */
interface GitSource {
    suspend fun status(): RepoStatus
    suspend fun stage(paths: List<String>)
    suspend fun unstage(paths: List<String>)
    suspend fun commit(message: String, amend: Boolean, push: Boolean): String
    suspend fun push()
    suspend fun pull(): Boolean
    suspend fun fetch()
    suspend fun stash(action: String, ref: String? = null, message: String? = null): List<StashEntry>
    suspend fun branches(): BranchesReply
    suspend fun createBranch(name: String)
    suspend fun switch(name: String)
    suspend fun log(cursor: String?): LogReply
    suspend fun show(sha: String): ShowReply
    suspend fun revertCommit(sha: String): String
    suspend fun cherryPick(sha: String): String
    suspend fun createPr(): String
    suspend fun suggest(): String
}

class StoreGit(private val id: String) : GitSource {
    override suspend fun status() = Store.gitStatus(id)
    override suspend fun stage(paths: List<String>) = Store.gitStage(id, paths)
    override suspend fun unstage(paths: List<String>) = Store.gitUnstage(id, paths)
    override suspend fun commit(message: String, amend: Boolean, push: Boolean) = Store.gitCommit(id, message, amend, push)
    override suspend fun push() { Store.gitPush(id) }
    override suspend fun pull() = Store.gitPull(id).updated
    override suspend fun fetch() = Store.gitFetch(id)
    override suspend fun stash(action: String, ref: String?, message: String?) = Store.gitStash(id, action, ref, message)
    override suspend fun branches() = Store.gitBranches(id)
    override suspend fun createBranch(name: String) = Store.gitBranchCreate(id, name)
    override suspend fun switch(name: String) = Store.gitSwitch(id, name)
    override suspend fun log(cursor: String?) = Store.gitLog(id, cursor)
    override suspend fun show(sha: String) = Store.gitShow(id, sha)
    override suspend fun revertCommit(sha: String) = Store.gitRevertCommit(id, sha)
    override suspend fun cherryPick(sha: String) = Store.gitCherryPick(id, sha)
    override suspend fun createPr() = Store.gitCreatePr(id)
    override suspend fun suggest() = Store.suggestCommitMessage(id)
}
