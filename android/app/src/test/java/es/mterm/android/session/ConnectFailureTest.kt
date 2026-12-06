package es.mterm.android.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConnectFailureTest {
    @Test fun clavesYHuellasConFrasePropia() {
        assertEquals("A no acepta la clave del móvil", connectFailure("auth", "x", "A"))
        // El mensaje de una huella desconocida es la propia huella: no se enseña tal cual.
        assertFalse(connectFailure("hostkey-unknown", "SHA256:abc", "A").contains("SHA256"))
        assertFalse(connectFailure("hostkey-changed", "SHA256:abc", "A").contains("SHA256"))
    }

    @Test fun redEnEspanol() {
        assertEquals(
            "A: el servidor rechaza la conexión (¿está apagado o es otro puerto?)",
            connectFailure("error", "conectar con 127.0.0.1:2223: Connection refused (os error 111)", "A"),
        )
        assertEquals("raro", connectFailure("error", "raro", "A"))
    }

    @Test fun sshAnidado() {
        assert(nestedSshFailure("salió con Some(255): u@b: Permission denied (publickey).", "A", "B").startsWith("B no deja entrar a A"))
        assert(nestedSshFailure("salió con Some(255): Host key verification failed.", "A", "B").startsWith("A aún no conoce la huella de B"))
        assertEquals("B: el servidor no contesta", nestedSshFailure("ssh: connect to host b port 22: Connection timed out", "A", "B"))
    }

    @Test fun claveYaPuestaConOtrasOpciones() {
        val core = "esa clave ya está en ~/.ssh/authorized_keys con otras opciones; borra esa línea y vuelve a instalarla"
        assert(connectFailure("error", core, "A").startsWith("A: la clave del móvil ya está"))
        assert(nestedSshFailure("salió con Some(3): mterm: $core", "A", "B").startsWith("B: la clave del móvil ya está"))
    }
}
