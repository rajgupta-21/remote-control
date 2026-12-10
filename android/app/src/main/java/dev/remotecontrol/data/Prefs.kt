package dev.remotecontrol.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.remotecontrol.model.NotifyPrefs
import dev.remotecontrol.model.Pairing
import dev.remotecontrol.model.RcJson
import dev.remotecontrol.ui.theme.TextSize
import dev.remotecontrol.ui.theme.ThemePref
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("rc")

data class Appearance(val theme: ThemePref = ThemePref.graphite, val textSize: TextSize = TextSize.default, val codeSp: Int = 11, val haptics: Boolean = true)

/** Small persisted settings. The pairing token is stored encrypted with [TokenCipher]. */
class Prefs(private val ctx: Context) {
    private object K {
        val pairing = stringPreferencesKey("pairing_enc")
        val computers = stringPreferencesKey("computers_enc")
        val lastProject = stringPreferencesKey("last_project")
        val notifyApproval = booleanPreferencesKey("notify_approval")
        val notifyDone = booleanPreferencesKey("notify_done")
        val notifyFail = booleanPreferencesKey("notify_fail")
        val notifyPreview = booleanPreferencesKey("notify_preview_errors")
        val voiceLang = stringPreferencesKey("voice_lang")
        val voiceOnDevice = booleanPreferencesKey("voice_on_device")
        val askedBattery = booleanPreferencesKey("asked_battery")
        val lastTool = stringPreferencesKey("last_tool")
        val theme = stringPreferencesKey("theme")
        val textSize = stringPreferencesKey("text_size")
        val codeSize = intPreferencesKey("code_size")
        val haptics = booleanPreferencesKey("haptics")
        val hidden = androidx.datastore.preferences.core.stringSetPreferencesKey("hidden_sessions")
        val askBefore = stringPreferencesKey("ask_before")
        val sessionsBoard = booleanPreferencesKey("sessions_board")
        val lastForeground = stringPreferencesKey("last_foreground")
    }

    val pairing: Flow<Pairing?> = ctx.store.data.map { p ->
        p[K.pairing]?.let { TokenCipher.decrypt(it) }?.let { runCatching { RcJson.decodeFromString(Pairing.serializer(), it) }.getOrNull() }
    }
    /** Every paired computer (encrypted list), with the old single pairing folded in. */
    val computers: Flow<List<SavedComputer>> = ctx.store.data.map { p ->
        val list = p[K.computers]?.let { TokenCipher.decrypt(it) }
            ?.let { runCatching { RcJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(SavedComputer.serializer()), it) }.getOrNull() }
            .orEmpty()
        val legacy = p[K.pairing]?.let { TokenCipher.decrypt(it) }?.let { runCatching { RcJson.decodeFromString(Pairing.serializer(), it) }.getOrNull() }
        Computers.migrate(list, legacy)
    }
    suspend fun saveComputers(list: List<SavedComputer>) = ctx.store.edit {
        it[K.computers] = TokenCipher.encrypt(RcJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(SavedComputer.serializer()), list))
        it.remove(K.pairing) // migrated
    }
    val notify: Flow<NotifyPrefs> = ctx.store.data.map { p ->
        NotifyPrefs(p[K.notifyApproval] ?: true, p[K.notifyDone] ?: true, p[K.notifyFail] ?: false, p[K.notifyPreview] ?: false)
    }
    val voice: Flow<dev.remotecontrol.voice.VoiceSettings> = ctx.store.data.map { p -> dev.remotecontrol.voice.VoiceSettings(p[K.voiceLang], p[K.voiceOnDevice] ?: false) }
    suspend fun setVoice(v: dev.remotecontrol.voice.VoiceSettings) = ctx.store.edit { if (v.language == null) it.remove(K.voiceLang) else it[K.voiceLang] = v.language; it[K.voiceOnDevice] = v.onDeviceOnly }
    val lastProject: Flow<String?> = ctx.store.data.map { it[K.lastProject] }
    val lastTool: Flow<String?> = ctx.store.data.map { it[K.lastTool] }
    val askedBattery: Flow<Boolean> = ctx.store.data.map { it[K.askedBattery] ?: false }
    val appearance: Flow<Appearance> = ctx.store.data.map { p ->
        Appearance(
            theme = p[K.theme]?.let { runCatching { ThemePref.valueOf(it) }.getOrNull() } ?: ThemePref.graphite,
            textSize = p[K.textSize]?.let { runCatching { TextSize.valueOf(it) }.getOrNull() } ?: TextSize.default,
            codeSp = (p[K.codeSize] ?: 11).coerceIn(10, 12),
            haptics = p[K.haptics] ?: true,
        )
    }
    /** Sessions hidden from the lists on this phone (session ids or saved ids). */
    val hidden: Flow<Set<String>> = ctx.store.data.map { it[K.hidden] ?: emptySet() }
    suspend fun setHidden(id: String, hide: Boolean) = ctx.store.edit { val cur = it[K.hidden] ?: emptySet(); it[K.hidden] = if (hide) cur + id else cur - id }
    val askBefore: Flow<String> = ctx.store.data.map { it[K.askBefore] ?: "risky" }

    suspend fun setTheme(t: ThemePref) = ctx.store.edit { it[K.theme] = t.name }
    suspend fun setTextSize(t: TextSize) = ctx.store.edit { it[K.textSize] = t.name }
    suspend fun setCodeSize(sp: Int) = ctx.store.edit { it[K.codeSize] = sp.coerceIn(10, 12) }
    suspend fun setHaptics(on: Boolean) = ctx.store.edit { it[K.haptics] = on }
    suspend fun setAskBefore(v: String) = ctx.store.edit { it[K.askBefore] = v }

    /** Sessions › Active as a board (columns) instead of a list. */
    val sessionsBoard: Flow<Boolean> = ctx.store.data.map { it[K.sessionsBoard] ?: false }
    suspend fun setSessionsBoard(on: Boolean) = ctx.store.edit { it[K.sessionsBoard] = on }
    /** When the app last left the screen (ISO time), for "While you were away". */
    val lastForeground: Flow<String?> = ctx.store.data.map { it[K.lastForeground] }
    suspend fun setLastForeground(iso: String) = ctx.store.edit { it[K.lastForeground] = iso }

    suspend fun savePairing(p: Pairing) = ctx.store.edit { it[K.pairing] = TokenCipher.encrypt(RcJson.encodeToString(Pairing.serializer(), p)) }
    suspend fun clearPairing() = ctx.store.edit { it.remove(K.pairing) }
    suspend fun setLastProject(path: String) = ctx.store.edit { it[K.lastProject] = path }
    suspend fun setNotify(n: NotifyPrefs) = ctx.store.edit {
        it[K.notifyApproval] = n.approval; it[K.notifyDone] = n.done; it[K.notifyFail] = n.fail; it[K.notifyPreview] = n.previewErrors
    }
    suspend fun setLastTool(id: String) = ctx.store.edit { it[K.lastTool] = id }
    suspend fun setAskedBattery() = ctx.store.edit { it[K.askedBattery] = true }

    @Suppress("unused") private fun Preferences.dump() = asMap()
}
