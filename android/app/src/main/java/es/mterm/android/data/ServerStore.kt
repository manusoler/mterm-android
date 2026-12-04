package es.mterm.android.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.util.UUID

/** Servidores guardados (preferencias, en JSON). Sin contraseñas: nunca se guardan. */
class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("servers", Context.MODE_PRIVATE)
    private val _servers = MutableStateFlow(load())
    val servers: StateFlow<List<Server>> = _servers

    private fun load(): List<Server> = runCatching {
        JSONArray(prefs.getString("list", "[]")).objects().map(Server::fromJson)
    }.getOrDefault(emptyList())

    private fun save(list: List<Server>) {
        prefs.edit().putString("list", JSONArray(list.map { it.toJson() }).toString()).apply()
        _servers.value = list
    }

    fun get(id: String): Server? = _servers.value.firstOrNull { it.id == id }

    fun upsert(server: Server): Server {
        val s = if (server.id.isEmpty()) server.copy(id = UUID.randomUUID().toString()) else server
        val list = _servers.value
        save(if (list.any { it.id == s.id }) list.map { if (it.id == s.id) s else it } else list + s)
        return s
    }

    fun delete(id: String) = save(_servers.value.filterNot { it.id == id })
}
