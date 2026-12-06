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
        // El script de instalar la clave: la misma clave ya está con otras opciones.
        "con otras opciones" in m -> "la clave del móvil ya está en su authorized_keys con otras opciones (con o sin restricciones) y es la que vale: borra esa línea y vuelve a instalarla"
        "os error 104" in m || "connection reset" in m || "broken pipe" in m || "os error 32" in m -> "se cortó la conexión"
        else -> null
    }
}

/**
 * Por qué falló conectar con [server], en una frase para el usuario: los problemas de
 * clave y de huella tienen la suya (el mensaje de una huella desconocida es la propia
 * huella), y los de red pasan por [friendlyError].
 */
fun connectFailure(kind: String, message: String?, server: String): String = when (kind) {
    "auth" -> "$server no acepta la clave del móvil"
    "hostkey-unknown" -> "aún no has aceptado la huella de $server: ábrelo desde la lista para comprobarla"
    "hostkey-changed" -> "la huella de $server ha cambiado: revísala en su ficha antes de seguir"
    else -> friendlyError(message)?.let { "$server: $it" } ?: message ?: "error desconocido"
}

/**
 * Por qué falló el `ssh` que lanza [via] hacia [target] para instalar la clave: lo que
 * cuenta su stderr («Permission denied (publickey)», «Host key verification failed»).
 */
fun nestedSshFailure(message: String?, via: String, target: String): String {
    val m = message?.lowercase() ?: ""
    return when {
        "permission denied" in m -> "$target no deja entrar a $via sin contraseña (BatchMode): $via tiene que poder entrar en $target con su propia clave"
        "host key verification failed" in m -> "$via aún no conoce la huella de $target: conéctate una vez a mano desde $via para aceptarla"
        "command not found" in m && "ssh" in m -> "$via no tiene el cliente ssh"
        else -> friendlyError(message)?.let { "$target: $it" } ?: message ?: "error desconocido"
    }
}
