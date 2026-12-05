package es.mterm.android.ui

import androidx.compose.runtime.mutableStateListOf
import es.mterm.android.MtermApp
import es.mterm.android.data.Server
import es.mterm.android.session.Target
import es.mterm.android.session.TerminalSession

sealed interface Screen {
    data object Servers : Screen
    data class EditServer(val id: String?) : Screen
    data class ServerHome(val id: String) : Screen
    /** Cada terminal abierta tiene su sesión; se cierra al salir de la pantalla. */
    class Terminal(val session: TerminalSession) : Screen
    data object Key : Screen
    data object Settings : Screen
}

/** Pila de pantallas. Vive con la actividad (que no se recrea al girar). */
class Nav {
    val stack = mutableStateListOf<Screen>(Screen.Servers)
    val top: Screen get() = stack.last()

    fun push(s: Screen) {
        stack.add(s)
        syncTop()
    }

    /** Solo la terminal de arriba se marca activa ante el daemon (las tapadas no están a la vista). */
    private fun syncTop() {
        val last = stack.lastOrNull()
        stack.forEach { if (it is Screen.Terminal) it.session.setOnTop(it === last) }
    }

    /** `false` si ya estamos en la raíz. */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        val s = stack.removeAt(stack.lastIndex)
        if (s is Screen.Terminal) s.session.close()
        syncTop()
        return true
    }

    fun openTerminal(server: Server, target: Target, focusPane: Int? = null) {
        val session = TerminalSession(server, target, MtermApp.instance.connections, focusPane)
        session.start()
        push(Screen.Terminal(session))
    }

    /** Si esa terminal ya está en la pila, la pone arriba y la devuelve. */
    fun raiseTerminal(serverId: String, target: Target): TerminalSession? {
        val i = stack.indexOfLast { it is Screen.Terminal && it.session.server.id == serverId && it.session.target == target }
        if (i < 0) return null
        val s = stack[i] as Screen.Terminal
        if (i != stack.lastIndex) {
            stack.removeAt(i)
            stack.add(s)
            syncTop()
        }
        return s.session
    }

    /** La terminal que se está viendo (para no avisar de lo que ya está a la vista). */
    fun visibleTerminal(): TerminalSession? = (stack.lastOrNull() as? Screen.Terminal)?.session

    /**
     * La pila como texto, para `onSaveInstanceState`: si Android mata el proceso en segundo
     * plano, al volver se reabre lo que se estaba viendo.
     */
    fun save(): ArrayList<String> = ArrayList(
        stack.mapNotNull { s ->
            when (s) {
                Screen.Servers -> null
                is Screen.EditServer -> "edit:${s.id ?: ""}"
                is Screen.ServerHome -> "home:${s.id}"
                // Una shell suelta no se puede retomar (al reabrirla sería otra): se queda en la ficha.
                is Screen.Terminal -> (s.session.target as? Target.Mterm)?.let { "term:${s.session.server.id}:${it.session}" }
                Screen.Key -> "key"
                Screen.Settings -> "settings"
            }
        },
    )

    /** Rehace la pila guardada por [save]; se salta lo que ya no existe (un servidor borrado). */
    fun restore(saved: List<String>) {
        val servers = MtermApp.instance.servers
        for (e in saved) {
            val (kind, rest) = e.split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            when (kind) {
                "edit" -> if (rest.isEmpty() || servers.get(rest) != null) push(Screen.EditServer(rest.ifEmpty { null }))
                "home" -> if (servers.get(rest) != null) push(Screen.ServerHome(rest))
                "term" -> {
                    val (id, session) = rest.split(":", limit = 2).takeIf { it.size == 2 } ?: continue
                    servers.get(id)?.let { openTerminal(it, Target.Mterm(session)) }
                }
                "key" -> push(Screen.Key)
                "settings" -> push(Screen.Settings)
            }
        }
    }

    fun closeAll() {
        stack.filterIsInstance<Screen.Terminal>().forEach { it.session.close() }
    }
}
