package com.scopen86.crocandroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class PublicRelayDirectoryTest {

    private val sevenRelays = listOf(
        "1.getcroc.com:9009",
        "2.getcroc.com:9009",
        "3.getcroc.com:9009",
        "4.getcroc.com:9009",
        "croc.fyrastack.com:9009",
        "relay.crocapp.dev:9009",
        "croc1.neveda.com.br:9009",
    )

    @Test
    fun parsesDirectoryTxtRecord() {
        val record = "v=croc1;relays=" + sevenRelays.joinToString(",")
        assertEquals(sevenRelays, PublicRelayDirectory.parseDirectory(listOf(record)))
        assertEquals(
            sevenRelays,
            PublicRelayDirectory.parseDirectory(listOf("unrelated txt", "  $record  ")),
        )
        assertNull(PublicRelayDirectory.parseDirectory(listOf("unrelated txt")))
        assertNull(
            PublicRelayDirectory.parseDirectory(
                listOf(record, "v=croc1;relays=one.example:9009,two.example:9009"),
            ),
        )
        assertNull(PublicRelayDirectory.parseDirectory(listOf("v=croc1;relays=one.example:9009,one.example:9009")))
        assertNull(PublicRelayDirectory.parseDirectory(listOf("v=croc1;relays=bad")))
        assertNull(PublicRelayDirectory.parseDirectory(listOf("v=croc1;relays=")))
    }

    @Test
    fun relayIndexMatchesGoVectors() {
        val vectors = mapOf(
            "Word-word-word" to 0,
            "acid-acorn-acre" to 1,
            "poker-hedge-floss" to 2,
            "custom-passphrase" to 1,
            "1234-alpha-bravo-charlie" to 2,
        )
        for ((code, expected) in vectors) {
            assertEquals("RelayIndex($code, 3)", expected, PublicRelayDirectory.relayIndex(code, 3))
        }
    }

    @Test
    fun generatesCodeBoundToRelayIndex() {
        val candidates = ArrayDeque(listOf("acid-acorn-acre", "poker-hedge-floss"))
        val code = PublicRelayDirectory.generateCodeForRelay(2, 3) { candidates.removeFirst() }
        assertEquals("poker-hedge-floss", code)
        assertEquals(2, PublicRelayDirectory.relayIndex(code, 3))
    }

    @Test
    fun mapsCodeToAddressUsingFullDirectorySize() {
        val code = "poker-hedge-floss" // index 2 over three entries
        assertEquals("3.getcroc.com:9009", PublicRelayDirectory.addressForCode(code, sevenRelays.take(3)))
        val full = PublicRelayDirectory.addressForCode(code, sevenRelays)
        val index = PublicRelayDirectory.relayIndex(code, sevenRelays.size)
        assertEquals(sevenRelays[index], full)
        assertNull(PublicRelayDirectory.addressForCode(code, emptyList()))
    }

    @Test
    fun validatesCanonicalRelayAddresses() {
        assertTrue(PublicRelayDirectory.validAddress("relay.example:9009"))
        assertTrue(PublicRelayDirectory.validAddress("192.168.1.10:65535"))
        assertTrue(PublicRelayDirectory.validAddress("[::1]:9009"))
        assertFalse(PublicRelayDirectory.validAddress(""))
        assertFalse(PublicRelayDirectory.validAddress("relay.example"))
        assertFalse(PublicRelayDirectory.validAddress("relay.example:0"))
        assertFalse(PublicRelayDirectory.validAddress("relay.example:65536"))
        assertFalse(PublicRelayDirectory.validAddress("relay.example:09009"))
        assertFalse(PublicRelayDirectory.validAddress("::1:9009"))
        assertFalse(PublicRelayDirectory.validAddress("[::1]"))
        assertFalse(PublicRelayDirectory.validAddress("[::1]:9009x"))
        assertFalse(PublicRelayDirectory.validAddress("[]:9009"))
        assertFalse(PublicRelayDirectory.validAddress("bad host:9009"))
        assertFalse(PublicRelayDirectory.validAddress("host/path:9009"))
        assertFalse(PublicRelayDirectory.validAddress("relay.example:9009 "))
        assertEquals("relay.example" to 9009, PublicRelayDirectory.splitAddress("relay.example:9009"))
        assertEquals("::1" to 9009, PublicRelayDirectory.splitAddress("[::1]:9009"))
        assertNull(PublicRelayDirectory.splitAddress("bad"))
    }

    @Test
    fun parsesDohResponsesFromGoogleAndCloudflare() {
        val google = """
            {"Status":0,"Answer":[{"name":"relays.getcroc.com.","type":16,"TTL":12,
            "data":"v=croc1;relays=1.getcroc.com:9009,2.getcroc.com:9009,3.getcroc.com:9009,4.getcroc.com:9009,croc.fyrastack.com:9009,relay.crocapp.dev:9009,croc1.neveda.com.br:9009"}]}
        """.trimIndent()
        val cloudflare = """
            {"Status":0,"Answer":[{"name":"relays.getcroc.com.","type":16,"TTL":60,
            "data":"\"v=croc1;relays=${sevenRelays.joinToString(",")}\""}]}
        """.trimIndent()
        assertEquals(sevenRelays, PublicRelayDirectory.parseDohResponse(google)?.let(PublicRelayDirectory::parseDirectory))
        assertEquals(sevenRelays, PublicRelayDirectory.parseDohResponse(cloudflare)?.let(PublicRelayDirectory::parseDirectory))
        assertNull(PublicRelayDirectory.parseDohResponse("""{"Status":3}"""))
        assertNull(PublicRelayDirectory.parseDohResponse("not json"))
        assertNotNull(PublicRelayDirectory.parseDohResponse("""{"Status":0}"""))
        assertEquals(emptyList<String>(), PublicRelayDirectory.parseDohResponse("""{"Status":0}"""))
        assertEquals("part-onepart-two", PublicRelayDirectory.unquoteTxtData("\"part-one\" \"part-two\""))
        assertEquals("v=croc1;relays=a:1", PublicRelayDirectory.unquoteTxtData("\"v=croc1;relays=a:1\""))
        assertEquals("plain", PublicRelayDirectory.unquoteTxtData("plain"))
    }

    @Test
    fun buildsAndParsesDnsTxtQueries() {
        val id = 0x1234
        val query = DnsTxtCodec.buildQuery(id, "relays.getcroc.com")
        assertEquals(id, ((query[0].toInt() and 0xFF) shl 8) or (query[1].toInt() and 0xFF))
        assertEquals(1, query[5].toInt() and 0xFF) // QDCOUNT
        val question = query.copyOfRange(12, query.size)
        val answer = "v=croc1;relays=" + sevenRelays.joinToString(",")
        val answerBytes = answer.toByteArray(Charsets.UTF_8)

        val packet = ByteArrayOutputStream()
        packet.write(0x12); packet.write(0x34)
        packet.write(0x81); packet.write(0x80) // QR + RD + RA, NOERROR
        packet.write(0x00); packet.write(0x01) // QDCOUNT
        packet.write(0x00); packet.write(0x01) // ANCOUNT
        repeat(4) { packet.write(0) }
        packet.write(question)
        packet.write(0xC0); packet.write(0x0C) // name pointer to question
        packet.write(0x00); packet.write(0x10) // TXT
        packet.write(0x00); packet.write(0x01) // IN
        packet.write(0x00); packet.write(0x00); packet.write(0x00); packet.write(0x3C) // TTL 60
        val rdLength = 1 + answerBytes.size
        packet.write((rdLength ushr 8) and 0xFF); packet.write(rdLength and 0xFF)
        packet.write(answerBytes.size)
        packet.write(answerBytes)

        val parsed = DnsTxtCodec.parseResponse(packet.toByteArray(), id)
        assertEquals(listOf(answer), parsed)
        assertNull(DnsTxtCodec.parseResponse(packet.toByteArray(), id + 1))
        val truncated = packet.toByteArray()
        truncated[2] = (truncated[2].toInt() or 0x02).toByte()
        assertNull(DnsTxtCodec.parseResponse(truncated, id))
        val nxdomain = packet.toByteArray()
        nxdomain[3] = (nxdomain[3].toInt() or 0x03).toByte()
        assertNull(DnsTxtCodec.parseResponse(nxdomain, id))
        assertNull(DnsTxtCodec.parseResponse(ByteArray(4), id))
    }
}
