package es.mterm.android.data

import java.io.File

/** El `known_hosts` propio de la app (formato OpenSSH, lo escribe el núcleo). */
class KnownHosts(val file: File) {
    val path: String get() = file.path

    /** Olvida la clave guardada de un servidor (para cuando se reinstaló de verdad). */
    fun forget(host: String, port: Int): Boolean {
        if (!file.exists()) return false
        val pattern = if (port == 22) host else "[$host]:$port"
        val lines = file.readLines()
        val kept = lines.filterNot { line ->
            line.substringBefore(' ').split(',').any { it == pattern }
        }
        if (kept.size == lines.size) return false
        file.writeText(kept.joinToString("\n", postfix = if (kept.isEmpty()) "" else "\n"))
        return true
    }
}
