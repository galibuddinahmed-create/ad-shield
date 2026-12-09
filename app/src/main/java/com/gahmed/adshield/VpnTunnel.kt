package com.gahmed.adshield

import android.app.PendingIntent
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import com.gahmed.adshield.core.Dns
import com.gahmed.adshield.core.Question
import com.gahmed.adshield.core.Resolver
import com.gahmed.adshield.core.VpnConfig
import com.gahmed.adshield.core.put16
import com.gahmed.adshield.core.u16
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ThreadLocalRandom
import kotlin.concurrent.thread
import io.nekohasekai.libbox.NetworkInterface as LibboxNetworkInterface

/**
 * Runs sing-box (libbox) as an OpenVPN client against RiseupVPN.
 * When [mode] is [Mode.ADBLOCK_VPN], DNS flows through [vpnResolver] -> 127.0.0.1:15353 -> VPN.
 */
class VpnTunnel(
    private val context: Context,
    private val tunnelService: TunnelService,
    private val configureIntent: PendingIntent,
    private val mode: Mode,
    private val location: String,
    private val onConnected: (VpnTunnel) -> Unit,
    private val onFailed: (VpnTunnel, String) -> Unit,
) : PlatformInterface, CommandServerHandler {

    private val app = context.app
    private val connectivity = context.systemService<ConnectivityManager>()
    private val riseup = Riseup(context)

    @Volatile
    private var closed = false
    private var server: CommandServer? = null
    private var tunFd: ParcelFileDescriptor? = null
    private var interfaceListener: InterfaceUpdateListener? = null

    private val vpnResolver = Resolver(
        policy = { app.filters.policy() },
        forward = ::forwardThroughVpn,
        record = { name, blocked, reason ->
            app.stats.record(name, blocked, reason)
            app.filters.updateIfDue()
        },
        clock = { SystemClock.elapsedRealtime() },
    )

    fun start() {
        thread(name = "adshield-vpn") {
            try {
                ensureLibboxSetup(context)
                val set = riseup.prepareCandidates(location)
                if (closed) return@thread
                app.store.vpnLocation = set.location
                val cmd = CommandServer(this, this)
                cmd.start()
                server = cmd

                val blockAds = mode == Mode.ADBLOCK_VPN
                for (candidate in set.candidates.take(4)) {
                    if (closed) return@thread
                    val json = VpnConfig.buildRiseupConfig(
                        candidate.endpoints,
                        set.caCertPem,
                        set.clientCertPem,
                        set.clientKeyPem,
                        blockAds,
                    )
                    val started = runCatching {
                        cmd.startOrReloadService(json, OverrideOptions())
                        true
                    }.onFailure {
                        Log.w(TAG, "VPN node ${candidate.ip} failed: ${it.message}")
                    }.getOrDefault(false)

                    if (started && probeTunnelLive()) {
                        if (!closed) onConnected(this)
                        return@thread
                    }
                    if (!closed) {
                        Log.w(TAG, "VPN node ${candidate.ip} passed no traffic, skipping")
                        Riseup.markBad(candidate.ip)
                    }
                }
                if (!closed) {
                    close()
                    onFailed(this, "No responsive server in ${set.location}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "VPN failed to start", e)
                if (!closed) {
                    close()
                    onFailed(this, e.message?.take(120) ?: e.javaClass.simpleName)
                }
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        val cmd = server
        server = null
        runCatching { cmd?.closeService() }
        runCatching { cmd?.close() }
        runCatching { tunFd?.close() }
        tunFd = null
    }

    fun resetNetwork() {
        if (closed) return
        notifyDefaultInterface()
        runCatching { server?.resetNetwork() }
    }

    private fun probeTunnelLive(): Boolean {
        val query = buildHealthQuery()
        for (attempt in 0 until 5) {
            if (closed) return false
            val id = ThreadLocalRandom.current().nextInt(65_536)
            put16(query, 0, id)
            val ok = try {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 1200
                    socket.connect(InetAddress.getByName("127.0.0.1"), VpnConfig.LOCAL_DNS_PORT)
                    socket.send(DatagramPacket(query, query.size))
                    val reply = DatagramPacket(ByteArray(512), 512)
                    socket.receive(reply)
                    reply.length >= 12 && u16(reply.data, 0) == id
                }
            } catch (_: Exception) {
                false
            }
            if (ok) return true
            if (attempt < 4 && !closed) {
                runCatching { Thread.sleep(600) }
            }
        }
        return false
    }

    private fun buildHealthQuery(): ByteArray {
        val labels = listOf("connectivitycheck", "gstatic", "com")
        val len = 12 + labels.sumOf { 1 + it.length } + 1 + 4
        val out = ByteArray(len)
        put16(out, 2, 0x0100)
        put16(out, 4, 1)
        var i = 12
        for (label in labels) {
            out[i++] = label.length.toByte()
            for (ch in label) out[i++] = ch.code.toByte()
        }
        out[i++] = 0
        put16(out, i, Dns.A)
        put16(out, i + 2, 1)
        return out
    }

    private fun forwardThroughVpn(query: ByteArray, q: Question): ByteArray? {
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 3500
                val body = query.copyOf()
                val id = ThreadLocalRandom.current().nextInt(65_536)
                put16(body, 0, id)
                socket.connect(InetAddress.getByName("127.0.0.1"), VpnConfig.LOCAL_DNS_PORT)
                socket.send(DatagramPacket(body, body.size))
                val packet = DatagramPacket(ByteArray(4096), 4096)
                socket.receive(packet)
                val reply = packet.data.copyOf(packet.length)
                reply.takeIf { it.size >= 12 && u16(it, 0) == id && Dns.answers(it, query, q) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "VPN DNS forward failed: ${e.javaClass.simpleName}")
            null
        }
    }

    // --- PlatformInterface ---

    override fun localDNSTransport(): LocalDNSTransport = object : LocalDNSTransport {
        override fun raw(): Boolean = true

        override fun lookup(ctx: ExchangeContext?, network: String?, domain: String?) {
            ctx?.errorCode(2)
        }

        override fun exchange(ctx: ExchangeContext?, message: ByteArray?) {
            if (ctx == null || message == null) return
            val q = Dns.question(message)
            if (q != null && q.type == Dns.AAAA) {
                ctx.rawSuccess(Dns.reply(message, q, Dns.NOERROR))
                return
            }
            val reply = runCatching { vpnResolver.answer(message) }.getOrNull()
            if (reply != null) {
                ctx.rawSuccess(reply)
            } else {
                ctx.errorCode(2)
            }
        }
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!tunnelService.protect(fd)) {
            error("protect($fd) failed")
        }
    }

    override fun openTun(options: TunOptions): Int {
        runCatching { tunFd?.close() }
        tunFd = null
        val pfd = tunnelService.openVpn(configureIntent, options, app.store.excludedApps)
            ?: error("VpnService.Builder.establish returned null")
        tunFd = pfd
        return pfd.fd
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String?,
        sourcePort: Int,
        destinationAddress: String?,
        destinationPort: Int,
    ): ConnectionOwner = ConnectionOwner().apply { userId = Process.INVALID_UID }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceListener = listener
        notifyDefaultInterface()
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        interfaceListener = null
    }

    private fun notifyDefaultInterface() {
        val listener = interfaceListener ?: return
        val net = NetworkWatch.realNetwork(connectivity) ?: return
        val links = connectivity.getLinkProperties(net) ?: return
        val caps = connectivity.getNetworkCapabilities(net) ?: return
        val name = links.interfaceName ?: return
        val index = runCatching { NetworkInterface.getByName(name)?.index }.getOrNull() ?: -1
        val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        listener.updateDefaultInterface(name, index, metered, false)
    }

    @Suppress("DEPRECATION")
    override fun getInterfaces(): NetworkInterfaceIterator {
        val allSys = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull().orEmpty()
        val list = ArrayList<LibboxNetworkInterface>()
        for (net in connectivity.allNetworks) {
            val caps = connectivity.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val links = connectivity.getLinkProperties(net) ?: continue
            val ifName = links.interfaceName ?: continue
            val sys = allSys.find { it.name == ifName } ?: continue
            val item = LibboxNetworkInterface()
            item.name = ifName
            item.index = sys.index
            item.mtu = runCatching { sys.mtu }.getOrDefault(1500)
            item.type = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            item.dnsServer = Strings(links.dnsServers.mapNotNull { it.hostAddress }.iterator())
            item.gateway = Strings(
                links.routes
                    .filter { it.destination.prefixLength == 0 }
                    .mapNotNull { it.gateway }
                    .filterNot { it.isAnyLocalAddress }
                    .mapNotNull { it.hostAddress }
                    .iterator(),
            )
            item.addresses = Strings(
                sys.interfaceAddresses.map { addr ->
                    val host = if (addr.address is Inet6Address) {
                        Inet6Address.getByAddress(addr.address.address).hostAddress
                    } else {
                        addr.address.hostAddress
                    }
                    "$host/${addr.networkPrefixLength}"
                }.iterator(),
            )
            var flags = 0
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
            }
            if (sys.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
            if (sys.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
            if (sys.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
            item.flags = flags
            item.metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            list += item
        }
        return Interfaces(list.iterator())
    }

    override fun underNetworkExtension(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun readWIFIState(): WIFIState? = null
    override fun clearDNSCache() {}
    override fun sendNotification(notification: Notification?) {}
    override fun cancelNotification(identifier: String?, typeID: Int) {}
    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun registerMyInterface(name: String?) {}
    override fun usePlatformShell(): Boolean = false
    override fun checkPlatformShell() = error("not supported")
    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession = error("not supported")

    override fun lookupUser(username: String?): PlatformUser = error("not supported")
    override fun lookupSFTPServer(): String = error("not supported")
    override fun readSystemSSHHostKey(): String = error("not supported")
    override fun tailscaleHostname(): String = Build.MODEL ?: "Android"
    override fun usePlatformBridge(): Boolean = false
    override fun createBridge(options: BridgeOptions?): BridgeSession = error("not supported")

    // --- CommandServerHandler ---

    override fun serviceStop() {
        if (!closed) {
            close()
            onFailed(this, "VPN stopped")
        }
    }

    override fun serviceReload() {}
    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()
    override fun setSystemProxyEnabled(enabled: Boolean) {}
    override fun triggerNativeCrash() {}
    override fun writeDebugMessage(message: String?) {}
    override fun connectSSHAgent(): Int = error("not supported")

    private class Strings(private val it: Iterator<String>) : StringIterator {
        override fun len(): Int = 0
        override fun hasNext(): Boolean = it.hasNext()
        override fun next(): String = it.next()
    }

    private class Interfaces(private val it: Iterator<LibboxNetworkInterface>) : NetworkInterfaceIterator {
        override fun hasNext(): Boolean = it.hasNext()
        override fun next(): LibboxNetworkInterface = it.next()
    }

    companion object {
        @Volatile
        private var initialized = false

        @Synchronized
        private fun ensureLibboxSetup(context: Context) {
            if (initialized) return
            val base = File(context.filesDir, "libbox").apply { mkdirs() }
            val work = File(base, "work").apply { mkdirs() }
            val temp = File(context.cacheDir, "libbox").apply { mkdirs() }
            Libbox.setup(
                SetupOptions().apply {
                    basePath = base.path
                    workingPath = work.path
                    tempPath = temp.path
                    fixAndroidStack = true
                    logMaxLines = 50
                    debug = false
                },
            )
            initialized = true
        }
    }
}
