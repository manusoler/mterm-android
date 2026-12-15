package es.mterm.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class UploadTest {
    @Test
    fun laRutaSePegaEntreComillasSoloSiHaceFalta() {
        assertEquals("/home/manu/informe-2026.pdf", shellPath("/home/manu/informe-2026.pdf"))
        assertEquals("/srv/año/foto.png", shellPath("/srv/año/foto.png"))
        assertEquals("'/home/manu/mis cosas/a.txt'", shellPath("/home/manu/mis cosas/a.txt"))
        assertEquals("'/tmp/l'\\''año.txt'", shellPath("/tmp/l'año.txt"))
        assertEquals("'/tmp/\$HOME;rm'", shellPath("/tmp/\$HOME;rm"))
        assertEquals("''", shellPath(""))
    }

    @Test
    fun tamaños() {
        assertEquals("512 B", formatSize(512))
        assertEquals("2 KB", formatSize(2048))
        assertEquals("1,5 MB", formatSize(1024 * 1024 * 3 / 2))
        assertEquals("2,00 GB", formatSize(2L * 1024 * 1024 * 1024))
    }
}
