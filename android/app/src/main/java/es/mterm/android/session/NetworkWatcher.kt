package es.mterm.android.session

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Avisa cuando vuelve la red o cambia (wifi ↔ datos): las sesiones caídas
 * reintentan en ese momento en vez de esperar a su próximo reintento.
 */
object NetworkWatcher {
    private val _changes = MutableStateFlow(0)
    /** Sube cada vez que hay una red nueva disponible. */
    val changes: StateFlow<Int> = _changes

    fun start(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _changes.value++
            }
        })
    }
}
