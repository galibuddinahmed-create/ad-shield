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

/**
 * Follows the real network under the blocker, and spots other apps' VPNs.
 *
 * registerDefaultNetworkCallback can't be trusted for the real network: Android reports a VPN to the
 * app that made it, even though that app is outside it. Lookups then go into our own tunnel and fail.
 * So callbacks here are only a nudge, and [realNetwork] picks a network that is not a VPN.
 */
class NetworkWatch(context: Context, private val handler: Handler, private val changed: () -> Unit) {
    private val connectivity = context.systemService<ConnectivityManager>()
    private val upstream = context.app.upstream
    private val resolver = context.app.resolver

    private val refreshSoon = Runnable {
        refresh()
        changed()
    }

    private fun nudge() {
        // Reading the state inside a callback can race, so read it a moment later, once per flurry.
        handler.removeCallbacks(refreshSoon)
        handler.postDelayed(refreshSoon, 200)
    }

    private inner class Nudge : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = nudge()
        override fun onLost(network: Network) = nudge()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = nudge()

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // This fires with every change in signal strength, so only act on what matters.
            val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (lastValidated.put(network, validated) != validated) nudge()
        }

        private val lastValidated = HashMap<Network, Boolean>()
    }

    private val callbacks = listOf(Nudge(), Nudge(), Nudge())

    fun start() {
        refresh()
        connectivity.registerDefaultNetworkCallback(callbacks[0], handler)
        val real = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        connectivity.registerNetworkCallback(real.build(), callbacks[1], handler)
        val vpns = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        // Otherwise a VPN that leaves this app out (split tunnelling) is invisible to the callback.
        if (Build.VERSION.SDK_INT >= 31) vpns.setIncludeOtherUidNetworks(true)
        connectivity.registerNetworkCallback(vpns.build(), callbacks[2], handler)
    }

    fun stop() {
        handler.removeCallbacks(refreshSoon)
        for (callback in callbacks) runCatching { connectivity.unregisterNetworkCallback(callback) }
    }

    fun refresh() {
        val network = realNetwork(connectivity)
        val links = network?.let { connectivity.getLinkProperties(it) }
        val before = upstream.underlying
        upstream.underlying = if (network == null || links == null) {
            null
        } else {
            val validated = connectivity.getNetworkCapabilities(network)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val servers = links.dnsServers.filter { it.hostAddress != TUNNEL_DNS }
            // Keeping the same Network object keeps its pool of open connections.
            val same = before?.network?.takeIf { it == network } ?: network
            Underlying(same, servers, validated, links.privateDnsServerName)
        }
        if (before?.network != network) {
            upstream.networkChanged()
            resolver.clear()
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun realNetwork(connectivity: ConnectivityManager): Network? {
            fun real(network: Network): NetworkCapabilities? = connectivity.getNetworkCapabilities(network)?.takeIf {
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            }

            val active = connectivity.activeNetwork
            if (active != null && real(active) != null) return active
            return connectivity.allNetworks.mapNotNull { network -> real(network)?.let { network to it } }
                .maxByOrNull { (_, capabilities) ->
                    var score = 0
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) score += 2
                    if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) score += 1
                    score
                }?.first
        }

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
