package es.mterm.android.session

/**
 * Los errores de red llegan del núcleo tal cual los da el sistema
 * («conectar con host:22: Network is unreachable (os error 101)»). Para el
 * usuario, una frase corta en español; `null` si no es uno de los habituales
 * (entonces se enseña el mensaje original).
 */
fun friendlyError(raw: String?): String? {
    val m = raw?.lowercase() ?: return null
    return when {
        "os error 101" in m || "network is unreachable" in m -> "sin red"
        "os error 111" in m || "connection refused" in m -> "el servidor rechaza la conexión (¿está apagado o es otro puerto?)"
        "os error 113" in m || "no route to host" in m -> "no se llega al servidor"
        "os error 110" in m || "timed out" in m || "no contesta" in m -> "el servidor no contesta"
        "lookup address" in m || "name or service not known" in m || "no address associated" in m ||
            "nodename nor servname" in m -> "no se encuentra el servidor (¿está bien escrito el nombre?)"
        "os error 104" in m || "connection reset" in m || "broken pipe" in m || "os error 32" in m -> "se cortó la conexión"
        else -> null
    }
}
