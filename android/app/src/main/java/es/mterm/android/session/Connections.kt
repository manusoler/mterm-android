package es.mterm.android.session

import es.mterm.android.core.MtermException
import es.mterm.android.core.Native
import es.mterm.android.core.Remote
import es.mterm.android.data.DeviceKey
import es.mterm.android.data.KnownHosts
import es.mterm.android.data.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Una conexión SSH por servidor, compartida por todo lo que la necesita
 * (lista de sesiones, terminales, avisos de agentes): cada cosa va por su
 * propio canal dentro de ella.
 */
class Connections(private val key: DeviceKey, private val knownHosts: KnownHosts) {
    private val open = ConcurrentHashMap<String, Remote>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** Cuántas cosas que duran (terminales, vigilante de avisos) usan cada servidor. */
    private val holds = ConcurrentHashMap<String, Int>()

    /** [serverId] lo usa algo que dura más que una pantalla: [trimIdle] no lo cierra. */
    fun hold(serverId: String) { holds.merge(serverId, 1, Int::plus) }

    fun release(serverId: String) { holds.computeIfPresent(serverId) { _, n -> if (n > 1) n - 1 else null } }

    /**
     * Cierra las conexiones que nadie retiene (las de mirar un servidor de pasada): con la
     * app en segundo plano mantenerlas solo gasta radio con el keepalive. La próxima
     * pantalla que las necesite las reabre.
     */
    fun trimIdle() {
        open.keys.filter { (holds[it] ?: 0) == 0 }.forEach(::drop)
    }

    /**
     * Id del servidor de cada conexión que se abre bien (también con contraseña): el servicio
     * de avisos, parado por una huella o una clave, vuelve a probar en cuanto la app lo arregla.
     */
    private val _opened = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val opened: SharedFlow<String> = _opened

    /**
     * La conexión con [server], abriéndola si hace falta.
     * @param accept huella que el usuario aceptó para un servidor nuevo.
     * @throws MtermException `hostkey-unknown` (con la huella), `hostkey-changed`, `auth`…
     */
    suspend fun get(server: Server, accept: String? = null): Remote = withContext(Dispatchers.IO) {
        locks.getOrPut(server.id) { Mutex() }.withLock {
            open[server.id]?.let { if (!it.isClosed) return@withLock it else it.close() }
            val h = Native.connect(server.host, server.port, server.user, key.privatePem(), null, knownHosts.path, accept)
            Remote(h).also {
                open[server.id] = it
                _opened.tryEmit(server.id)
            }
        }
    }

    /** Conexión de un solo uso con contraseña (para instalar la clave). */
    suspend fun withPassword(server: Server, password: String, accept: String? = null): Remote = withContext(Dispatchers.IO) {
        Remote(Native.connect(server.host, server.port, server.user, null, password, knownHosts.path, accept))
            .also { _opened.tryEmit(server.id) }
    }

    /** Para cerrar en segundo plano: cerrar espera a las llamadas en curso, que pueden tardar. */
    private val closer = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Cierra la conexión con un servidor (p. ej. tras un error de red, para
     * reabrirla limpia). No bloquea: se puede llamar desde el hilo principal.
     */
    fun drop(serverId: String) {
        val r = open.remove(serverId) ?: return
        closer.launch { r.close() }
    }

    fun dropAll() {
        open.keys.toList().forEach(::drop)
    }
}
