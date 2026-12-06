package es.mterm.android.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressTest {
    @Test
    fun reparte_usuario_host_y_puerto() {
        assertEquals(Address(null, "servidor", null), parseAddress("servidor"))
        assertEquals(Address("audit", "10.0.2.2", "2222"), parseAddress(" audit@10.0.2.2:2222 "))
        assertEquals(Address("yo", "casa.lan", null), parseAddress("yo@casa.lan"))
        assertEquals(Address(null, "casa.lan", "22"), parseAddress("casa.lan:22"))
    }

    @Test
    fun ipv6_sola_o_entre_corchetes() {
        assertEquals(Address(null, "fe80::1", null), parseAddress("fe80::1"))
        assertEquals(Address("root", "fe80::1", "2222"), parseAddress("root@[fe80::1]:2222"))
        assertEquals(Address(null, "::1", null), parseAddress("[::1]"))
    }
}
