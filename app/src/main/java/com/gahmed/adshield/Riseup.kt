package com.gahmed.adshield

import android.content.Context
import android.net.ConnectivityManager
import com.gahmed.adshield.core.VpnConfig
import com.gahmed.adshield.core.VpnEndpoint
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Fetches and caches RiseupVPN's open-source gateways, CA certificate, and ephemeral client cert. */
class Riseup(private val context: Context) {
    class Prepared(val location: String, val configJson: String)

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
        val ca = ensureFile(caFile, CA_URL, maxAgeMs = 30 * DAY_MS)
        val certBundle = ensureFile(certFile, CERT_URL, maxAgeMs = 12 * DAY_MS)
        val gatewaysJson = ensureFile(gatewaysFile, GATEWAYS_URL, maxAgeMs = DAY_MS)

        val (keyPem, certPem) = VpnConfig.splitPem(certBundle)
            ?: throw IllegalStateException("Invalid Riseup client certificate")
        val byLocation = parseGateways(gatewaysJson)
        val chosenLocation = when {
            location in byLocation -> location
            "Paris" in byLocation -> "Paris"
            else -> byLocation.keys.firstOrNull() ?: throw IllegalStateException("No Riseup gateways found")
        }
        val endpoints = byLocation[chosenLocation]
            ?: throw IllegalStateException("No endpoints for $chosenLocation")
        val json = VpnConfig.buildRiseupConfig(endpoints, ca.trim(), certPem, keyPem, blockAds)
        return Prepared(chosenLocation, json)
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

    private fun parseGateways(raw: String): Map<String, List<VpnEndpoint>> {
        val root = JSONObject(raw)
        val gateways = root.getJSONArray("gateways")
        val grouped = LinkedHashMap<String, MutableList<VpnEndpoint>>()
        for (i in 0 until gateways.length()) {
            val gw = gateways.getJSONObject(i)
            val ip = gw.optString("ip_address").takeIf { it.isNotBlank() } ?: continue
            val loc = gw.optString("location").takeIf { it.isNotBlank() } ?: "Other"
            val transports = gw.optJSONObject("capabilities")?.optJSONArray("transport") ?: continue
            val list = grouped.getOrPut(loc) { ArrayList() }
            for (j in 0 until transports.length()) {
                val tr = transports.getJSONObject(j)
                if (tr.optString("type") != "openvpn") continue
                val protocols = tr.optJSONArray("protocols") ?: continue
                val ports = tr.optJSONArray("ports") ?: continue
                val protoSet = (0 until protocols.length()).map { protocols.getString(it).lowercase() }.toSet()
                val portList = (0 until ports.length()).mapNotNull { ports.getString(it).toIntOrNull() }
                if ("udp" in protoSet) {
                    for (p in listOf(1194, 80, 53)) {
                        if (p in portList) list += VpnEndpoint(ip, p, "udp")
                    }
                }
                if ("tcp" in protoSet && 1194 in portList) {
                    list += VpnEndpoint(ip, 1194, "tcp")
                }
            }
        }
        return grouped.filterValues { it.isNotEmpty() }
    }

    companion object {
        val DEFAULT_LOCATIONS = listOf("Paris", "Amsterdam", "Montreal", "Miami")
        private const val DAY_MS = 86_400_000L
        private const val CA_URL = "https://black.riseup.net/ca.crt"
        private const val CERT_URL = "https://api.black.riseup.net/3/cert"
        private const val GATEWAYS_URL = "https://api.black.riseup.net/3/config/eip-service.json"
    }
}
