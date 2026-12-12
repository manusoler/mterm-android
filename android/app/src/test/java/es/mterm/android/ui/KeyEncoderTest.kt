package es.mterm.android.ui

import es.mterm.android.ui.KeyEncoder.Key
import es.mterm.android.ui.KeyEncoder.Mods
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyEncoderTest {
    private fun s(b: ByteArray) = String(b)

    @Test
    fun flechas_normales_de_aplicacion_y_con_modificadores() {
        assertEquals("\u001b[A", s(KeyEncoder.key(Key.UP)))
        assertEquals("\u001bOA", s(KeyEncoder.key(Key.UP, cursorKeysApp = true)))
        assertEquals("\u001b[1;5D", s(KeyEncoder.key(Key.LEFT, Mods(ctrl = true))))
        assertEquals("\u001b[1;3C", s(KeyEncoder.key(Key.RIGHT, Mods(alt = true), cursorKeysApp = true)))
    }

    @Test
    fun rueda_del_raton_sgr_y_clasica() {
        assertEquals("\u001b[<64;5;10M", s(KeyEncoder.wheel(true, 4, 9, sgr = true)!!))
        assertEquals("\u001b[<65;1;1M", s(KeyEncoder.wheel(false, 0, 0, sgr = true)!!))
        assertEquals("\u001b[M\u0060!!", s(KeyEncoder.wheel(true, 0, 0, sgr = false)!!))
        assertEquals(null, KeyEncoder.wheel(true, 300, 0, sgr = false))
    }

    @Test
    fun teclas_de_edicion_y_funcion() {
        assertEquals("\u001b[5~", s(KeyEncoder.key(Key.PAGE_UP)))
        assertEquals("\u001b[3;2~", s(KeyEncoder.key(Key.DELETE, Mods(shift = true))))
        assertEquals("\u001bOP", s(KeyEncoder.key(Key.F1)))
        assertEquals("\u001b[24~", s(KeyEncoder.key(Key.F12)))
        assertEquals("\u007f", s(KeyEncoder.key(Key.BACKSPACE)))
        assertEquals("\u001b[Z", s(KeyEncoder.key(Key.TAB, Mods(shift = true))))
    }

    @Test
    fun ctrl_y_alt_sobre_texto() {
        assertEquals("\u0003", s(KeyEncoder.text("c", Mods(ctrl = true))))
        assertEquals("\u0001", s(KeyEncoder.text("A", Mods(ctrl = true))))
        assertEquals("\u001bx", s(KeyEncoder.text("x", Mods(alt = true))))
        assertEquals("\u001b\u0003", s(KeyEncoder.text("c", Mods(ctrl = true, alt = true))))
        assertEquals("ls\r", s(KeyEncoder.text("ls\n")))
    }

    @Test
    fun pegado_entre_corchetes() {
        assertEquals("a\rb", s(KeyEncoder.paste("a\nb", false)))
        assertEquals("\u001b[200~a[201~b\u001b[201~", s(KeyEncoder.paste("a\u001b[201~b", true)))
        // Un fin de pegado partido en dos no se recompone: el texto no sale de los corchetes.
        val partido = s(KeyEncoder.paste("x\u001b[20\u001b[201~1~echo MAL\n", true))
        assertEquals("\u001b[200~x[20[201~1~echo MAL\r\u001b[201~", partido)
        assertEquals(1, Regex("\u001b\\[201~").findAll(partido).count())
        assertEquals("\u001b[200~a201~\u001b[201~", s(KeyEncoder.paste("a\u009b201~", true)))
        // Sin corchetes tampoco pasan secuencias.
        assertEquals("a[31mb", s(KeyEncoder.paste("a\u001b[31mb", false)))
    }

    @Test
    fun pegado_de_varias_lineas_sin_corchetes() {
        assertTrue(KeyEncoder.pasteRunsCommands("ls\nrm x", false))
        assertFalse(KeyEncoder.pasteRunsCommands("ls\nrm x", true))
        // Un solo salto al final es lo de siempre al copiar una línea: no se pregunta.
        assertFalse(KeyEncoder.pasteRunsCommands("ls -la\n", false))
        assertFalse(KeyEncoder.pasteRunsCommands("hola", false))
    }
}
