package com.scopen86.crocandroid

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Fetches the public croc relay directory on Android.
 *
 * Queries the active network's DNS servers over UDP and two DNS-over-HTTPS
 * resolvers in parallel, taking the first valid TXT answer. Successful
 * answers are cached for a short while and reused (even if stale) when every
 * lookup fails, because falling back to the old four-relay list while croc
 * web uses the current directory sends peers to different relays.
 */
class RelayDirectoryLoader(
    context: Context,
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
) {
    private val appContext = context.applicationContext

    fun load(nowMs: Long = System.currentTimeMillis()): PublicRelayDirectory.Snapshot {
        val cached = readCache()
        if (cached != null && nowMs >= cached.fetchedAtMs && nowMs - cached.fetchedAtMs <= CACHE_TTL_MS) {
            return cached.copy(source = "cache")
        }
        val addresses = lookupAddresses()
        if (addresses != null) {
            writeCache(addresses, nowMs)
            return PublicRelayDirectory.Snapshot(addresses, nowMs, "dns")
        }
        if (cached != null) {
            return cached.copy(source = "cache-stale")
        }
        return PublicRelayDirectory.Snapshot(PublicRelayDirectory.FALLBACK, 0L, "fallback")
    }

    private fun lookupAddresses(): List<String>? {
        val tasks = mutableListOf<Callable<List<String>?>>()
        for (server in systemDnsServers()) {
            tasks.add(Callable { queryUdp(server, PublicRelayDirectory.DIRECTORY_NAME) })
        }
        for (url in DOH_URLS) {
            tasks.add(Callable { queryDoh(url) })
        }
        if (tasks.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(tasks.size) { runnable ->
            Thread(runnable, "croc-relay-dns").apply { isDaemon = true }
        }
        val completion = ExecutorCompletionService<List<String>?>(pool)
        try {
            tasks.forEach { completion.submit(it) }
            val deadline = System.currentTimeMillis() + LOOKUP_BUDGET_MS
            repeat(tasks.size) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                val future = completion.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
                val records = try {
                    future.get()
                } catch (e: Exception) {
                    null
                } ?: return@repeat
                val parsed = PublicRelayDirectory.parseDirectory(records)
                if (parsed != null) return parsed
            }
            return null
        } finally {
            pool.shutdownNow()
        }
    }

    private fun systemDnsServers(): List<InetAddress> {
        return try {
            val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val network = manager.activeNetwork ?: return emptyList()
            val link = manager.getLinkProperties(network) ?: return emptyList()
            link.dnsServers.distinct()
        } catch (e: Exception) {
            Log.d(TAG, "could not read system DNS servers: ${e.message}")
            emptyList()
        }
    }

    private fun queryUdp(server: InetAddress, name: String): List<String>? {
        val id = random.nextInt(0x10000)
        val query = DnsTxtCodec.buildQuery(id, name)
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            socket.soTimeout = UDP_TIMEOUT_MS
            socket.connect(server, 53)
            socket.send(DatagramPacket(query, query.size))
            val buffer = ByteArray(4096)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)
            DnsTxtCodec.parseResponse(buffer.copyOf(response.length), id)
        } catch (e: Exception) {
            Log.d(TAG, "UDP DNS TXT lookup via $server failed: ${e.message}")
            null
        } finally {
            socket?.close()
        }
    }

    private fun queryDoh(url: String): List<String>? {
        var connection: HttpURLConnection? = null
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = DOH_TIMEOUT_MS
                readTimeout = DOH_TIMEOUT_MS
                setRequestProperty("Accept", "application/dns-json")
                setRequestProperty("User-Agent", "croc-android")
            }
            connection = conn
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            PublicRelayDirectory.parseDohResponse(body)
        } catch (e: Exception) {
            Log.d(TAG, "DoH TXT lookup via $url failed: ${e.message}")
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readCache(): PublicRelayDirectory.Snapshot? {
        return try {
            val raw = prefs.getString(KEY_ADDRESSES, null) ?: return null
            val fetchedAt = prefs.getLong(KEY_FETCHED_AT, 0L)
            val addresses = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (fetchedAt <= 0L || !PublicRelayDirectory.validAddresses(addresses)) return null
            PublicRelayDirectory.Snapshot(addresses, fetchedAt, "cache")
        } catch (e: Exception) {
            null
        }
    }

    private fun writeCache(addresses: List<String>, nowMs: Long) {
        try {
            prefs.edit()
                .putString(KEY_ADDRESSES, addresses.joinToString(","))
                .putLong(KEY_FETCHED_AT, nowMs)
                .apply()
        } catch (e: Exception) {
            Log.d(TAG, "could not cache relay directory: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "CrocRelayDirectory"
        private const val PREFS_NAME = "relay_directory"
        private const val KEY_ADDRESSES = "addresses"
        private const val KEY_FETCHED_AT = "fetched_at"
        private const val CACHE_TTL_MS = 60_000L
        private const val LOOKUP_BUDGET_MS = 3_500L
        private const val UDP_TIMEOUT_MS = 1_400
        private const val DOH_TIMEOUT_MS = 2_000
        private val random = SecureRandom()

        private val DOH_URLS = listOf(
            "https://cloudflare-dns.com/dns-query?name=${PublicRelayDirectory.DIRECTORY_NAME}&type=TXT",
            "https://dns.google/resolve?name=${PublicRelayDirectory.DIRECTORY_NAME}&type=TXT",
        )
    }
}
