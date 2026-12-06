package es.mterm.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HostKeyTest {
    @Test fun huellaYTipo() {
        val k = HostKey.parse("SHA256:abc ecdsa")
        assertEquals("SHA256:abc", k.fingerprint) // lo que se devuelve al aceptar
        assertEquals("ECDSA · SHA256:abc", k.shown)
    }

    @Test fun sinTipo() {
        assertEquals(HostKey("SHA256:abc", null), HostKey.parse("SHA256:abc"))
        assertEquals(HostKey("SHA256:abc", null), HostKey.parse("SHA256:abc desconocido"))
        assertEquals("SHA256:abc", HostKey.parse("SHA256:abc").shown)
    }
}
