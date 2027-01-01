package dev.remotecontrol.ui.screens.session.browser

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.remotecontrol.model.BrowserField
import dev.remotecontrol.model.BrowserStep
import dev.remotecontrol.state.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull

/** Where the agent clicked, as a share of the picture. A new [n] is a new click. */
data class Mark(val x: Float, val y: Float, val n: Int)
/** One live picture as it came. [w] × [h]: the page's own size, which gives the shape. */
class Frame(val jpeg: ByteArray, val w: Float, val h: Float, val mark: Mark?)

private fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.floatOrNull
/** Null for a picture that is not the browser's, or has no size. */
fun frameOf(meta: JsonObject, jpeg: ByteArray): Frame? {
    val w = meta.num("w")?.takeIf { it > 0 } ?: return null
    val h = meta.num("h")?.takeIf { it > 0 } ?: return null
    val m = meta["mark"] as? JsonObject
    return Frame(jpeg, w, h, m?.let { Mark(it.num("x") ?: return@let null, it.num("y") ?: return@let null, (it["n"] as? JsonPrimitive)?.intOrNull ?: 0) })
}
suspend fun decode(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }

/** What the live view needs from the computer. Tests pass a fake. */
interface BrowserSource {
    fun pictures(id: String): Flow<Frame>
    /** Starts the pictures. [ratio]: width / height of the view, so the page fills it. */
    suspend fun watch(id: String, ratio: Float)
    /** Ends them; also works while the page is being left. */
    fun unwatch(id: String)
    suspend fun fit(ratio: Float)
    /** The picture is on the screen: the next one may come. */
    suspend fun got()
    suspend fun control(id: String, take: Boolean)
    suspend fun tap(id: String, x: Float, y: Float): BrowserField
    suspend fun scroll(id: String, x: Float, y: Float, pages: Float)
    suspend fun type(id: String, text: String)
    suspend fun key(id: String, key: String): BrowserField
    /** `clear`, `back` or `reload`. */
    suspend fun press(id: String, what: String)
    suspend fun answer(id: String, ok: Boolean)
    suspend fun steps(id: String): List<BrowserStep>
    suspend fun stepPicture(id: String, n: Int): ImageBitmap?
    suspend fun close(id: String)
    suspend fun clear()
}

object StoreBrowser : BrowserSource {
    override fun pictures(id: String) = Store.pictures.filter { (it.meta["sessionId"] as? JsonPrimitive)?.contentOrNull == id }.map { frameOf(it.meta, it.data) }.filter { it != null }.map { it!! }
    override suspend fun watch(id: String, ratio: Float) = Store.browserWatch(id, true, ratio)
    override fun unwatch(id: String) { Store.quietly { Store.browserWatch(id, false, null) } }
    override suspend fun fit(ratio: Float) = Store.browserFit(ratio)
    override suspend fun got() = Store.browserGot()
    override suspend fun control(id: String, take: Boolean) = Store.browserControl(id, take)
    override suspend fun tap(id: String, x: Float, y: Float) = Store.browserInput(id, "kind" to "tap", "x" to x, "y" to y)
    override suspend fun scroll(id: String, x: Float, y: Float, pages: Float) { Store.browserInput(id, "kind" to "scroll", "x" to x, "y" to y, "pages" to pages) }
    override suspend fun type(id: String, text: String) { Store.browserInput(id, "kind" to "text", "text" to text) }
    override suspend fun key(id: String, key: String) = Store.browserInput(id, "kind" to "key", "key" to key)
    override suspend fun press(id: String, what: String) { Store.browserInput(id, "kind" to what) }
    override suspend fun answer(id: String, ok: Boolean) { Store.browserInput(id, "kind" to "dialog", "ok" to ok) }
    override suspend fun steps(id: String) = Store.browserSteps(id)
    override suspend fun stepPicture(id: String, n: Int) = Store.browserStepPic(id, n)?.let { decode(java.util.Base64.getDecoder().decode(it)) }
    override suspend fun close(id: String) = Store.browserClose(id)
    override suspend fun clear() = Store.browserClear()
}
