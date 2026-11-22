package com.gahmed.adshield

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.system.OsConstants
import android.util.Log
import com.gahmed.adshield.core.Handover
import com.gahmed.adshield.core.Handover.Step

/**
 * Holds the VPN slot while blocking. When another VPN takes the slot, the service stays running
 * without it and takes it back when that VPN is gone (rules in [Handover]).
 */
class ShieldService : VpnService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var shield: App
    private lateinit var watch: NetworkWatch
    private lateinit var notices: Notices

    private var tunnel: Tunnel? = null
    private var lastStartId = 0
    private var destroyed = false
    private var foreground = false

    private val recheck = Runnable { reconcile() }

    // Handler timers stand still while the phone sleeps, so look again when the screen comes on.
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) shield.stats.save() else reconcile()
        }
    }

    override fun onCreate() {
        super.onCreate()
        shield = app
        notices = Notices(this)
        watch = NetworkWatch(this, handler) { if (foreground) reconcile() }
        watch.start()
        val events = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(screen, events)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        goForeground()
        val store = shield.store
        when (intent?.action) {
            ACTION_ON, ACTION_RESUME -> {
                store.enabled = true
                store.pausedUntil = 0
                store.holdUntil = 0
                store.sawOtherVpn = false
            }
            ACTION_BOOT -> {
                store.holdUntil = 0
                store.sawOtherVpn = false
            }
            ACTION_OFF -> store.enabled = false
            ACTION_PAUSE -> if (store.enabled) store.pausedUntil = System.currentTimeMillis() + PAUSE_MS
        }
        Log.i(TAG, "start ${intent?.action ?: "restart"}")
        reconcile()
        return if (store.enabled) START_STICKY else START_NOT_STICKY
    }

    private fun goForeground() {
        val notification = notices.build(shield.state, shield.resumesAt)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notices.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notices.ID, notification)
        }
        foreground = true
    }

    private fun reconcile() {
        if (destroyed) return
        handler.removeCallbacks(recheck)
        val store = shield.store
        val now = System.currentTimeMillis()
        val running = tunnel != null
        val other = !running && NetworkWatch.otherVpnActive(this)
        if (other) {
            if (!store.sawOtherVpn) {
                Log.i(TAG, "another VPN is on")
                store.sawOtherVpn = true
            }
        } else if (!running && store.sawOtherVpn) {
            Log.i(TAG, "the other VPN went away")
            store.sawOtherVpn = false
            store.holdUntil = now + Handover.GAP_MS
        }

        val decision = Handover.decide(store.enabled, running, other, store.pausedUntil, store.holdUntil, now)
        when (decision.step) {
            Step.OFF -> {
                closeTunnel()
                shield.publish(State.OFF)
                shield.stats.save()
                stopForeground(STOP_FOREGROUND_REMOVE)
                foreground = false
                stopSelf(lastStartId)
                return
            }
            Step.PAUSED -> {
                closeTunnel()
                shield.publish(State.PAUSED, store.pausedUntil)
            }
            Step.RUNNING -> showRunning()
            Step.YIELD -> {
                if (other) shield.publish(State.OTHER_VPN) else shield.publish(State.WAITING, store.holdUntil)
            }
            Step.TAKE_SLOT -> takeSlot()
        }
        notices.update(shield.state, shield.resumesAt)

        val wait = decision.recheckIn?.plus(250) ?: POLL_MS
        if (shield.state != State.BLOCKING && shield.state != State.PRIVATE_DNS) {
            handler.postDelayed(recheck, wait.coerceAtMost(POLL_MS))
        }
    }

    private fun showRunning() {
        shield.publish(if (shield.upstream.underlying?.privateDns != null) State.PRIVATE_DNS else State.BLOCKING)
    }

    private fun takeSlot() {
        // Last look: prepare() disconnects whichever VPN has the slot.
        if (NetworkWatch.otherVpnActive(this)) {
            shield.publish(State.OTHER_VPN)
            return
        }
        try {
            if (prepare(this) != null) {
                shield.publish(State.NEEDS_PERMISSION)
                return
            }
            val builder = Builder()
                .setSession(getString(R.string.app_name))
                .setConfigureIntent(notices.openApp())
                .addAddress(TUNNEL_ADDRESS, 32)
                .addDnsServer(TUNNEL_DNS)
                // Only the pretend DNS server is routed here. All other traffic goes straight out.
                .addRoute(TUNNEL_DNS, 32)
                .allowFamily(OsConstants.AF_INET)
                .allowFamily(OsConstants.AF_INET6)
                .allowBypass() // casting and Wi-Fi login pages need to pick their own network
                .addDisallowedApplication(packageName)
                .setMtu(MTU)
                .setMetered(false) // otherwise Android treats Wi-Fi as mobile data
                .setBlocking(true)
            val descriptor = builder.establish()
            if (descriptor == null) {
                hold(Handover.LOST_MS)
                shield.publish(State.WAITING, shield.store.holdUntil)
                return
            }
            tunnel = Tunnel(descriptor, shield.resolver, shield.lookups, ::tunnelLost).also { it.start() }
            Log.i(TAG, "tunnel up")
            showRunning()
            shield.filters.updateIfDue()
        } catch (e: Exception) {
            Log.e(TAG, "couldn't start blocking", e)
            hold(Handover.LOST_MS)
            shield.publish(State.WAITING, shield.store.holdUntil)
        }
    }

    private fun tunnelLost(which: Tunnel) {
        handler.post {
            if (destroyed || tunnel !== which) return@post
            tunnel = null
            hold(Handover.LOST_MS)
            reconcile()
        }
    }

    /** Another VPN took the slot. Called on a binder thread. The default would stop the service. */
    override fun onRevoke() {
        handler.post {
            if (destroyed) return@post
            Log.i(TAG, "slot taken by another app")
            closeTunnel()
            hold(Handover.CONNECTING_MS)
            reconcile()
        }
    }

    private fun hold(duration: Long) {
        val until = System.currentTimeMillis() + duration
        shield.store.holdUntil = maxOf(until, shield.store.holdUntil)
    }

    private fun closeTunnel() {
        tunnel?.close()
        tunnel = null
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(recheck)
        closeTunnel()
        watch.stop()
        unregisterReceiver(screen)
        shield.stats.save()
        if (!shield.store.enabled) shield.publish(State.OFF)
        super.onDestroy()
    }

    companion object {
        const val ACTION_ON = "com.gahmed.adshield.ON"
        const val ACTION_OFF = "com.gahmed.adshield.OFF"
        const val ACTION_PAUSE = "com.gahmed.adshield.PAUSE"
        const val ACTION_RESUME = "com.gahmed.adshield.RESUME"
        const val ACTION_BOOT = "com.gahmed.adshield.BOOT"
        const val ACTION_CHECK = "com.gahmed.adshield.CHECK"

        private const val PAUSE_MS = 300_000L
        private const val POLL_MS = 15_000L
        private const val MTU = 4500 // room for a 4096-byte reply in one packet

        fun send(context: Context, action: String): Boolean = try {
            context.startForegroundService(Intent(context, ShieldService::class.java).setAction(action))
            true
        } catch (e: Exception) {
            Log.w(TAG, "can't start the service", e)
            false
        }
    }
}
