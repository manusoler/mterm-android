package es.mterm.android.core

/**
 * Funciones del núcleo en Rust (`crates/jni`). Casi todas **bloquean** (red):
 * llamarlas desde `Dispatchers.IO`, nunca desde el hilo de la interfaz.
 * Los `Long` son handles; no usarlos directamente: ver [Remote] y [Conn].
 */
/**
 * El núcleo ya está cargado. Fuera de [Native] a propósito: leer un miembro de [Native] lo
 * cargaría, y antes de cargarlo no hay conexiones a las que avisar de nada.
 */
@Volatile var nativeLoaded = false
    private set

object Native {
    init {
        System.loadLibrary("mterm_mobile")
        nativeLoaded = true
        setForeground(es.mterm.android.Foreground.value)
    }

    /** Primer o segundo plano: con la app a la vista, keepalive cada 15 s; si no, cada 60 s. */
    @JvmStatic external fun setForeground(fg: Boolean)

    @JvmStatic external fun generateKey(comment: String): String
    @JvmStatic external fun normalizeKey(pem: String, passphrase: String?): String
    @JvmStatic external fun publicLine(pem: String, passphrase: String?, restricted: Boolean): String
    @JvmStatic external fun installCommand(line: String): String

    @JvmStatic external fun connect(
        host: String, port: Int, user: String,
        keyPem: String?, password: String?,
        knownHosts: String, accept: String?,
    ): Long
    @JvmStatic external fun remoteMtermVersion(h: Long): String?
    @JvmStatic external fun remoteListSessions(h: Long): String
    @JvmStatic external fun remoteListAgents(h: Long): String
    @JvmStatic external fun remoteInstallKey(h: Long, line: String)
    @JvmStatic external fun remoteExec(h: Long, command: String): String
    @JvmStatic external fun remoteIsClosed(h: Long): Boolean
    @JvmStatic external fun remoteClose(h: Long)
    @JvmStatic external fun remoteFeatures(h: Long): String
    @JvmStatic external fun watchAgents(h: Long): Long
    @JvmStatic external fun watchPoll(h: Long, timeoutMs: Int): String?
    @JvmStatic external fun watchClose(h: Long)
    @JvmStatic external fun watchWake(h: Long)
    @JvmStatic external fun attach(h: Long, session: String, cols: Int, rows: Int): Long
    @JvmStatic external fun openShell(h: Long, cols: Int, rows: Int): Long

    @JvmStatic external fun uploadStart(h: Long, dir: String, name: String, overwrite: Boolean): Long
    @JvmStatic external fun uploadPath(h: Long): String?
    @JvmStatic external fun uploadWrite(h: Long, data: ByteArray, len: Int)
    @JvmStatic external fun uploadFinish(h: Long): String
    @JvmStatic external fun uploadClose(h: Long)

    @JvmStatic external fun connInput(h: Long, data: ByteArray)
    @JvmStatic external fun connResize(h: Long, cols: Int, rows: Int)
    @JvmStatic external fun connSetActive(h: Long, active: Boolean)
    @JvmStatic external fun connCommand(h: Long, text: String): Boolean
    @JvmStatic external fun connIsShell(h: Long): Boolean
    @JvmStatic external fun connHost(h: Long): String?
    @JvmStatic external fun connCwd(h: Long): String?
    @JvmStatic external fun connPoll(h: Long, timeoutMs: Int): String?
    @JvmStatic external fun connWake(h: Long)
    @JvmStatic external fun connSnapshot(h: Long, pane: Int): IntArray?
    @JvmStatic external fun connText(h: Long, pane: Int, unwrap: Boolean): String
    @JvmStatic external fun connClose(h: Long)

    /** Pantalla de muestra: `data` pasado por la emulación VT, sin conexión. */
    @JvmStatic external fun preview(data: ByteArray, cols: Int, rows: Int): IntArray
}

/** Error del núcleo. [kind]: `hostkey-unknown`, `hostkey-changed`, `auth`, `unsupported`, `exists` o `error`. */
class MtermException(raw: String) : Exception(raw.substringAfter('\n')) {
    val kind: String = raw.substringBefore('\n')
}
