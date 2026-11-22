package com.gahmed.adshield

import android.net.Network
import android.os.SystemClock
import android.util.Log
import com.gahmed.adshield.core.Dns
import com.gahmed.adshield.core.Question
import com.gahmed.adshield.core.put16
import com.gahmed.adshield.core.u16
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection

/** The real network underneath the blocker. */
class Underlying(val network: Network, val servers: List<InetAddress>, val validated: Boolean, val privateDns: String?)

/**
 * Where allowed lookups go. This app is excluded from its own VPN, so nothing here loops back.
 *
 * Encrypted servers are addressed by IP so there is nothing to look up first. Only servers that work
 * over HTTP/1.1 (all HttpsURLConnection speaks) and through the owner's ISP are used: Quad9 wants
 * HTTP/2, and that ISP intercepts 1.1.1.1. The network's own DNS is always the last resort, so no
 * company's limit can stop lookups.
 */
class Upstream(private val store: Store) {
    private class Server(address: String) {
        val url = URL("https://$address/dns-query")
        val failures = AtomicInteger()

        @Volatile
        var restUntil = 0L
    }

    private val servers = listOf(Server("8.8.8.8"), Server("8.8.4.4"), Server("94.140.14.140"))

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
        for (server in servers) {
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
        val local = store.lookupMode == LookupMode.NETWORK || !net.validated || isLocal(q.name)
        return if (local) {
            viaNetwork(net, query, q) ?: if (isLocal(q.name)) null else encrypted(net, query, q, evenResting = true)
        } else {
            encrypted(net, query, q)
                ?: viaNetwork(net, query, q)
                // Better to try a server that failed a moment ago than to give no answer at all.
                ?: encrypted(net, query, q, evenResting = true)
        }
    }

    private fun isLocal(name: String) = '.' !in name || LOCAL.any { name.endsWith(it) }

    private fun encrypted(net: Underlying, query: ByteArray, q: Question, evenResting: Boolean = false): ByteArray? {
        val deadline = SystemClock.elapsedRealtime() + 2500
        for (server in servers) {
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline) break
            if (!evenResting && now < server.restUntil) continue
            val reply = runCatching { post(net.network, server.url, query) }
                .onFailure { problem("${server.url.host}: $it") }
                .getOrNull()
                ?.takeIf { Dns.answers(it, query, q) && Dns.code(it) != REFUSED }
            if (reply != null) {
                server.failures.set(0)
                server.restUntil = 0
                lastRoute = "encrypted (${server.url.host})"
                return reply
            }
            if (server.failures.incrementAndGet() >= 2) server.restUntil = SystemClock.elapsedRealtime() + 20_000
        }
        return null
    }

    private fun post(network: Network, url: URL, query: ByteArray): ByteArray? {
        val body = query.copyOf()
        put16(body, 0, 0)
        val connection = network.openConnection(url) as HttpsURLConnection
        connection.connectTimeout = 1300
        connection.readTimeout = 1500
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
        val LOCAL = listOf(".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa", ".in-addr.arpa", ".ip6.arpa")
    }
}
