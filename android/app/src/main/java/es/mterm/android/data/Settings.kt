package es.mterm.android.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Ajustes de la app. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _fontSize = MutableStateFlow(prefs.getFloat("font_size", 13f))
    /** Tamaño de letra de la terminal, en sp. */
    val fontSize: StateFlow<Float> = _fontSize

    /** [persist] a falso mientras se arrastra un deslizador: se guarda al soltar. */
    fun setFontSize(sp: Float, persist: Boolean = true) {
        val v = sp.coerceIn(MIN_FONT, MAX_FONT)
        if (persist) prefs.edit().putFloat("font_size", v).apply()
        _fontSize.value = v
    }

    /** La línea de `authorized_keys` va con restricciones (ADR 0004). */
    var restrictedKey: Boolean
        get() = prefs.getBoolean("restricted_key", true)
        set(v) = prefs.edit().putBoolean("restricted_key", v).apply()

    /** Intervalo de consulta de agentes para los avisos, en segundos. */
    var watchInterval: Int
        get() = prefs.getInt("watch_interval", 20)
        set(v) = prefs.edit().putInt("watch_interval", v.coerceIn(10, 600)).apply()

    /** Los avisos de agentes enseñan su detalle con el móvil bloqueado (si no, uno genérico). */
    var lockScreenDetail: Boolean
        get() = prefs.getBoolean("lock_screen_detail", false)
        set(v) = prefs.edit { putBoolean("lock_screen_detail", v) }

    /** Pedir huella o el bloqueo del móvil al volver a la app (`AppLock`). */
    var appLock: Boolean
        get() = prefs.getBoolean("app_lock", false)
        set(v) = prefs.edit { putBoolean("app_lock", v) }

    /** Qué hacer cuando un programa del servidor quiere escribir en el portapapeles (OSC 52). */
    var clipboardPolicy: ClipboardPolicy
        get() = runCatching { ClipboardPolicy.valueOf(prefs.getString("clipboard_policy", null) ?: "") }.getOrDefault(ClipboardPolicy.ASK)
        set(v) = prefs.edit { putString("clipboard_policy", v.name) }

    /** Servidores (ids) a los que se dijo «siempre» al preguntar por el portapapeles. */
    var clipboardTrusted: Set<String>
        get() = prefs.getStringSet("clipboard_trusted", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit { putStringSet("clipboard_trusted", v) }

    /** ¿Se copia sin preguntar lo que mande un programa de [serverId]? null: preguntar. */
    fun clipboardAllowed(serverId: String): Boolean? = when (clipboardPolicy) {
        ClipboardPolicy.ALWAYS -> true
        ClipboardPolicy.NEVER -> false
        ClipboardPolicy.ASK -> if (serverId in clipboardTrusted) true else null
    }

    companion object {
        const val MIN_FONT = 7f
        const val MAX_FONT = 28f
    }
}

enum class ClipboardPolicy { ASK, ALWAYS, NEVER }
