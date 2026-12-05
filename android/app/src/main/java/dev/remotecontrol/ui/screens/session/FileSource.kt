package dev.remotecontrol.ui.screens.session

import dev.remotecontrol.model.BlameLine
import dev.remotecontrol.model.DiffReply
import dev.remotecontrol.model.FileCommit
import dev.remotecontrol.model.FileEntry
import dev.remotecontrol.model.GrepMatch
import dev.remotecontrol.model.ReadReply
import dev.remotecontrol.state.Store

/** Everything the Files tab and file viewer read from the computer. Tests pass a fake. */
interface FileSource {
    suspend fun list(path: String): List<FileEntry>
    suspend fun files(q: String): List<String>
    suspend fun code(q: String): List<GrepMatch>
    suspend fun read(path: String): ReadReply
    suspend fun diff(path: String): DiffReply
    suspend fun blame(path: String): List<BlameLine>
    suspend fun log(path: String): List<FileCommit>
}

class StoreFiles(private val id: String) : FileSource {
    override suspend fun list(path: String) = Store.listFiles(id, path)
    override suspend fun files(q: String) = Store.searchFiles(id, q)
    override suspend fun code(q: String) = Store.grep(id, q).matches
    override suspend fun read(path: String) = Store.readFile(id, path)
    override suspend fun diff(path: String) = Store.getDiff(id, path)
    override suspend fun blame(path: String) = Store.blame(id, path)
    override suspend fun log(path: String) = Store.fileLog(id, path)
}
