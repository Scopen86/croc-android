package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LanPeerFinderTest {

    @Test
    fun parsesCrocAdvertisement() {
        assertEquals(
            "192.168.50.120:9009",
            LanPeerFinder.parseAdvertisement("croc9009".toByteArray(), "192.168.50.120"),
        )
        assertEquals(
            "192.168.50.120:41234",
            LanPeerFinder.parseAdvertisement("croc41234".toByteArray(), "192.168.50.120"),
        )
    }

    @Test
    fun usesDefaultPortForBareAdvertisement() {
        assertEquals(
            "10.0.0.5:9009",
            LanPeerFinder.parseAdvertisement("croc".toByteArray(), "10.0.0.5"),
        )
    }

    @Test
    fun ignoresForeignOrMalformedPayloads() {
        assertNull(LanPeerFinder.parseAdvertisement("ok".toByteArray(), "10.0.0.5"))
        assertNull(LanPeerFinder.parseAdvertisement("hello".toByteArray(), "10.0.0.5"))
        assertNull(LanPeerFinder.parseAdvertisement("crocnope".toByteArray(), "10.0.0.5"))
        assertNull(LanPeerFinder.parseAdvertisement("croc0".toByteArray(), "10.0.0.5"))
        assertNull(LanPeerFinder.parseAdvertisement("croc70000".toByteArray(), "10.0.0.5"))
        assertNull(LanPeerFinder.parseAdvertisement("croc9009".toByteArray(), ""))
    }

    @Test
    fun bracketsIpv6Senders() {
        assertEquals(
            "[fe80::1]:9009",
            LanPeerFinder.parseAdvertisement("croc9009".toByteArray(), "fe80::1"),
        )
    }

    @Test
    fun formatsRelayHintForPeersWithoutDiscovery() {
        assertEquals("croc --ip 192.168.50.122:9009 <code>", LanPeerFinder.relayHint("192.168.50.122"))
        assertEquals("croc --ip 10.0.0.5:9010 <code>", LanPeerFinder.relayHint("10.0.0.5", 9010))
        assertEquals("croc --ip [fe80::1]:9009 <code>", LanPeerFinder.relayHint("fe80::1"))
        assertNull(LanPeerFinder.relayHint(null))
        assertNull(LanPeerFinder.relayHint(""))
        assertNull(LanPeerFinder.relayHint("10.0.0.5", 0))
    }
}
