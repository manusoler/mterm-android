package es.mterm.android.core

import java.io.Closeable
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Un handle nativo que no se puede usar después de cerrarlo: las llamadas
 * toman el cerrojo de lectura y `close` el de escritura (espera a que acaben).
 */
abstract class Handle(private var h: Long) : Closeable {
    private val lock = ReentrantReadWriteLock()

    protected fun <T> with(f: (Long) -> T): T = lock.read {
        if (h == 0L) throw MtermException("error\nconexión cerrada")
        f(h)
    }

    val isOpen: Boolean get() = lock.read { h != 0L }

    protected abstract fun free(h: Long)

    override fun close() = lock.write {
        if (h != 0L) {
            free(h)
            h = 0L
        }
    }
}

/** Conexión SSH con un servidor. */
class Remote(h: Long) : Handle(h) {
    val isClosed: Boolean get() = !isOpen || with { Native.remoteIsClosed(it) }
    fun mtermVersion(): String? = with { Native.remoteMtermVersion(it) }
    fun listSessions(): String = with { Native.remoteListSessions(it) }
    fun listAgents(): String = with { Native.remoteListAgents(it) }
    fun installKey(line: String) = with { Native.remoteInstallKey(it, line) }
    fun exec(command: String): String = with { Native.remoteExec(it, command) }
    /** Capacidades del daemon, en JSON (`["single-pane", "watch-agents"]`). */
    fun features(): String = with { Native.remoteFeatures(it) }
    /** Agentes en directo; lanza `unsupported` si el daemon no sabe. */
    fun watchAgents() = AgentWatch(with { Native.watchAgents(it) })
    fun attach(session: String, cols: Int, rows: Int) = Conn(with { Native.attach(it, session, cols, rows) })
    fun openShell(cols: Int, rows: Int) = Conn(with { Native.openShell(it, cols, rows) })
    /**
     * Empieza a subir un fichero a la carpeta [dir] del servidor (`~`, absoluta…), por un canal
     * aparte. Lanza `exists` si ya hay uno con ese nombre y no se pide [overwrite].
     */
    fun upload(dir: String, name: String, overwrite: Boolean) = Upload(with { Native.uploadStart(it, dir, name, overwrite) })
    override fun free(h: Long) = Native.remoteClose(h)
}

/** Una subida en marcha (`Remote.upload`). Cerrarla sin [finish] la cancela y borra lo subido. */
class Upload(h: Long) : Handle(h) {
    /** Ruta absoluta que tendrá el fichero en el servidor. */
    val path: String = with { Native.uploadPath(it) }.orEmpty()
    /** Manda los primeros [len] bytes de [data]; bloquea mientras el servidor no dé abasto. */
    fun write(data: ByteArray, len: Int) = with { Native.uploadWrite(it, data, len) }
    /** El servidor comprueba que llegó entero y le pone su nombre; devuelve la ruta. */
    fun finish(): String = with { Native.uploadFinish(it) }
    override fun free(h: Long) = Native.uploadClose(h)
}

/** Lista de agentes en cada cambio (`Remote.watchAgents`). */
class AgentWatch(h: Long) : Handle(h) {
    /** La próxima lista (JSON), `null` si no llega en el plazo; lanza si se cortó. */
    fun poll(timeoutMs: Int): String? = with { Native.watchPoll(it, timeoutMs) }
    override fun free(h: Long) = Native.watchClose(h)

    /** Como en [Conn]: el `poll` en curso tiene el cerrojo y se le despierta antes de cerrar. */
    override fun close() {
        runCatching { with { Native.watchWake(it) } }
        super.close()
    }
}

/** Una sesión de mterm conectada, o un shell. */
class Conn(h: Long) : Handle(h) {
    val isShell: Boolean = with { Native.connIsShell(it) }
    val host: String? = with { Native.connHost(it) }
    fun input(data: ByteArray) = with { Native.connInput(it, data) }
    fun resize(cols: Int, rows: Int) = with { Native.connResize(it, cols, rows) }
    fun setActive(active: Boolean) = with { Native.connSetActive(it, active) }
    fun command(text: String): Boolean = with { Native.connCommand(it, text) }
    fun poll(timeoutMs: Int): String? = with { Native.connPoll(it, timeoutMs) }
    fun snapshot(pane: Int = 0): Snapshot? = with { Native.connSnapshot(it, pane) }?.let(::Snapshot)
    fun text(pane: Int = 0, unwrap: Boolean = true): String = with { Native.connText(it, pane, unwrap) }
    /** Carpeta en la que está el pane que se ve, si se sabe. Puede preguntar al daemon: bloquea. */
    fun cwd(): String? = with { Native.connCwd(it) }
    override fun free(h: Long) = Native.connClose(h)

    /** El `poll` en curso espera mucho y tiene el cerrojo: se le despierta antes de cerrar. */
    override fun close() {
        runCatching { with { Native.connWake(it) } }
        super.close()
    }
}

/** Pantalla empaquetada por el núcleo (`bridge::pack`). */
class Snapshot(val data: IntArray) {
    val cols get() = data[0]
    val rows get() = data[1]
    val cursorRow get() = data[2]
    val cursorCol get() = data[3]
    val flags get() = data[4]
    val scrollOffset get() = data[5]
    val scrollbackLen get() = data[6]
    private val n get() = cols * rows
    fun char(i: Int) = data[HEADER + i]
    fun fg(i: Int) = data[HEADER + n + i]
    fun bg(i: Int) = data[HEADER + 2 * n + i]
    fun attrs(i: Int) = data[HEADER + 3 * n + i]
    val cursorKeysApp get() = flags and FLAG_CURSOR_KEYS_APP != 0
    val bracketedPaste get() = flags and FLAG_BRACKETED_PASTE != 0
    val altScreen get() = flags and FLAG_ALT_SCREEN != 0
    /** El programa pidió eventos de ratón (Claude Code, htop…): el dedo manda la rueda. */
    val mouse get() = flags and FLAG_MOUSE != 0
    val mouseSgr get() = flags and FLAG_MOUSE_SGR != 0

    companion object {
        const val HEADER = 8
        const val FLAG_CURSOR_KEYS_APP = 1
        const val FLAG_BRACKETED_PASTE = 2
        const val FLAG_ALT_SCREEN = 4
        const val FLAG_MOUSE = 8
        const val FLAG_MOUSE_SGR = 16
        const val ATTR_BOLD = 1
        const val ATTR_DIM = 2
        const val ATTR_ITALIC = 4
        const val ATTR_UNDERLINE = 8
        const val ATTR_STRIKE = 16
        const val ATTR_WIDE = 32
    }
}
