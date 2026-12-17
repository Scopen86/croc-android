package com.scopen86.crocandroid

import android.content.Context
import android.util.Log
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Finds a croc peer on the local network through croc's LAN discovery
 * advertisement.
 *
 * croc peers broadcast their local relay port as `croc<port>` to the
 * peerdiscovery multicast group. The Go receiver only listens for about
 * 200 ms, which is easy to miss, so Force LAN receive listens here first and
 * passes the discovered relay to the Go core as an explicit address.
 */
object LanPeerFinder {
    const val MULTICAST_ADDRESS = "239.255.255.250"
    const val MULTICAST_PORT = 9999
    const val PAYLOAD_PREFIX = "croc"

    /** croc's default relay port when the advertisement has no port. */
    const val DEFAULT_PORT = 9009

    /** Parses a discovery payload into `host:port`, or null if not a croc peer. */
    fun parseAdvertisement(payload: ByteArray, senderHost: String): String? {
        if (senderHost.isBlank()) return null
        val text = String(payload, Charsets.US_ASCII).trim()
        if (!text.startsWith(PAYLOAD_PREFIX)) return null
        val portText = text.removePrefix(PAYLOAD_PREFIX).trim()
        val port = if (portText.isEmpty()) DEFAULT_PORT else portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val host = if (senderHost.contains(':')) "[$senderHost]" else senderHost
        return "$host:$port"
    }

    /**
     * Command a peer that cannot see LAN broadcasts can use to join this
     * device's local relay directly, or null when the address is unknown.
     */
    fun relayHint(host: String?, port: Int = DEFAULT_PORT): String? {
        if (host.isNullOrBlank() || port !in 1..65535) return null
        val address = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        return "croc --ip $address <code>"
    }
}

/** Multicast listener for [LanPeerFinder]; closes its socket on timeout. */
class LanPeerDiscovery(private val context: Context) {

    fun find(timeoutMs: Long): String? {
        val group = InetAddress.getByName(LanPeerFinder.MULTICAST_ADDRESS)
        val socket = try {
            MulticastSocket(LanPeerFinder.MULTICAST_PORT)
        } catch (e: Exception) {
            Log.w(TAG, "could not open discovery socket: ${e.message}")
            return null
        }
        try {
            socket.soTimeout = POLL_MS
            joinGroup(socket, group)
            val buffer = ByteArray(2048)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (e: SocketTimeoutException) {
                    continue
                }
                val host = packet.address?.hostAddress ?: continue
                val peer = LanPeerFinder.parseAdvertisement(
                    packet.data.copyOf(packet.length),
                    host,
                ) ?: continue
                Log.i(TAG, "discovered LAN peer at $peer")
                return peer
            }
            return null
        } catch (e: Exception) {
            Log.w(TAG, "LAN discovery failed: ${e.message}")
            return null
        } finally {
            socket.close()
        }
    }

    private fun joinGroup(socket: MulticastSocket, group: InetAddress) {
        var joined = false
        val target = InetSocketAddress(group, LanPeerFinder.MULTICAST_PORT)
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback || !iface.supportsMulticast()) continue
                try {
                    socket.joinGroup(target, iface)
                    joined = true
                } catch (e: Exception) {
                    Log.d(TAG, "could not join multicast on ${iface.name}: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "interface enumeration failed: ${e.message}")
        }
        if (!joined) {
            @Suppress("DEPRECATION")
            socket.joinGroup(group)
        }
    }

    private companion object {
        const val TAG = "CrocLanPeer"
        const val POLL_MS = 250
    }
}
