package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RelaySettingsTest {

    @Test
    fun acceptsHostPortForms() {
        assertNull(RelaySettings.validateAddress("relay.example:9009"))
        assertNull(RelaySettings.validateAddress("192.168.1.10:9009"))
        assertNull(RelaySettings.validateAddress("  localhost:9009  "))
        assertNull(RelaySettings.validateAddress("[::1]:9009"))
    }

    @Test
    fun rejectsMalformedAddresses() {
        assertNotNull(RelaySettings.validateAddress(""))
        assertNotNull(RelaySettings.validateAddress("relay.example"))
        assertNotNull(RelaySettings.validateAddress("relay.example:notaport"))
        assertNotNull(RelaySettings.validateAddress("relay.example:0"))
        assertNotNull(RelaySettings.validateAddress("relay.example:70000"))
        assertNotNull(RelaySettings.validateAddress("::1:9009"))
        assertNotNull(RelaySettings.validateAddress("[::1]"))
        assertNotNull(RelaySettings.validateAddress("bad host:9009"))
    }

    @Test
    fun parsesPortLists() {
        assertEquals(emptyList<String>(), RelaySettings.parsePorts(""))
        assertEquals(emptyList<String>(), RelaySettings.parsePorts("   "))
        assertEquals(listOf("9009", "9010"), RelaySettings.parsePorts("9009, 9010"))
        assertEquals(listOf("9009", "9011"), RelaySettings.parsePorts("9009 9011"))
        assertEquals(listOf("9009"), RelaySettings.parsePorts("9009,9009"))
    }

    @Test
    fun rejectsInvalidPortLists() {
        assertNull(RelaySettings.parsePorts("9009,abc"))
        assertNull(RelaySettings.parsePorts("0"))
        assertNull(RelaySettings.parsePorts("65536"))
    }
}
