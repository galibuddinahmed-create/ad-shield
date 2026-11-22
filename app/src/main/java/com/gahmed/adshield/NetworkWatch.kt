package com.gahmed.adshield

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler

const val TUNNEL_ADDRESS = "10.111.222.1"
const val TUNNEL_DNS = "10.111.222.2"

/** Follows the network under the blocker, and spots other apps' VPNs. */
class NetworkWatch(context: Context, private val handler: Handler, private val changed: () -> Unit) {
    private val connectivity = context.systemService<ConnectivityManager>()
    private val upstream = context.app.upstream
    private val resolver = context.app.resolver

    private var network: Network? = null
    private var links: LinkProperties? = null
    private var capabilities: NetworkCapabilities? = null

    // This app is outside its own VPN, so its default network is the real one.
    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(available: Network) {
            if (available == network) return
            network = available
            links = null
            capabilities = null
            upstream.networkChanged()
            resolver.clear()
        }

        override fun onCapabilitiesChanged(on: Network, now: NetworkCapabilities) {
            if (on != network) return
            capabilities = now
            publish()
        }

        override fun onLinkPropertiesChanged(on: Network, now: LinkProperties) {
            if (on != network) return
            links = now
            publish()
        }

        override fun onLost(lost: Network) {
            if (lost != network) return
            network = null
            upstream.underlying = null
            changed()
        }
    }

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(available: Network) = changed()
        override fun onLinkPropertiesChanged(on: Network, now: LinkProperties) = changed()
        override fun onLost(lost: Network) = changed()
    }

    fun start() {
        connectivity.registerDefaultNetworkCallback(defaultCallback, handler)
        val vpns = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        // Otherwise a VPN that leaves this app out (split tunnelling) is invisible to the callback.
        if (Build.VERSION.SDK_INT >= 31) vpns.setIncludeOtherUidNetworks(true)
        connectivity.registerNetworkCallback(vpns.build(), vpnCallback, handler)
    }

    fun stop() {
        runCatching { connectivity.unregisterNetworkCallback(defaultCallback) }
        runCatching { connectivity.unregisterNetworkCallback(vpnCallback) }
    }

    private fun publish() {
        val network = network ?: return
        val links = links ?: return
        val before = upstream.underlying
        val validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val privateDns = links.privateDnsServerName
        upstream.underlying = Underlying(network, links.dnsServers.toList(), validated, privateDns)
        if (before?.network != network || before.privateDns != privateDns) changed()
    }

    companion object {
        /**
         * allNetworks, unlike a callback, also lists VPNs that exclude this app, on every Android
         * version. Those must count: taking the slot would disconnect them just the same.
         */
        @Suppress("DEPRECATION")
        fun otherVpnActive(context: Context): Boolean {
            val connectivity = context.systemService<ConnectivityManager>()
            return connectivity.allNetworks.any { network ->
                val capabilities = connectivity.getNetworkCapabilities(network) ?: return@any false
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
                val links = connectivity.getLinkProperties(network) ?: return@any false
                links.linkAddresses.none { it.address.hostAddress == TUNNEL_ADDRESS }
            }
        }
    }
}
