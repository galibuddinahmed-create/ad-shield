package com.gahmed.adshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import com.gahmed.adshield.core.VpnConfig
import com.gahmed.adshield.core.VpnEndpoint
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Fetches and caches RiseupVPN's open-source gateways, CA certificate, and ephemeral client cert. */
class Riseup(private val context: Context) {
    class Prepared(val location: String, val configJson: String)
    class Candidate(val ip: String, val endpoints: List<VpnEndpoint>)
    class CandidateSet(
        val location: String,
        val caCertPem: String,
        val clientCertPem: String,
        val clientKeyPem: String,
        val candidates: List<Candidate>,
    )

    private class Gateway(val ip: String, val udpPorts: List<Int>, val hasTcp1194: Boolean)

    private val dir = File(context.filesDir, "vpn").apply { mkdirs() }
    private val caFile = File(dir, "ca.crt")
    private val certFile = File(dir, "client.pem")
    private val gatewaysFile = File(dir, "gateways.json")

    fun cachedLocations(): List<String> {
        if (!gatewaysFile.exists()) return DEFAULT_LOCATIONS
        return runCatching {
            parseGateways(gatewaysFile.readText()).keys.sorted()
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: DEFAULT_LOCATIONS
    }

    fun prepareConfig(location: String, blockAds: Boolean): Prepared {
        val set = prepareCandidates(location)
        val endpoints = set.candidates.flatMap { it.endpoints }
        val json = VpnConfig.buildRiseupConfig(endpoints, set.caCertPem, set.clientCertPem, set.clientKeyPem, blockAds)
        return Prepared(set.location, json)
    }

    fun prepareCandidates(location: String): CandidateSet {
        val ca = ensureFile(caFile, CA_URL, maxAgeMs = 30 * DAY_MS).trim()
        val certBundle = ensureFile(certFile, CERT_URL, maxAgeMs = 12 * DAY_MS)
        val gatewaysJson = ensureFile(gatewaysFile, GATEWAYS_URL, maxAgeMs = DAY_MS)

        val (keyPem, certPem) = VpnConfig.splitPem(certBundle)
            ?: throw IllegalStateException("Invalid Riseup client certificate")
        val byLocation = parseGateways(gatewaysJson)
        val chosenLocation = when {
            location in byLocation -> location
            "Amsterdam" in byLocation -> "Amsterdam"
            else -> byLocation.keys.firstOrNull() ?: throw IllegalStateException("No Riseup gateways found")
        }
        val gateways = byLocation[chosenLocation]
            ?: throw IllegalStateException("No endpoints for $chosenLocation")
        val healthy = gateways.filterNot { isBad(it.ip) }
        val bad = gateways.filter { isBad(it.ip) }
        val ordered = sortFastest(healthy) + bad
        val candidates = ordered.map { gw ->
            val eps = buildList {
                for (p in gw.udpPorts) add(VpnEndpoint(gw.ip, p, "udp"))
                if (gw.hasTcp1194) add(VpnEndpoint(gw.ip, 1194, "tcp"))
            }
            Candidate(gw.ip, eps)
        }
        return CandidateSet(chosenLocation, ca, certPem, keyPem, candidates)
    }

    private fun sortFastest(gateways: List<Gateway>): List<Gateway> {
        if (gateways.size <= 1) return gateways
        val net = NetworkWatch.realNetwork(context.systemService<ConnectivityManager>())
        val rtts = ConcurrentHashMap<String, Long>()
        val latch = CountDownLatch(gateways.size)
        val pool = Executors.newFixedThreadPool(gateways.size.coerceAtMost(8))
        try {
            for (gw in gateways) {
                val port = gw.udpPorts.firstOrNull()
                if (port == null) {
                    rtts[gw.ip] = Long.MAX_VALUE - 1
                    latch.countDown()
                    continue
                }
                pool.execute {
                    try {
                        rtts[gw.ip] = probeUdp(net, gw.ip, port)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await(1500, TimeUnit.MILLISECONDS)
        } finally {
            pool.shutdownNow()
        }
        return gateways.sortedBy { rtts[it.ip] ?: Long.MAX_VALUE }
    }

    private fun probeUdp(network: Network?, ip: String, port: Int): Long {
        return try {
            DatagramSocket().use { socket ->
                network?.bindSocket(socket)
                socket.soTimeout = 1200
                val pkt = ByteArray(14)
                pkt[0] = 0x38 // OpenVPN P_CONTROL_HARD_RESET_CLIENT_V2
                val rnd = ByteArray(8)
                RANDOM.nextBytes(rnd)
                rnd.copyInto(pkt, 1)
                val start = SystemClock.elapsedRealtime()
                socket.connect(InetAddress.getByName(ip), port)
                socket.send(DatagramPacket(pkt, pkt.size))
                val reply = DatagramPacket(ByteArray(64), 64)
                socket.receive(reply)
                if (reply.length > 0 && (reply.data[0].toInt() and 0xFF) == 0x40) {
                    SystemClock.elapsedRealtime() - start
                } else {
                    Long.MAX_VALUE
                }
            }
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
    }

    private fun ensureFile(file: File, url: String, maxAgeMs: Long): String {
        val fresh = file.exists() && (System.currentTimeMillis() - file.lastModified()) in 0..maxAgeMs && file.length() > 32
        if (fresh) return file.readText()
        return try {
            val text = download(url)
            val tmp = File(dir, "${file.name}.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) file.writeText(text)
            text
        } catch (e: Exception) {
            if (file.exists() && file.length() > 32) file.readText() else throw e
        }
    }

    private fun download(url: String): String {
        val connectivity = context.systemService<ConnectivityManager>()
        val net = NetworkWatch.realNetwork(connectivity)
        val connection = (net?.openConnection(URL(url)) ?: URL(url).openConnection()) as HttpURLConnection
        return try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "AdShield/1.0")
            if (connection.responseCode != 200) {
                throw IllegalStateException("HTTP ${connection.responseCode} from $url")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseGateways(raw: String): Map<String, List<Gateway>> {
        val root = JSONObject(raw)
        val gateways = root.getJSONArray("gateways")
        val grouped = LinkedHashMap<String, MutableList<Gateway>>()
        for (i in 0 until gateways.length()) {
            val gw = gateways.getJSONObject(i)
            val ip = gw.optString("ip_address").takeIf { it.isNotBlank() } ?: continue
            val loc = gw.optString("location").takeIf { it.isNotBlank() } ?: "Other"
            val transports = gw.optJSONObject("capabilities")?.optJSONArray("transport") ?: continue
            val udpPorts = ArrayList<Int>()
            var hasTcp1194 = false
            for (j in 0 until transports.length()) {
                val tr = transports.getJSONObject(j)
                if (tr.optString("type") != "openvpn") continue
                val protocols = tr.optJSONArray("protocols") ?: continue
                val ports = tr.optJSONArray("ports") ?: continue
                val protoSet = (0 until protocols.length()).map { protocols.getString(it).lowercase() }.toSet()
                val portList = (0 until ports.length()).mapNotNull { ports.getString(it).toIntOrNull() }
                if ("udp" in protoSet) {
                    for (p in listOf(1194, 80, 53)) {
                        if (p in portList && p !in udpPorts) udpPorts += p
                    }
                }
                if ("tcp" in protoSet && 1194 in portList) hasTcp1194 = true
            }
            if (udpPorts.isNotEmpty() || hasTcp1194) {
                grouped.getOrPut(loc) { ArrayList() } += Gateway(ip, udpPorts, hasTcp1194)
            }
        }
        return grouped.filterValues { it.isNotEmpty() }
    }

    companion object {
        val DEFAULT_LOCATIONS = listOf("Amsterdam", "Paris", "Montreal", "Miami")
        private val RANDOM = SecureRandom()
        private val badUntil = ConcurrentHashMap<String, Long>()
        private const val BAD_HOLD_MS = 30 * 60_000L
        private const val DAY_MS = 86_400_000L
        private const val CA_URL = "https://black.riseup.net/ca.crt"
        private const val CERT_URL = "https://api.black.riseup.net/3/cert"
        private const val GATEWAYS_URL = "https://api.black.riseup.net/3/config/eip-service.json"

        fun markBad(ip: String) {
            badUntil[ip] = SystemClock.elapsedRealtime() + BAD_HOLD_MS
        }

        private fun isBad(ip: String): Boolean {
            val until = badUntil[ip] ?: return false
            if (SystemClock.elapsedRealtime() < until) return true
            badUntil.remove(ip)
            return false
        }
    }
}
