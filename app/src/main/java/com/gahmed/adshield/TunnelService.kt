package com.gahmed.adshield

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.system.OsConstants

/**
 * Only opens the tunnel. [ShieldService] does the thinking and is the service that must survive.
 *
 * They are separate on purpose. Android binds to whichever service opened the tunnel, and when that
 * process is killed it unbinds before it handles the death, then forgets to restart that service
 * ("Exception when unbinding service"). ShieldService is never bound by Android, so it restarts.
 */
class TunnelService : VpnService() {
    inner class Local : Binder() {
        val service get() = this@TunnelService
    }

    private val local = Local()

    /** Called on a binder thread when another app takes the slot. */
    @Volatile
    var revoked: (() -> Unit)? = null

    override fun onBind(intent: Intent?): IBinder? = if (intent?.action == ACTION_LOCAL) local else super.onBind(intent)

    // Not calling super: it would stop the service.
    override fun onRevoke() {
        revoked?.invoke()
    }

    fun open(configure: PendingIntent, excludedApps: Set<String> = emptySet()): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setConfigureIntent(configure)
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
        for (pkg in excludedApps) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }
        return builder.establish()
    }

    companion object {
        const val ACTION_LOCAL = "com.gahmed.adshield.LOCAL"
        private const val MTU = 4500 // room for a 4096-byte reply in one packet
    }
}
