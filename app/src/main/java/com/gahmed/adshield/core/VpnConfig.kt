package com.gahmed.adshield.core

data class VpnEndpoint(val ip: String, val port: Int, val network: String)

/** Pure-Kotlin sing-box config builder for RiseupVPN (OpenVPN + optional local DNS ad block). */
object VpnConfig {
    const val LOCAL_DNS_PORT = 15353
    const val TUN_CIDR = "10.111.222.1/30"

    fun splitPem(bundle: String): Pair<String, String>? {
        val normalized = bundle.replace("\r\n", "\n")
        val keyMatch = KEY_REGEX.find(normalized) ?: return null
        val certMatch = CERT_REGEX.find(normalized) ?: return null
        return keyMatch.value.trim() to certMatch.value.trim()
    }

    fun buildRiseupConfig(
        endpoints: List<VpnEndpoint>,
        caCertPem: String,
        clientCertPem: String,
        clientKeyPem: String,
        blockAds: Boolean,
    ): String {
        require(endpoints.isNotEmpty()) { "At least one VPN endpoint is required" }

        val serversJson = endpoints.joinToString(",\n        ") { ep ->
            """{"server": ${q(ep.ip)}, "server_port": ${ep.port}, "network": ${q(ep.network)}}"""
        }

        val dnsSection = if (blockAds) {
            """
            |  "dns": {
            |    "servers": [
            |      {"type": "local", "tag": "adshield-dns"}
            |    ],
            |    "final": "adshield-dns"
            |  },
            """.trimMargin()
        } else {
            """
            |  "dns": {
            |    "servers": [
            |      {"type": "udp", "tag": "vpn-dns", "server": "8.8.8.8", "server_port": 53, "detour": "riseup-ovpn"}
            |    ],
            |    "final": "vpn-dns"
            |  },
            """.trimMargin()
        }

        val directDnsInbound = if (blockAds) {
            """
            |    ,
            |    {
            |      "type": "direct",
            |      "tag": "vpn-dns-in",
            |      "listen": "127.0.0.1",
            |      "listen_port": $LOCAL_DNS_PORT,
            |      "network": "udp",
            |      "override_address": "8.8.8.8",
            |      "override_port": 53
            |    }
            """.trimMargin()
        } else {
            ""
        }

        val dnsRouteRule = if (blockAds) {
            """,
            |      {"inbound": ["vpn-dns-in"], "outbound": "riseup-ovpn"}"""
        } else {
            ""
        }

        return """
        |{
        |  "log": {
        |    "level": "error"
        |  },
        |$dnsSection
        |  "inbounds": [
        |    {
        |      "type": "tun",
        |      "tag": "tun-in",
        |      "address": ["$TUN_CIDR"],
        |      "mtu": 1400,
        |      "auto_route": true,
        |      "strict_route": false,
        |      "stack": "gvisor",
        |      "dns_mode": "hijack"
        |    }$directDnsInbound
        |  ],
        |  "endpoints": [
        |    {
        |      "type": "openvpn-client",
        |      "tag": "riseup-ovpn",
        |      "mode": "tls",
        |      "servers": [
        |        $serversJson
        |      ],
        |      "remote_random": true,
        |      "cipher": "AES-256-GCM",
        |      "data_ciphers": ["AES-256-GCM"],
        |      "auth": "SHA512",
        |      "route_no_pull": true,
        |      "redirect_gateway": false,
        |      "tls": {
        |        "version_min": "1.2",
        |        "certificate": [${q(caCertPem)}],
        |        "client_certificate": [${q(clientCertPem)}],
        |        "client_key": [${q(clientKeyPem)}],
        |        "remote_certificate_tls": "server"
        |      }
        |    }
        |  ],
        |  "outbounds": [
        |    {"type": "direct", "tag": "direct"}
        |  ],
        |  "route": {
        |    "rules": [
        |      {"protocol": "dns", "action": "hijack-dns"}$dnsRouteRule
        |    ],
        |    "final": "riseup-ovpn",
        |    "auto_detect_interface": false
        |  }
        |}
        """.trimMargin()
    }

    private fun q(value: String): String {
        val sb = StringBuilder(value.length + 16)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private val KEY_REGEX = Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]+?-----END [A-Z0-9 ]*PRIVATE KEY-----")
    private val CERT_REGEX = Regex("-----BEGIN CERTIFICATE-----[\\s\\S]+?-----END CERTIFICATE-----")
}
