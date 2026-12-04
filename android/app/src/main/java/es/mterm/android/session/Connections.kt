package es.mterm.android.session

import es.mterm.android.core.MtermException
import es.mterm.android.core.Native
import es.mterm.android.core.Remote
import es.mterm.android.data.DeviceKey
import es.mterm.android.data.KnownHosts
import es.mterm.android.data.Server
import kotlinx.coroutines.Dispatchers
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

    /**
     * La conexión con [server], abriéndola si hace falta.
     * @param accept huella que el usuario aceptó para un servidor nuevo.
     * @throws MtermException `hostkey-unknown` (con la huella), `hostkey-changed`, `auth`…
     */
    suspend fun get(server: Server, accept: String? = null): Remote = withContext(Dispatchers.IO) {
        locks.getOrPut(server.id) { Mutex() }.withLock {
            open[server.id]?.let { if (!it.isClosed) return@withLock it else it.close() }
            val h = Native.connect(server.host, server.port, server.user, key.privatePem(), null, knownHosts.path, accept)
            Remote(h).also { open[server.id] = it }
        }
    }

    /** Conexión de un solo uso con contraseña (para instalar la clave). */
    suspend fun withPassword(server: Server, password: String, accept: String? = null): Remote = withContext(Dispatchers.IO) {
        Remote(Native.connect(server.host, server.port, server.user, null, password, knownHosts.path, accept))
    }

    /** Cierra la conexión con un servidor (p. ej. tras un error de red, para reabrirla limpia). */
    fun drop(serverId: String) {
        open.remove(serverId)?.close()
    }

    fun dropAll() {
        open.keys.toList().forEach(::drop)
    }
}
