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
    }

    /** `false` si ya estamos en la raíz. */
    fun pop(): Boolean {
        if (stack.size <= 1) return false
        val s = stack.removeAt(stack.lastIndex)
        if (s is Screen.Terminal) s.session.close()
        return true
    }

    fun openTerminal(server: Server, target: Target, focusPane: Int? = null) {
        val session = TerminalSession(server, target, MtermApp.instance.connections, focusPane)
        session.start()
        push(Screen.Terminal(session))
    }

    /** La terminal que se está viendo (para no avisar de lo que ya está a la vista). */
    fun visibleTerminal(): TerminalSession? = (stack.lastOrNull() as? Screen.Terminal)?.session

    fun closeAll() {
        stack.filterIsInstance<Screen.Terminal>().forEach { it.session.close() }
    }
}
