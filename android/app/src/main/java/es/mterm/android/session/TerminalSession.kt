package es.mterm.android.session

import es.mterm.android.Foreground
import es.mterm.android.core.Conn
import es.mterm.android.core.MtermException
import es.mterm.android.core.Snapshot
import es.mterm.android.data.Agent
import es.mterm.android.data.Layout
import es.mterm.android.data.PaneNav
import es.mterm.android.data.Server
import es.mterm.android.data.objects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** A qué se conecta una terminal. */
sealed interface Target {
    /** Una sesión del daemon de mterm (se crea si no existe). */
    data class Mterm(val session: String) : Target
    /** Shell SSH normal, para servidores sin mterm. */
    data object Shell : Target
}

sealed interface Status {
    data object Connecting : Status
    data object Connected : Status
    /** Se cayó; se reintenta solo (`attempt` intentos fallidos seguidos). */
    data class Reconnecting(val reason: String, val attempt: Int) : Status
    /** Terminó de forma normal (la sesión o el shell acabaron). */
    data class Ended(val reason: String) : Status
    /** No se pudo conectar y no tiene sentido reintentar solo. */
    data class Failed(val kind: String, val message: String) : Status
}

/**
 * Una terminal abierta: conexión, sondeo de eventos y reconexión.
 *
 * Con mterm, si se pierde la conexión (red, móvil dormido) se reintenta con
 * espera creciente, y enseguida si vuelve la red o la app a primer plano: la
 * sesión sigue en el servidor y al volver llega un frame completo.
 */
class TerminalSession(
    val server: Server,
    val target: Target,
    private val connections: Connections,
    /** Pane que enfocar al conectar (p. ej. el agente de una notificación). */
    private var focusPane: Int? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow<Status>(Status.Connecting)
    val status: StateFlow<Status> = _status
    private val _layout = MutableStateFlow<Layout?>(null)
    val layout: StateFlow<Layout?> = _layout
    /** El daemon enseña un pane por pestaña (ADR 0019 de mterm): los demás no
     *  llegan en el layout y se cambia de uno a otro por dirección. */
    private val _singlePane = MutableStateFlow(false)
    val singlePane: StateFlow<Boolean> = _singlePane
    /** Con un pane por pestaña, cuántos hay y hacia dónde (null: el daemon no lo dice). */
    private val _paneNav = MutableStateFlow<PaneNav?>(null)
    val paneNav: StateFlow<PaneNav?> = _paneNav
    private val _agents = MutableStateFlow<List<Agent>>(emptyList())
    val agents: StateFlow<List<Agent>> = _agents
    private val _title = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = _title
    /** Sube cada vez que cambia la pantalla del pane que se ve. */
    private val _screen = MutableStateFlow(0L)
    val screen: StateFlow<Long> = _screen
    private val _messages = MutableSharedFlow<Message>(extraBufferCapacity = 16)
    val messages: SharedFlow<Message> = _messages

    sealed interface Message {
        data class Notice(val text: String) : Message
        data object Bell : Message
        /** OSC 52: el programa quiere poner esto en el portapapeles (base64). */
        data class Clipboard(val base64: String) : Message
    }

    @Volatile private var conn: Conn? = null
    @Volatile private var size: Pair<Int, Int>? = null
    @Volatile private var closed = false
    private val sizeKnown = CompletableDeferred<Unit>()
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    /** Arriba de la pila de pantallas: una terminal tapada por otra no cuenta como mirando. */
    @Volatile private var onTop = true
    private val onForeground: (Boolean) -> Unit = { fg ->
        conn?.let { c -> scope.launch { runCatching { c.setActive(fg && onTop) } } }
        if (fg) kick.trySend(Unit)
        updatePause()
    }

    /** La llama [es.mterm.android.ui.Nav] cuando la terminal queda tapada o vuelve a estar arriba. */
    fun setOnTop(top: Boolean) {
        if (onTop == top) return
        onTop = top
        conn?.let { c -> scope.launch { runCatching { c.setActive(top && Foreground.value) } } }
        updatePause()
    }

    // ── En pausa: una sesión de mterm que nadie mira se desconecta ──
    // Desactivada, el daemon sigue mandando cada pantalla: con un agente trabajando eran
    // megas por hora y la radio sin descanso, para nada (los avisos los da el servicio).
    // Tras PAUSE_AFTER_MS sin mirarla se suelta la conexión; al volver se reconecta y el
    // daemon manda la pantalla entera. Un shell SSH no: no sobreviviría.
    @Volatile private var paused = false
    private var pauseJob: Job? = null

    private fun updatePause() = synchronized(this) {
        if (Foreground.value && onTop) {
            pauseJob?.cancel()
            pauseJob = null
            if (paused) {
                paused = false
                if (!held && !closed) { held = true; connections.hold(server.id) }
                kick.trySend(Unit)
            }
        } else if (!isShell && !paused && pauseJob == null && !closed) {
            pauseJob = scope.launch {
                delay(PAUSE_AFTER_MS)
                pause()
            }
        }
    }

    private fun pause() = synchronized(this) {
        pauseJob = null
        // También reintentando: en segundo plano Android 15 corta la red a la app al poco, y los
        // reintentos fallarían uno tras otro hasta volver.
        val st = _status.value
        if (closed || paused || (Foreground.value && onTop) || (st != Status.Connected && st !is Status.Reconnecting)) return
        paused = true
        if (held) { held = false; connections.release(server.id) }
        // Cerrarla despierta el poll: run() ve la pausa y espera a que se vuelva a mirar.
        conn?.let { c -> conn = null; runCatching { c.close() } }
        // Si no la usa nadie más (el servicio de avisos), que se cierre también la SSH.
        if (!Foreground.value) connections.trimIdle()
    }

    val isShell: Boolean get() = target is Target.Shell

    private var held = false

    fun start() {
        if (job?.isActive == true) return
        if (!held) { held = true; connections.hold(server.id) }
        _status.value = Status.Connecting
        job = scope.launch { run() }
        Foreground.listen(onForeground)
        scope.launch {
            NetworkWatcher.changes.drop(1).collect {
                // Red nueva: las conexiones de la anterior están muertas aunque
                // aún no lo sepan (el keepalive tardaría ~45 s en notarlo).
                connections.drop(server.id)
                kick.trySend(Unit)
                // Sin red, un intento fallido deja la terminal en Failed: al volver la red,
                // la que ya llegó a conectar vuelve a probar sola.
                val st = _status.value
                if (everConnected && !isShell && st is Status.Failed && st.kind == "error") retry()
            }
        }
    }

    /** Tras un fallo que no se reintenta solo (`Failed`), volver a intentarlo. */
    fun retry() {
        // Ya reintentando solo: adelantar el próximo intento sin perder la reconexión.
        if (_status.value is Status.Reconnecting && job?.isActive == true) {
            kick.trySend(Unit)
            return
        }
        job?.cancel()
        job = scope.launch { run() }
    }

    /** Ya conectó alguna vez: un error de red se reintenta solo (aunque se pulse Reintentar). */
    @Volatile private var everConnected = false

    /** Lo llama la vista al medir: tamaño en celdas. */
    fun resize(cols: Int, rows: Int) {
        if (cols <= 0 || rows <= 0 || size == cols to rows) return
        size = cols to rows
        sizeKnown.complete(Unit)
        conn?.let { c -> runCatching { c.resize(cols, rows) } }
    }

    fun input(data: ByteArray) {
        val sent = conn?.let { c -> runCatching { c.input(data) }.isSuccess } ?: false
        if (!sent) lostInput()
    }

    private var lostNoticeAt = 0L

    /**
     * Lo tecleado sin conexión (reconectando) se pierde: que se sepa en el momento,
     * no al ver que el agente no ha recibido la respuesta. Un aviso cada pocos segundos.
     */
    private fun lostInput() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lostNoticeAt < 3_000) return
        lostNoticeAt = now
        _messages.tryEmit(Message.Notice(endedNotice() ?: "Sin conexión: lo que escribes no se envía"))
        _messages.tryEmit(Message.Bell)
    }

    private fun endedNotice() = (_status.value as? Status.Ended)?.let { "${it.reason}: vuelve atrás para abrir otra" }

    /** Comando de mterm por nombre (`tab.new`, `pane.focus_id 3`…). */
    fun command(text: String): Boolean {
        val c = conn
        if (c == null) {
            // Reconectando: que no parezca que el botón no hace nada. Terminada, decir eso y no
            // que falta la red.
            _messages.tryEmit(Message.Notice(endedNotice() ?: "Sin conexión: el comando no se ha enviado"))
            return false
        }
        val ok = runCatching { c.command(text) }.getOrDefault(false)
        // En un shell el historial se recorre en el núcleo: no llega ningún aviso de pantalla
        // nueva, así que se pide aquí la foto.
        if (ok && isShell) _screen.value++
        return ok
    }

    /** Hay conexión con el servidor (para distinguir «sin conexión» de «orden no entendida»). */
    val connected: Boolean get() = conn != null

    fun snapshot(): Snapshot? = conn?.let { runCatching { it.snapshot(0) }.getOrNull() }

    /** Texto de la pantalla; con [unwrap], sin los saltos con que el agente ajusta sus líneas. */
    fun screenText(unwrap: Boolean = true): String = conn?.let { runCatching { it.text(0, unwrap) }.getOrNull() } ?: ""

    // ── Subir un fichero ──
    // Va por un canal propio de la conexión SSH del servidor, no por el de la terminal: sirve
    // igual en una sesión de mterm que en un shell, y sigue aunque la terminal se reconecte.

    /** Un fichero del móvil y dónde dejarlo en el servidor. */
    data class UploadRequest(val uri: android.net.Uri, val name: String, val dir: String, val size: Long?)

    sealed interface UploadState {
        data class Running(val name: String, val sent: Long, val total: Long?) : UploadState
        data class Done(val path: String) : UploadState
        /** Ya hay un fichero con ese nombre: preguntar antes de sustituirlo. */
        data class Exists(val request: UploadRequest) : UploadState
        data class Failed(val message: String) : UploadState
    }

    private val _upload = MutableStateFlow<UploadState?>(null)
    val upload: StateFlow<UploadState?> = _upload
    private var uploadJob: Job? = null

    /** Carpeta en la que está el pane que se ve (`null`: no se sabe). Puede tardar: pregunta al daemon. */
    suspend fun cwd(): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        conn?.let { c -> runCatching { c.cwd() }.getOrNull() }
    }

    fun startUpload(resolver: android.content.ContentResolver, req: UploadRequest, overwrite: Boolean = false) {
        if (uploadJob?.isActive == true || closed) return
        _upload.value = UploadState.Running(req.name, 0, req.size)
        // Mientras dure, la app cuenta como en primer plano: salir de ella no corta la subida.
        es.mterm.android.service.UploadService.acquire(es.mterm.android.MtermApp.instance)
        uploadJob = scope.launch {
            // Que la conexión no se cierre por «nadie la usa» con la app en segundo plano.
            connections.hold(server.id)
            try {
                val remote = connections.get(server)
                val input = resolver.openInputStream(req.uri) ?: throw java.io.IOException("no se pudo abrir el fichero")
                input.use {
                    val up = remote.upload(req.dir, req.name, overwrite)
                    // Cerrarla sin haber terminado (error, cancelar) borra lo subido.
                    up.use {
                        val buf = ByteArray(UPLOAD_CHUNK)
                        var sent = 0L
                        while (true) {
                            if (!isActive) throw CancellationException()
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            up.write(buf, n)
                            sent += n
                            _upload.value = UploadState.Running(req.name, sent, req.size)
                        }
                        if (!isActive) throw CancellationException()
                        _upload.value = UploadState.Done(up.finish())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MtermException) {
                _upload.value = if (e.kind == "exists") UploadState.Exists(req) else UploadState.Failed(e.message ?: e.kind)
            } catch (e: Exception) {
                _upload.value = UploadState.Failed(e.message ?: e.toString())
            } finally {
                connections.release(server.id)
                es.mterm.android.service.UploadService.release()
            }
        }
    }

    /** Cancela la subida en marcha (lo subido se borra del servidor) o cierra su resultado. */
    fun dismissUpload() {
        uploadJob?.cancel()
        _upload.value = null
    }

    /** Se desconecta; con mterm la sesión sigue viva en el servidor. */
    fun close() {
        if (closed) return
        closed = true
        if (held) { held = false; connections.release(server.id) }
        Foreground.unlisten(onForeground)
        kick.trySend(Unit)
        val c = conn
        conn = null
        val done = CompletableDeferred<Unit>()
        closing.add(done)
        scope.launch {
            try {
                runCatching { c?.close() }
            } finally {
                done.complete(Unit)
                closing.remove(done)
                scope.cancel()
            }
        }
    }

    private suspend fun run() {
        sizeKnown.await()
        var attempt = 0
        while (!closed) {
            if (paused) {
                while (paused && !closed) kick.receive()
                if (closed) return
                _status.value = Status.Connecting
                attempt = 0
            }
            val (cols, rows) = size ?: return
            var reason: String
            try {
                val remote = connections.get(server)
                val c = when (target) {
                    is Target.Mterm -> remote.attach(target.session, cols, rows)
                    Target.Shell -> remote.openShell(cols, rows)
                }
                // En pausa mientras se conectaba: a esperar a que se vuelva a mirar.
                if (paused) { runCatching { c.close() }; continue }
                conn = c
                _paneNav.value = null
                // Ya preguntadas al conectar (el núcleo las guarda): no va a la red.
                _singlePane.value = target is Target.Mterm &&
                    runCatching { JSONArray(remote.features()).let { a -> (0 until a.length()).any { a.getString(it) == "single-pane" } } }.getOrDefault(false)
                everConnected = true
                attempt = 0
                _status.value = Status.Connected
                runCatching { c.setActive(Foreground.value && onTop) }
                // Conectada sin que nadie la mire (p. ej. tras un corte en segundo plano): a la pausa.
                updatePause()
                size?.let { (c2, r2) -> if (c2 != cols || r2 != rows) c.resize(c2, r2) }
                focusPane?.let { c.command("pane.focus_id $it"); focusPane = null }
                val end = pollLoop(c)
                conn = null
                runCatching { c.close() }
                if (paused && !closed) continue
                when (end) {
                    End.Closed -> return
                    End.SessionEnded -> { _status.value = Status.Ended("La sesión ha terminado"); return }
                    End.ShellExited -> { _status.value = Status.Ended("El shell ha terminado"); return }
                    is End.Lost -> reason = end.reason ?: "conexión perdida"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: MtermException) {
                // Clave del servidor o autenticación: reintentar solo no lo arregla.
                if (e.kind != "error" || !everConnected) {
                    _status.value = Status.Failed(e.kind, e.message ?: e.kind)
                    return
                }
                reason = e.message ?: "error"
            } catch (e: Exception) {
                if (!everConnected) {
                    _status.value = Status.Failed("error", e.message ?: e.toString())
                    return
                }
                reason = e.message ?: e.toString()
            }
            if (closed) return
            if (target is Target.Shell) {
                _status.value = Status.Ended("Conexión perdida: $reason (un shell sin mterm no sobrevive a eso)")
                return
            }
            attempt++
            _status.value = Status.Reconnecting(reason, attempt)
            val wait = minOf(30_000L, 1000L shl minOf(attempt, 5))
            withTimeoutOrNull(wait) { kick.receive() }
        }
    }

    private sealed interface End {
        data object Closed : End
        data object SessionEnded : End
        data object ShellExited : End
        data class Lost(val reason: String?) : End
    }

    private fun pollLoop(c: Conn): End {
        while (!closed) {
            val json = runCatching { c.poll(POLL_MS) }.getOrElse { return End.Lost(it.message) } ?: continue
            for (o in JSONArray(json).objects()) {
                handle(o)?.let { return it }
            }
        }
        return End.Closed
    }

    /** Títulos por pane (los manda el daemon de todos los panes de la sesión). */
    private val titles = HashMap<Int, String?>()

    // Lo que solo cambia títulos (un agente anima el suyo diez veces por segundo mientras
    // trabaja) se aplica como mucho cada TITLE_MS: cada cambio recompone la barra y las
    // pestañas. Lo demás (panes, foco, pestañas nuevas, agentes) se aplica al momento.
    private val titleLock = Any()
    private var lastTitlesAt = 0L
    private var titlesFlush: Job? = null
    private var pendingLayout: Layout? = null
    private var pendingTitle: String? = null
    private var hasPendingTitle = false

    private fun setTitlesThrottled(layout: Layout?, title: String?) = synchronized(titleLock) {
        if (layout != null) pendingLayout = layout
        pendingTitle = title
        hasPendingTitle = true
        val wait = lastTitlesAt + TITLE_MS - android.os.SystemClock.elapsedRealtime()
        if (wait <= 0) flushTitles()
        else if (titlesFlush?.isActive != true) titlesFlush = scope.launch { delay(wait); synchronized(titleLock) { flushTitles() } }
    }

    /** Con [titleLock]. */
    private fun flushTitles() {
        pendingLayout?.let { _layout.value = it }
        pendingLayout = null
        if (hasPendingTitle) _title.value = pendingTitle
        hasPendingTitle = false
        lastTitlesAt = android.os.SystemClock.elapsedRealtime()
    }

    /** Un cambio que se aplica al momento deja atrás lo que estuviera esperando. */
    private fun dropPendingTitles() = synchronized(titleLock) {
        pendingLayout = null
        hasPendingTitle = false
        titlesFlush?.cancel()
    }

    /** ¿Viene del pane que se ve? En un shell, o antes del primer layout, no hay otro. */
    private fun fromFocused(o: JSONObject): Boolean {
        val l = _layout.value ?: return true
        return isShell || o.optInt("pane") == l.focus
    }

    private fun handle(o: JSONObject): End? {
        when (o.getString("t")) {
            "screen" -> {
                val pane = o.optInt("pane")
                if (isShell || pane == _layout.value?.focus || _layout.value == null) _screen.value++
            }
            "layout" -> {
                val l = Layout.fromJson(o.getJSONObject("layout"))
                val old = _layout.value
                // Otro pane enfocado: su título (el último que mandó), no el del anterior. Si aún
                // no ha mandado ninguno (recién conectados), el de su pestaña.
                val title = if (l.focus in titles) titles[l.focus] else l.tabs.firstOrNull { it.active }?.title?.ifEmpty { null }
                if (old != null && old.withoutTitles() == l.withoutTitles()) {
                    setTitlesThrottled(l, title)
                } else {
                    dropPendingTitles()
                    _layout.value = l
                    _title.value = title
                }
                // Repintar la terminal solo si cambia lo que se pinta (panes, foco, tamaño). El
                // daemon manda otro layout por cada cambio de título de pestaña, y los agentes lo
                // animan sin parar mientras trabajan: no hace falta foto ni repintado por eso.
                if (old == null || old.panes != l.panes || old.focus != l.focus || old.zoomed != l.zoomed ||
                    old.cols != l.cols || old.rows != l.rows
                ) _screen.value++
            }
            "agents" -> _agents.value = Agent.listFromArray(o.getJSONArray("agents"))
            "panenav" -> _paneNav.value = PaneNav.fromJson(o.getJSONObject("nav"))
            "title" -> {
                // Llegan los títulos de todos los panes de la sesión: se guarda cada uno y se
                // enseña el del pane que se ve.
                val t = o.optString("title").ifBlank { null }
                if (titles.size > 256) titles.clear() // panes inventados: que no crezca sin fin
                titles[o.optInt("pane")] = t
                if (fromFocused(o)) setTitlesThrottled(null, t)
            }
            "bell" -> _messages.tryEmit(Message.Bell)
            // Como el resto de textos de la app, con mayúscula (el daemon los manda en minúscula).
            "notice" -> _messages.tryEmit(Message.Notice(o.optString("text").replaceFirstChar { it.uppercase() }))
            "notification" -> _messages.tryEmit(Message.Notice(o.optString("body").replaceFirstChar { it.uppercase() }))
            // Solo el pane que se está viendo puede escribir en el portapapeles (OSC 52).
            "clipboard" -> if (fromFocused(o)) _messages.tryEmit(Message.Clipboard(o.optString("base64")))
            "exited" -> if (isShell) return End.ShellExited
            "ended" -> return End.SessionEnded
            "disconnected" -> return End.Lost(if (o.isNull("error")) null else o.optString("error"))
        }
        return null
    }

    companion object {
        /**
         * Plazo de cada espera de novedades. Largo: cerrar la despierta (`Conn.close`), así
         * que no hace falta sondear a menudo para ver si se cerró (cada vuelta despierta hilos).
         */
        private const val POLL_MS = 30_000
        /** Sin mirar la terminal, cuánto antes de soltar la conexión (ver [pause]). */
        private const val PAUSE_AFTER_MS = 60_000L
        /** Como mucho cuatro cambios de título por segundo (ver [setTitlesThrottled]). */
        private const val TITLE_MS = 250L
        /** Trozo de una subida: cada uno es un cruce JNI y un paso de la barra de progreso. */
        private const val UPLOAD_CHUNK = 64 * 1024
        private val closing = java.util.concurrent.CopyOnWriteArrayList<CompletableDeferred<Unit>>()

        /** Espera (hasta [ms]) a que las terminales que se acaban de cerrar suelten el daemon. */
        suspend fun awaitClosed(ms: Long = 1_500) {
            withTimeoutOrNull(ms) { closing.toList().forEach { it.await() } }
        }
    }
}
