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
}
