package dev.remotecontrol.design

import android.content.Context
import android.util.Base64
import dev.remotecontrol.model.ArtifactInfo
import dev.remotecontrol.model.RcJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.security.MessageDigest

/** A design as the phone knows it: the computer's metadata plus which versions are saved on this phone. */
@Serializable
data class LocalArtifact(val cwd: String, val info: ArtifactInfo, val saved: List<Int> = emptyList(), val pinned: Boolean = false)

/**
 * Offline copy of designs: files under filesDir/artifacts/<project-hash>/<id>/v<N>/, plus one index.json.
 * Keeps the last [KEEP] versions of each design unless it is pinned.
 */
class ArtifactStore(private val root: File) {
    constructor(ctx: Context) : this(File(ctx.filesDir, "artifacts"))

    companion object {
        const val KEEP = 20
        /** Where the daemon puts its bundled copy of Tailwind inside a version (daemon/src/vendor.ts). */
        const val TAILWIND_LOCAL = "_rc/tailwind.js"
        /** Same rule as the daemon's CDN_TAG (daemon/src/vendor.ts): a real script tag, not a mention in text. */
        private val CDN_SCRIPT = Regex("""<script\b[^>]*\bsrc=(["'])https://cdn\.tailwindcss\.com""", RegexOption.IGNORE_CASE)
        private val refetched: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    }

    private val indexFile get() = File(root, "index.json")
    private val ser = ListSerializer(LocalArtifact.serializer())

    @Synchronized fun all(): List<LocalArtifact> = runCatching { RcJson.decodeFromString(ser, indexFile.readText()) }.getOrDefault(emptyList())
    @Synchronized private fun write(l: List<LocalArtifact>) { root.mkdirs(); indexFile.writeText(RcJson.encodeToString(ser, l)) }

    private fun key(cwd: String) = MessageDigest.getInstance("SHA-1").digest(cwd.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    fun dir(cwd: String, id: String, n: Int) = File(root, "${key(cwd)}/$id/v$n")
    fun has(cwd: String, id: String, n: Int) = File(dir(cwd, id, n), "index.html").exists()
    fun indexHtml(cwd: String, id: String, n: Int) = File(dir(cwd, id, n), "index.html")

    /** Every project that has designs on this phone, newest design first — shown even when offline. */
    fun projects(): List<String> = all().map { it.cwd }.distinct()

    /**
     * True for a copy saved before the daemon bundled Tailwind: it still loads Tailwind from the CDN, which the
     * viewer blocks, so it shows unstyled until downloaded again.
     */
    fun needsRefetch(cwd: String, id: String, n: Int): Boolean {
        val index = indexHtml(cwd, id, n)
        if (!index.exists() || File(dir(cwd, id, n), TAILWIND_LOCAL).exists()) return false
        return CDN_SCRIPT.containsMatchIn(index.readText())
    }

    /**
     * True the first time a version is claimed for a refetch in this app run. A laptop that can't bundle Tailwind
     * (offline, nothing cached) sends the CDN copy back unchanged; without this the phone would download it again on
     * every refresh and every 4 s while a design is building.
     */
    fun claimRefetch(cwd: String, id: String, n: Int): Boolean = refetched.add("${key(cwd)}/$id/v$n")

    /** Remember the computer's list for a project (keeps what's already saved on the phone). */
    @Synchronized fun mergeRemote(cwd: String, remote: List<ArtifactInfo>) {
        val cur = all().associateBy { it.cwd to it.info.id }.toMutableMap()
        remote.forEach { a -> val old = cur[cwd to a.id]; cur[cwd to a.id] = LocalArtifact(cwd, a, old?.saved ?: emptyList(), old?.pinned ?: false) }
        write(cur.values.sortedByDescending { it.info.updatedAt })
    }

    /** Save one version's files (base64) and trim old versions. */
    @Synchronized fun save(cwd: String, info: ArtifactInfo, n: Int, files: Map<String, String>) {
        val d = dir(cwd, info.id, n)
        d.deleteRecursively(); d.mkdirs()
        files.forEach { (path, b64) ->
            val f = File(d, path).canonicalFile
            require(f.path.startsWith(d.canonicalPath + File.separator)) { "bad path in design" }
            f.parentFile?.mkdirs(); f.writeBytes(Base64.decode(b64, Base64.DEFAULT))
        }
        val l = all().toMutableList()
        val i = l.indexOfFirst { it.cwd == cwd && it.info.id == info.id }
        val saved = ((if (i >= 0) l[i].saved else emptyList()) + n).distinct().sorted()
        val pinned = i >= 0 && l[i].pinned
        val keep = if (pinned) saved else saved.takeLast(KEEP)
        (saved - keep.toSet()).forEach { dir(cwd, info.id, it).deleteRecursively() }
        val e = LocalArtifact(cwd, info, keep, pinned)
        if (i >= 0) l[i] = e else l.add(0, e)
        write(l.sortedByDescending { it.info.updatedAt })
    }

    @Synchronized fun setPinned(cwd: String, id: String, on: Boolean) = write(all().map { if (it.cwd == cwd && it.info.id == id) it.copy(pinned = on) else it })

    @Synchronized fun delete(cwd: String, id: String) {
        File(root, "${key(cwd)}/$id").deleteRecursively()
        write(all().filterNot { it.cwd == cwd && it.info.id == id })
    }

    fun sizeBytes(cwd: String, id: String): Long = File(root, "${key(cwd)}/$id").walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
