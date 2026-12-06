package es.mterm.android

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import es.mterm.android.core.Native
import es.mterm.android.core.nativeLoaded
import es.mterm.android.data.DeviceKey
import es.mterm.android.data.KnownHosts
import es.mterm.android.data.ServerStore
import es.mterm.android.data.Settings
import es.mterm.android.service.AgentWatchService
import es.mterm.android.session.Connections
import es.mterm.android.session.NetworkWatcher
import java.io.File

class MtermApp : Application() {
    lateinit var servers: ServerStore
        private set
    lateinit var deviceKey: DeviceKey
        private set
    lateinit var settings: Settings
        private set
    lateinit var knownHosts: KnownHosts
        private set
    lateinit var connections: Connections
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        servers = ServerStore(this)
        deviceKey = DeviceKey(this)
        settings = Settings(this)
        knownHosts = KnownHosts(File(filesDir, "known_hosts"))
        connections = Connections(deviceKey, knownHosts)
        NetworkWatcher.start(this)
        // Primer/segundo plano: las sesiones abiertas se lo dicen al daemon y
        // al volver se reconecta enseguida lo que se haya caído.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                main.removeCallbacks(trim)
                Foreground.set(true)
                tellCore()
            }

            override fun onStop(owner: LifecycleOwner) {
                Foreground.set(false)
                tellCore()
                main.postDelayed(trim, TRIM_DELAY_MS)
            }
        })
        AgentWatchService.sync(this)
    }

    private val main = Handler(Looper.getMainLooper())
    /** Un solo hilo: los avisos al núcleo llegan en orden, y nunca desde el de la interfaz. */
    private val coreNotifier = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** El keepalive del núcleo depende de si se mira la app (ver Native.setForeground). */
    private fun tellCore() {
        if (nativeLoaded) coreNotifier.execute { Native.setForeground(Foreground.value) }
    }
    // Un rato después de salir, no al instante: volver enseguida no tiene que reconectar.
    private val trim = Runnable { if (!Foreground.value) connections.trimIdle() }

    companion object {
        private const val TRIM_DELAY_MS = 60_000L

        lateinit var instance: MtermApp
            private set
    }
}

/** ¿Está la app a la vista? Lo escuchan las sesiones de terminal. */
object Foreground {
    private val listeners = mutableSetOf<(Boolean) -> Unit>()
    @Volatile var value = false
        private set

    @Synchronized fun set(v: Boolean) {
        value = v
        listeners.toList().forEach { it(v) }
    }

    @Synchronized fun listen(f: (Boolean) -> Unit) { listeners += f }
    @Synchronized fun unlisten(f: (Boolean) -> Unit) { listeners -= f }
}
