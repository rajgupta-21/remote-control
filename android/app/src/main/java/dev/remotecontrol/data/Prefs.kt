package dev.remotecontrol.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("rc")

/** Small persisted settings. The pairing token is stored encrypted with [TokenCipher]. */
class Prefs(private val ctx: Context) {
    private object K {
        val pairing = stringPreferencesKey("pairing_enc")
        val lastProject = stringPreferencesKey("last_project")
        val notifyApproval = booleanPreferencesKey("notify_approval")
        val notifyDone = booleanPreferencesKey("notify_done")
        val notifyFail = booleanPreferencesKey("notify_fail")
        val askedBattery = booleanPreferencesKey("asked_battery")
        val lastTool = stringPreferencesKey("last_tool")
    }

    val pairing: Flow<Pairing?> = ctx.store.data.map { p ->
        p[K.pairing]?.let { TokenCipher.decrypt(it) }?.let { runCatching { RcJson.decodeFromString(Pairing.serializer(), it) }.getOrNull() }
    }
    val notify: Flow<NotifyPrefs> = ctx.store.data.map { p ->
        NotifyPrefs(p[K.notifyApproval] ?: true, p[K.notifyDone] ?: true, p[K.notifyFail] ?: false)
    }
    val lastProject: Flow<String?> = ctx.store.data.map { it[K.lastProject] }
    val lastTool: Flow<String?> = ctx.store.data.map { it[K.lastTool] }
    val askedBattery: Flow<Boolean> = ctx.store.data.map { it[K.askedBattery] ?: false }

    suspend fun savePairing(p: Pairing) = ctx.store.edit { it[K.pairing] = TokenCipher.encrypt(RcJson.encodeToString(Pairing.serializer(), p)) }
    suspend fun clearPairing() = ctx.store.edit { it.remove(K.pairing) }
    suspend fun setLastProject(path: String) = ctx.store.edit { it[K.lastProject] = path }
    suspend fun setNotify(n: NotifyPrefs) = ctx.store.edit {
        it[K.notifyApproval] = n.approval; it[K.notifyDone] = n.done; it[K.notifyFail] = n.fail
    }
    suspend fun setLastTool(id: String) = ctx.store.edit { it[K.lastTool] = id }
    suspend fun setAskedBattery() = ctx.store.edit { it[K.askedBattery] = true }

    @Suppress("unused") private fun Preferences.dump() = asMap()
}
