package com.scopen86.crocandroid

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Public croc relay pool resolution for Android.
 *
 * The Go core resolves `relays.getcroc.com` TXT through Go's default DNS
 * resolver, which has no `/etc/resolv.conf` to read on Android and therefore
 * falls back to the frozen four-relay pool. croc web and the CLI use the
 * current DNS directory (seven relays today), so code-to-relay hashing with
 * the wrong list puts the two peers on different relays.
 *
 * Kotlin resolves the same TXT directory with the Android resolver / DoH,
 * derives the relay address (or generates a code bound to a reachable relay)
 * and passes it explicitly to the Go core in the transfer config.
 */
object PublicRelayDirectory {
    const val DIRECTORY_NAME = "relays.getcroc.com"
    const val TXT_PREFIX = "v=croc1;relays="
    const val MAX_ADDRESSES = 64

    /** Frozen legacy pool, mirrors publicrelay.FallbackRelays in the Go core. */
    val FALLBACK: List<String> = listOf(
        "1.getcroc.com:9009",
        "2.getcroc.com:9009",
        "3.getcroc.com:9009",
        "4.getcroc.com:9009",
    )

    data class Snapshot(
        val addresses: List<String>,
        val fetchedAtMs: Long,
        val source: String,
    )

    /** Mirrors Go's publicrelay.ParseDirectory. Returns null when invalid. */
    fun parseDirectory(records: List<String>): List<String>? {
        var addresses: List<String>? = null
        for (raw in records) {
            val record = raw.trim()
            if (!record.startsWith(TXT_PREFIX)) continue
            if (addresses != null) return null
            if (record.length > 16384) return null
            val parsed = record.removePrefix(TXT_PREFIX).split(",").map { it.trim() }
            if (!validAddresses(parsed)) return null
            addresses = parsed
        }
        return addresses
    }

    fun validAddresses(addresses: List<String>): Boolean {
        if (addresses.isEmpty() || addresses.size > MAX_ADDRESSES) return false
        val seen = HashSet<String>()
        for (address in addresses) {
            if (!validAddress(address)) return false
            if (!seen.add(address.lowercase())) return false
        }
        return true
    }

    /** Mirrors Go's publicrelay.ValidAddress (canonical host:port). */
    fun validAddress(address: String): Boolean {
        if (address.isEmpty() || address.any { it in "/?#@ \t\r\n\\" }) return false
        val host: String
        val port: String
        if (address.startsWith("[")) {
            val end = address.indexOf(']')
            if (end <= 1 || end + 1 >= address.length || address[end + 1] != ':') return false
            host = address.substring(1, end)
            port = address.substring(end + 2)
            if (port.any { !it.isDigit() }) return false
        } else {
            val colon = address.lastIndexOf(':')
            if (colon <= 0) return false
            host = address.substring(0, colon)
            port = address.substring(colon + 1)
            if (host.contains(':') || port.any { !it.isDigit() }) return false
        }
        if (host.isEmpty()) return false
        val number = port.toIntOrNull() ?: return false
        if (number !in 1..65535 || number.toString() != port) return false
        val canonical = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        return canonical == address
    }

    fun splitAddress(address: String): Pair<String, Int>? {
        if (!validAddress(address)) return null
        return if (address.startsWith("[")) {
            val end = address.indexOf(']')
            address.substring(1, end) to address.substring(end + 2).toInt()
        } else {
            val colon = address.lastIndexOf(':')
            address.substring(0, colon) to address.substring(colon + 1).toInt()
        }
    }

    /**
     * Mirrors Go's codephrase.RelayIndex: SHA-256 over the exact UTF-8 bytes,
     * interpreted as an unsigned big-endian integer, modulo relayCount.
     */
    fun relayIndex(code: String, relayCount: Int): Int {
        require(relayCount > 0) { "relay count must be positive" }
        val digest = MessageDigest.getInstance("SHA-256").digest(code.toByteArray(Charsets.UTF_8))
        return BigInteger(1, digest).mod(BigInteger.valueOf(relayCount.toLong())).toInt()
    }

    /** Mirrors Go's codephrase.GenerateForRelay. */
    fun generateCodeForRelay(relayIndex: Int, relayCount: Int, generate: () -> String): String {
        require(relayCount > 0) { "relay count must be positive" }
        require(relayIndex in 0 until relayCount) { "relay index is outside the pool" }
        while (true) {
            val code = generate()
            if (relayIndex(code, relayCount) == relayIndex) return code
        }
    }

    fun addressForCode(code: String, addresses: List<String>): String? {
        if (addresses.isEmpty()) return null
        return addresses[relayIndex(code, addresses.size)]
    }

    /** Parses a DNS-over-HTTPS JSON response into raw TXT record strings. */
    fun parseDohResponse(body: String): List<String>? {
        return try {
            val root = JSONObject(body)
            if (root.optInt("Status", -1) != 0) return null
            val answers = root.optJSONArray("Answer") ?: return emptyList()
            val records = mutableListOf<String>()
            for (i in 0 until answers.length()) {
                val answer = answers.optJSONObject(i) ?: continue
                if (answer.optInt("type") != 16) continue
                records.add(unquoteTxtData(answer.optString("data")))
            }
            records
        } catch (e: Exception) {
            null
        }
    }

    /**
     * DoH providers differ: Cloudflare wraps TXT data in literal quotes
     * (`"\"v=croc1;...\""`), Google does not. Concatenate one or more quoted
     * character-strings.
     */
    internal fun unquoteTxtData(data: String): String {
        val text = data.trim()
        if (!text.startsWith("\"")) return text
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            if (text[i] != '"') {
                out.append(text.substring(i))
                break
            }
            i++
            while (i < text.length && text[i] != '"') {
                if (text[i] == '\\' && i + 1 < text.length) {
                    i++
                    when (val escaped = text[i]) {
                        'n' -> out.append('\n')
                        't' -> out.append('\t')
                        'r' -> out.append('\r')
                        else -> out.append(escaped)
                    }
                } else {
                    out.append(text[i])
                }
                i++
            }
            if (i < text.length && text[i] == '"') i++
        }
        return out.toString()
    }
}

/** Minimal DNS TXT query/response codec (RFC 1035) for system resolvers. */
internal object DnsTxtCodec {
    private const val TYPE_TXT = 16
    private const val CLASS_IN = 1

    fun buildQuery(id: Int, name: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((id ushr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0x01) // RD
        out.write(0x00)
        out.write(0x00); out.write(0x01) // QDCOUNT = 1
        repeat(6) { out.write(0) }
        for (label in name.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.size in 1..63) { "invalid DNS label" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write(0); out.write(TYPE_TXT)
        out.write(0); out.write(CLASS_IN)
        return out.toByteArray()
    }

    fun parseResponse(packet: ByteArray, expectedId: Int): List<String>? {
        if (packet.size < 12) return null
        val id = u16(packet, 0)
        if (id != expectedId) return null
        val flags = u16(packet, 2)
        if ((flags and 0x8000) == 0) return null // not a response
        if ((flags and 0x0200) != 0) return null // truncated, retry elsewhere
        if ((flags and 0x000F) != 0) return null // non-zero RCODE
        val qdCount = u16(packet, 4)
        val anCount = u16(packet, 6)
        var offset = 12
        fun skipName(start: Int): Int {
            var pos = start
            var guard = 0
            while (pos < packet.size && guard++ < 128) {
                val len = packet[pos].toInt() and 0xFF
                if (len == 0) return pos + 1
                if ((len and 0xC0) == 0xC0) return if (pos + 2 <= packet.size) pos + 2 else -1
                if ((len and 0xC0) != 0) return -1
                pos += 1 + len
                if (pos > packet.size) return -1
            }
            return -1
        }
        repeat(qdCount) {
            offset = skipName(offset)
            if (offset < 0 || offset + 4 > packet.size) return null
            offset += 4
        }
        val records = mutableListOf<String>()
        repeat(anCount) {
            offset = skipName(offset)
            if (offset < 0 || offset + 10 > packet.size) return null
            val type = u16(packet, offset)
            val cls = u16(packet, offset + 2)
            val rdLength = u16(packet, offset + 8)
            offset += 10
            if (rdLength < 0 || offset + rdLength > packet.size) return null
            if (type == TYPE_TXT && cls == CLASS_IN) {
                var cursor = offset
                val end = offset + rdLength
                val text = StringBuilder()
                while (cursor < end) {
                    val len = packet[cursor].toInt() and 0xFF
                    cursor++
                    if (cursor + len > end) return null
                    text.append(String(packet, cursor, len, Charsets.UTF_8))
                    cursor += len
                }
                records.add(text.toString())
            }
            offset += rdLength
        }
        return records
    }

    private fun u16(packet: ByteArray, offset: Int): Int =
        ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)
}
