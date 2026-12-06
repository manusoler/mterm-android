package es.mterm.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgoTest {
    private val now = 1_000_000_000_000L
    private fun minutesAgo(m: Long) = ago(now - m * 60_000, now)

    @Test fun sinInstanteNoSeDiceNada() {
        assertNull(ago(0, now))
        assertNull(ago(-5, now))
    }

    @Test fun tramos() {
        assertEquals("ahora", minutesAgo(0))
        assertEquals("hace 1 min", minutesAgo(1))
        assertEquals("hace 59 min", minutesAgo(59))
        assertEquals("hace 1 h", minutesAgo(60))
        assertEquals("hace 47 h", minutesAgo(47 * 60))
        assertEquals("hace 2 días", minutesAgo(48 * 60))
    }

    @Test fun unRelojAdelantadoDiceAhora() {
        assertEquals("ahora", ago(now + 90_000, now))
    }
}
