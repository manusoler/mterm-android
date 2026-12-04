package es.mterm.android

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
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
            override fun onStart(owner: LifecycleOwner) = Foreground.set(true)
            override fun onStop(owner: LifecycleOwner) = Foreground.set(false)
        })
        AgentWatchService.sync(this)
    }

    companion object {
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
