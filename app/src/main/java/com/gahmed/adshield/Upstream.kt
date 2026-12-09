package com.gahmed.adshield

import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.gahmed.adshield.core.Dns
import com.gahmed.adshield.core.Question
import com.gahmed.adshield.core.put16
import com.gahmed.adshield.core.u16
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** The real network underneath the blocker. */
class Underlying(val network: Network, val servers: List<InetAddress>, val validated: Boolean, val privateDns: String?)

/**
 * Where allowed lookups go. This app is excluded from its own VPN, so nothing here loops back.
 *
 * Encrypted servers are addressed by IP so there is nothing to look up first. DNS-over-TLS (port
 * 853) reuses persistent TLS sockets for speed; DNS-over-HTTPS (HTTP/1.1) backs it up when port
 * 853 is filtered. The network's own DNS is the last resort unless strict mode is chosen.
 */
class Upstream(private val store: Store) {
    private class DohServer(address: String) {
        val url = URL("https://$address/dns-query")
        val failures = AtomicInteger()

        @Volatile
        var restUntil = 0L
    }

    private class PooledSocket(
        val socket: SSLSocket,
        val input: DataInputStream,
        val output: DataOutputStream,
        var lastUsed: Long,
    ) {
        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    private class DotServer(val ip: String, val sni: String) {
        val address: InetAddress = InetAddress.getByName(ip)
        val failures = AtomicInteger()
        val pool = ArrayDeque<PooledSocket>()

        @Volatile
        var restUntil = 0L

        fun borrow(now: Long): PooledSocket? {
            synchronized(pool) {
                while (pool.isNotEmpty()) {
                    val item = pool.removeFirst()
                    if (now - item.lastUsed <= DOT_IDLE_MS && !item.socket.isClosed && item.socket.isConnected) {
                        return item
                    }
                    item.closeQuietly()
                }
            }
            return null
        }

        fun giveBack(item: PooledSocket, now: Long) {
            item.lastUsed = now
            synchronized(pool) {
                if (pool.size < DOT_POOL_LIMIT && !item.socket.isClosed) {
                    pool.addFirst(item)
                } else {
                    item.closeQuietly()
                }
            }
        }

        fun drain() {
            synchronized(pool) {
                while (pool.isNotEmpty()) pool.removeFirst().closeQuietly()
            }
        }
    }

    private val dotServers = listOf(
        DotServer("8.8.8.8", "dns.google"),
        DotServer("8.8.4.4", "dns.google"),
        DotServer("9.9.9.9", "dns.quad9.net"),
    )

    private val dohServers = listOf(DohServer("8.8.8.8"), DohServer("8.8.4.4"), DohServer("94.140.14.140"))

    @Volatile
    var underlying: Underlying? = null

    @Volatile
    var lastRoute = "none yet"
        private set

    /** The newest failure, for the report. Holds server addresses, never a looked-up name. */
    @Volatile
    var lastProblem = "none"
        private set

    @Volatile
    private var loggedAt = 0L

    private fun problem(text: String) {
        lastProblem = text
        val now = SystemClock.elapsedRealtime()
        if (now - loggedAt < 1000) return
        loggedAt = now
        Log.w(TAG, "upstream: $text")
    }

    fun networkChanged() {
        for (server in dotServers) {
            server.failures.set(0)
            server.restUntil = 0
            server.drain()
        }
        for (server in dohServers) {
            server.failures.set(0)
            server.restUntil = 0
        }
    }

    fun forward(query: ByteArray, q: Question): ByteArray? {
        val net = underlying
        if (net == null) {
            problem("no network")
            return null
        }
        // Router and hotel names only exist on the local network, as does a Wi-Fi login page.
        if (store.lookupMode == LookupMode.NETWORK || !net.validated || isLocal(q.name)) {
            return viaNetwork(net, query, q) ?: if (isLocal(q.name)) null else encrypted(net, query, q, evenResting = true)
        }
        if (store.lookupMode == LookupMode.ENCRYPTED_ONLY) {
            return encrypted(net, query, q) ?: encrypted(net, query, q, evenResting = true)
        }
        return encrypted(net, query, q)
            ?: viaNetwork(net, query, q)
            // Better to try a server that failed a moment ago than to give no answer at all.
            ?: encrypted(net, query, q, evenResting = true)
    }

    private fun isLocal(name: String) = '.' !in name || LOCAL.any { name.endsWith(it) }

    private fun encrypted(net: Underlying, query: ByteArray, q: Question, evenResting: Boolean = false): ByteArray? {
        val totalDeadline = SystemClock.elapsedRealtime() + 3500
        if (store.useDot) {
            val dotDeadline = minOf(totalDeadline, SystemClock.elapsedRealtime() + 2000)
            for (server in dotServers) {
                val now = SystemClock.elapsedRealtime()
                if (now >= dotDeadline) break
                if (!evenResting && now < server.restUntil) continue
                val reply = queryDot(net.network, server, query, q)
                    ?.takeIf { Dns.answers(it, query, q) && Dns.code(it) != REFUSED }
                if (reply != null) {
                    server.failures.set(0)
                    server.restUntil = 0
                    lastRoute = "DoT (${server.ip})"
                    return reply
                }
                if (server.failures.incrementAndGet() >= 2) server.restUntil = SystemClock.elapsedRealtime() + 20_000
            }
        }
        for (server in dohServers) {
            val now = SystemClock.elapsedRealtime()
            if (now >= totalDeadline) break
            if (!evenResting && now < server.restUntil) continue
            val reply = runCatching { post(net.network, server.url, query) }
                .onFailure { problem("${server.url.host}: $it") }
                .getOrNull()
                ?.takeIf { Dns.answers(it, query, q) && Dns.code(it) != REFUSED }
            if (reply != null) {
                server.failures.set(0)
                server.restUntil = 0
                lastRoute = "DoH (${server.url.host})"
                return reply
            }
            if (server.failures.incrementAndGet() >= 2) server.restUntil = SystemClock.elapsedRealtime() + 20_000
        }
        return null
    }

    private fun queryDot(network: Network, server: DotServer, query: ByteArray, q: Question): ByteArray? {
        val now = SystemClock.elapsedRealtime()
        server.borrow(now)?.let { pooled ->
            val reused = runCatching { exchangeDot(pooled, query, q) }.getOrNull()
            if (reused != null) {
                server.giveBack(pooled, SystemClock.elapsedRealtime())
                return reused
            }
            pooled.closeQuietly()
        }
        var fresh: PooledSocket? = null
        return try {
            fresh = openDot(network, server)
            val reply = exchangeDot(fresh, query, q)
            if (reply != null) {
                server.giveBack(fresh, SystemClock.elapsedRealtime())
                fresh = null
            }
            reply
        } catch (e: Exception) {
            problem("DoT ${server.ip}: $e")
            null
        } finally {
            fresh?.closeQuietly()
        }
    }

    private fun openDot(network: Network, server: DotServer): PooledSocket {
        val raw = network.socketFactory.createSocket()
        try {
            raw.connect(InetSocketAddress(server.address, 853), 900)
            raw.soTimeout = 1100
            raw.tcpNoDelay = true
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, server.sni, 853, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()
            return PooledSocket(
                ssl,
                DataInputStream(BufferedInputStream(ssl.inputStream)),
                DataOutputStream(ssl.outputStream),
                SystemClock.elapsedRealtime(),
            )
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun exchangeDot(conn: PooledSocket, query: ByteArray, q: Question): ByteArray? {
        val body = query.copyOf()
        val id = ThreadLocalRandom.current().nextInt(65_536)
        put16(body, 0, id)
        conn.output.writeShort(body.size)
        conn.output.write(body)
        conn.output.flush()
        val len = conn.input.readUnsignedShort()
        if (len !in 12..65_535) return null
        val reply = ByteArray(len)
        conn.input.readFully(reply)
        return reply.takeIf { u16(it, 0) == id && Dns.answers(it, query, q) }
    }

    private fun post(network: Network, url: URL, query: ByteArray): ByteArray? {
        val body = query.copyOf()
        put16(body, 0, 0)
        val connection = network.openConnection(url) as HttpsURLConnection
        try {
            connection.connectTimeout = 1000
            connection.readTimeout = 1200
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", MESSAGE)
            connection.setRequestProperty("Accept", MESSAGE)
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) {
                problem("${url.host}: HTTP ${connection.responseCode}")
                connection.errorStream?.close()
                return null
            }
            // Closing rather than disconnecting keeps the connection for the next lookup.
            return connection.inputStream.use { it.readBytes() }.takeIf { it.size in 12..65_535 }
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    private fun viaNetwork(net: Underlying, query: ByteArray, q: Question): ByteArray? {
        for (address in net.servers.take(3)) {
            try {
                DatagramSocket().use { socket ->
                    net.network.bindSocket(socket)
                    socket.soTimeout = 1500
                    val body = query.copyOf()
                    val id = ThreadLocalRandom.current().nextInt(65_536)
                    put16(body, 0, id)
                    socket.connect(address, 53)
                    socket.send(DatagramPacket(body, body.size))
                    val packet = DatagramPacket(ByteArray(4096), 4096)
                    socket.receive(packet)
                    val reply = packet.data.copyOf(packet.length)
                    if (reply.size >= 12 && u16(reply, 0) == id && Dns.answers(reply, query, q)) {
                        lastRoute = "network DNS"
                        return reply
                    }
                }
            } catch (e: Exception) {
                problem("network DNS $address: $e")
            }
        }
        return null
    }

    private companion object {
        const val MESSAGE = "application/dns-message"
        const val REFUSED = 5
        const val DOT_POOL_LIMIT = 4
        const val DOT_IDLE_MS = 25_000L
        val LOCAL = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".in-addr.arpa", ".ip6.arpa")
    }
}
