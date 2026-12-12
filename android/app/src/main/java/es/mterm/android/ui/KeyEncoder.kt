package es.mterm.android.ui

/**
 * Teclas → bytes para el programa, como haría un xterm.
 * Puro (sin Android) para poder probarlo en el PC.
 */
object KeyEncoder {
    enum class Key { UP, DOWN, RIGHT, LEFT, HOME, END, PAGE_UP, PAGE_DOWN, INSERT, DELETE, ESC, TAB, ENTER, BACKSPACE, F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12 }

    data class Mods(val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false) {
        /** Parámetro de modificadores de xterm (1 = ninguno). */
        val param: Int get() = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        val any: Boolean get() = ctrl || alt || shift
    }

    private const val ESC = "\u001b"

    fun key(k: Key, mods: Mods = Mods(), cursorKeysApp: Boolean = false): ByteArray {
        val s = when (k) {
            Key.UP -> cursor('A', mods, cursorKeysApp)
            Key.DOWN -> cursor('B', mods, cursorKeysApp)
            Key.RIGHT -> cursor('C', mods, cursorKeysApp)
            Key.LEFT -> cursor('D', mods, cursorKeysApp)
            Key.HOME -> cursor('H', mods, cursorKeysApp)
            Key.END -> cursor('F', mods, cursorKeysApp)
            Key.PAGE_UP -> tilde(5, mods)
            Key.PAGE_DOWN -> tilde(6, mods)
            Key.INSERT -> tilde(2, mods)
            Key.DELETE -> tilde(3, mods)
            Key.ESC -> ESC
            Key.TAB -> if (mods.shift) "$ESC[Z" else "\t"
            Key.ENTER -> if (mods.alt) "$ESC\r" else "\r"
            Key.BACKSPACE -> when {
                mods.ctrl -> "\u0008"
                mods.alt -> "$ESC\u007f"
                else -> "\u007f"
            }
            Key.F1 -> ss3OrCsi('P', mods)
            Key.F2 -> ss3OrCsi('Q', mods)
            Key.F3 -> ss3OrCsi('R', mods)
            Key.F4 -> ss3OrCsi('S', mods)
            Key.F5 -> tilde(15, mods)
            Key.F6 -> tilde(17, mods)
            Key.F7 -> tilde(18, mods)
            Key.F8 -> tilde(19, mods)
            Key.F9 -> tilde(20, mods)
            Key.F10 -> tilde(21, mods)
            Key.F11 -> tilde(23, mods)
            Key.F12 -> tilde(24, mods)
        }
        return s.toByteArray()
    }

    /**
     * Un paso de la rueda del ratón (botones 64/65 de xterm) en la celda [col], [row]
     * (desde 0). La codificación clásica no llega más allá de la columna 223: `null`.
     */
    fun wheel(up: Boolean, col: Int, row: Int, sgr: Boolean): ByteArray? {
        val b = if (up) 64 else 65
        if (sgr) return "$ESC[<$b;${col + 1};${row + 1}M".toByteArray()
        if (col > 222 || row > 222) return null
        return byteArrayOf(0x1b, '['.code.toByte(), 'M'.code.toByte(), (b + 32).toByte(), (col + 33).toByte(), (row + 33).toByte())
    }

    private fun cursor(c: Char, m: Mods, app: Boolean) = when {
        m.any -> "$ESC[1;${m.param}$c"
        app -> "${ESC}O$c"
        else -> "$ESC[$c"
    }

    private fun tilde(n: Int, m: Mods) = if (m.any) "$ESC[$n;${m.param}~" else "$ESC[$n~"

    private fun ss3OrCsi(c: Char, m: Mods) = if (m.any) "$ESC[1;${m.param}$c" else "${ESC}O$c"

    /** Texto tecleado, aplicando Ctrl/Alt de la fila de teclas extra. */
    fun text(s: String, mods: Mods = Mods()): ByteArray {
        if (!mods.ctrl && !mods.alt) return s.replace('\n', '\r').toByteArray()
        val out = StringBuilder()
        for (ch in s) {
            val c = if (mods.ctrl) ctrl(ch) else ch.toString()
            out.append(if (mods.alt) "$ESC$c" else c)
        }
        return out.toString().toByteArray()
    }

    /** Ctrl + carácter: `a`→0x01 … `z`→0x1a, `[`→ESC, espacio/`@`→NUL, `?`→DEL… */
    fun ctrl(ch: Char): String = when (ch) {
        in 'a'..'z' -> (ch.code - 'a'.code + 1).toChar().toString()
        in 'A'..'Z' -> (ch.code - 'A'.code + 1).toChar().toString()
        ' ', '@', '2' -> "\u0000"
        '[', '3' -> ESC
        '\\', '4' -> "\u001c"
        ']', '5' -> "\u001d"
        '^', '6' -> "\u001e"
        '_', '-', '7' -> "\u001f"
        '?', '8' -> "\u007f"
        else -> ch.toString()
    }

    /**
     * Pegado: entre corchetes si el programa lo pidió, sin dejar que el texto los cierre.
     * Fuera todos los ESC (y el CSI de 8 bits), como xterm y mterm-gui: quitar solo
     * «ESC[201~» dejaba pasar uno partido en dos que se recomponía al quitarlo. También sin
     * corchetes: un texto copiado de una web podía llevar secuencias escondidas.
     */
    fun paste(s: String, bracketed: Boolean): ByteArray {
        val text = s.replace("\r\n", "\r").replace('\n', '\r').filterNot { it == '\u001b' || it == '\u009b' }
        return (if (bracketed) "$ESC[200~$text$ESC[201~" else text).toByteArray()
    }

    /** Sin corchetes, cada salto de línea es un Intro: pegar varias líneas ejecuta comandos. */
    fun pasteRunsCommands(s: String, bracketed: Boolean) = !bracketed && s.trimEnd('\n', '\r').any { it == '\n' || it == '\r' }
}
