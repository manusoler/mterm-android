package es.mterm.android.data

import org.json.JSONArray
import org.json.JSONObject

/** Un servidor guardado. */
data class Server(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = 22,
    val user: String,
    /** Avisar cuando un agente de este servidor te necesite. */
    val notify: Boolean = false,
) {
    val label: String get() = name.ifBlank { host }
    val address: String get() = if (port == 22) "$user@$host" else "$user@$host:$port"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("host", host).put("port", port)
        .put("user", user).put("notify", notify)

    companion object {
        fun fromJson(o: JSONObject) = Server(
            id = o.getString("id"),
            name = o.optString("name"),
            host = o.getString("host"),
            port = o.optInt("port", 22),
            user = o.getString("user"),
            notify = o.optBoolean("notify", false),
        )
    }
}

/** Una sesión del daemon de un servidor. */
data class SessionInfo(val name: String, val clients: Int, val tabs: Int, val panes: Int) {
    companion object {
        /** `SessionInfo` de mterm serializado por serde: un objeto con sus campos. */
        fun listFromJson(json: String): List<SessionInfo> = JSONArray(json).objects().map {
            SessionInfo(it.getString("name"), it.optInt("clients"), it.optInt("tabs"), it.optInt("panes"))
        }
    }
}

/** Un agente de código (ver `agents_json` en el puente). */
data class Agent(
    val pane: Int,
    val session: String,
    val profile: String,
    val state: String,
    val label: String,
    val icon: String,
    val urgency: Int,
    val sinceMs: Long,
    val detail: String?,
    val project: String,
    val branch: String?,
) {
    val needsYou: Boolean get() = state == "needs-input"
    val projectName: String get() = project.trimEnd('/').substringAfterLast('/')

    companion object {
        fun listFromJson(json: String): List<Agent> = listFromArray(JSONArray(json))
        fun listFromArray(a: JSONArray): List<Agent> = a.objects().map {
            Agent(
                pane = it.getInt("pane"),
                session = it.getString("session"),
                profile = it.getString("profile"),
                state = it.getString("state"),
                label = it.getString("label"),
                icon = it.getString("icon"),
                urgency = it.optInt("urgency", 9),
                sinceMs = it.optLong("since_ms"),
                detail = it.optStringOrNull("detail"),
                project = it.optString("project"),
                branch = it.optStringOrNull("branch"),
            )
        }.sortedWith(compareBy({ it.urgency }, { it.sinceMs }))
    }
}

/** Pestaña del layout de una sesión. `agent`: estado del agente más urgente. */
data class Tab(val id: Int, val title: String, val active: Boolean, val agent: String?)
data class PaneRect(val pane: Int, val x: Int, val y: Int, val w: Int, val h: Int)

data class Layout(val cols: Int, val rows: Int, val tabs: List<Tab>, val panes: List<PaneRect>, val focus: Int, val zoomed: Boolean) {
    val focusRect: PaneRect? get() = panes.firstOrNull { it.pane == focus }

    /** El mismo layout sin los títulos de las pestañas: para saber si solo han cambiado ellos. */
    fun withoutTitles() = copy(tabs = tabs.map { it.copy(title = "") })

    companion object {
        fun fromJson(o: JSONObject) = Layout(
            cols = o.optInt("cols"),
            rows = o.optInt("rows"),
            tabs = o.getJSONArray("tabs").objects().map {
                // `agent` es un `AgentState` de serde: "Working" o {"Exited": {...}}.
                val agent = when (val a = it.opt("agent")) {
                    is String -> a
                    is JSONObject -> a.keys().asSequence().firstOrNull()
                    else -> null
                }
                Tab(it.getInt("id"), it.optString("title"), it.optBoolean("active"), agent)
            },
            panes = o.getJSONArray("panes").objects().map {
                PaneRect(it.getInt("pane"), it.getInt("x"), it.getInt("y"), it.getInt("w"), it.getInt("h"))
            },
            focus = o.optInt("focus"),
            zoomed = o.optBoolean("zoomed"),
        )
    }
}

/** Con un pane por pestaña: el enfocado es el [index] (desde 1) de [count], y si tiene vecino en cada dirección. */
data class PaneNav(val index: Int, val count: Int, val left: Boolean, val right: Boolean, val up: Boolean, val down: Boolean) {
    fun has(dir: String) = when (dir) { "left" -> left; "right" -> right; "up" -> up; "down" -> down; else -> false }

    companion object {
        fun fromJson(o: JSONObject) = PaneNav(
            o.optInt("index"), o.optInt("count"),
            o.optBoolean("left"), o.optBoolean("right"), o.optBoolean("up"), o.optBoolean("down"),
        )
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key)) null else optString(key).takeIf { has(key) }

/** Lo que se escribe en el campo del host, repartido: lo que no venga, null. */
data class Address(val user: String?, val host: String, val port: String?)

/**
 * «usuario@host:puerto», la costumbre de ssh, en sus partes: pegado en el campo del host,
 * dejaba un servidor imposible («audit@host:2222» con el puerto 22). Una IPv6 va sola
 * (`fe80::1`) o entre corchetes si lleva puerto (`[fe80::1]:2222`).
 */
fun parseAddress(input: String): Address {
    var rest = input.trim()
    val user = rest.substringBefore('@', "").ifEmpty { null }
    rest = rest.substringAfter('@')
    if (rest.startsWith("[") && "]" in rest) {
        val port = rest.substringAfter("]").removePrefix(":").ifEmpty { null }
        return Address(user, rest.substring(1, rest.indexOf(']')), port)
    }
    if (rest.count { it == ':' } == 1) return Address(user, rest.substringBefore(':'), rest.substringAfter(':').ifEmpty { null })
    return Address(user, rest, null)
}
