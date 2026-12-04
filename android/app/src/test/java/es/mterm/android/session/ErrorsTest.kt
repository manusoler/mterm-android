package es.mterm.android.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ErrorsTest {
    @Test
    fun errores_de_red_habituales() {
        assertEquals("sin red", friendlyError("conectar con 10.0.2.2:2222: Network is unreachable (os error 101)"))
        assertEquals("el servidor no contesta", friendlyError("servidor:22 no contesta"))
        assertEquals("se cortó la conexión", friendlyError("Connection reset by peer (os error 104)"))
        assertEquals(true, friendlyError("conectar con x:22: Connection refused (os error 111)")?.startsWith("el servidor rechaza"))
    }

    @Test
    fun lo_demas_se_queda_como_esta() {
        assertNull(friendlyError("el daemon rechazó la conexión: versión"))
        assertNull(friendlyError(null))
    }
}
