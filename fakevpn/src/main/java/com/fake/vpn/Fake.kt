package com.fake.vpn

import android.app.Activity
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import android.util.Log
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.concurrent.thread

const val TAG = "FakeVpn"

/** Driven by the e2e test: `am start ... --es cmd <command>`. Every answer is logged with its tag. */
class FakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val command = intent.getStringExtra("cmd").orEmpty()
        val tag = intent.getStringExtra("tag").orEmpty()
        val target = intent.getStringExtra("target").orEmpty()
        when (command) {
            "connect", "split", "slow", "claim" -> {
                if (VpnService.prepare(this) != null) {
                    say(tag, "needs-consent")
                } else {
                    if (command != "claim") startService(Intent(this, FakeVpnService::class.java).setAction(command))
                    say(tag, "prepared")
                }
                if (command == "slow") {
                    // Stays on screen like a real VPN's "Connecting…". In the background, Android 14+
                    // freezes the process and the delayed connect never runs.
                    Handler(Looper.getMainLooper()).postDelayed({ finish() }, 45_000)
                } else {
                    finish()
                }
            }
            "disconnect" -> {
                startService(Intent(this, FakeVpnService::class.java).setAction(command))
                say(tag, "ok")
                finish()
            }
            "lookup" -> inBackground(tag) {
                val started = System.currentTimeMillis()
                val found = runCatching { InetAddress.getAllByName(target).joinToString(",") { it.hostAddress.orEmpty() } }
                    .getOrElse { "error" }
                "$found ${System.currentTimeMillis() - started}"
            }
            "http" -> inBackground(tag) {
                runCatching {
                    val connection = URL(target).openConnection() as HttpURLConnection
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 10_000
                    connection.responseCode.toString()
                }.getOrElse { "error:$it" }
            }
            "burst" -> inBackground(tag) {
                val names = target.split(',')
                val pool = Executors.newFixedThreadPool(50)
                val failed = (0 until 300)
                    .map { pool.submit(Callable { runCatching { InetAddress.getAllByName(names[it % names.size]) }.isFailure }) }
                    .count { it.get() }
                pool.shutdown()
                "failed=$failed"
            }
            "info" -> inBackground(tag) {
                val connectivity = getSystemService(ConnectivityManager::class.java)
                val network = connectivity.activeNetwork
                val capabilities = connectivity.getNetworkCapabilities(network)
                val links = connectivity.getLinkProperties(network)
                "vpn=${capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)} " +
                    "validated=${capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)} " +
                    "metered=${connectivity.isActiveNetworkMetered} routes=${links?.routes}"
            }
        }
    }

    private fun inBackground(tag: String, work: () -> String) {
        thread {
            say(tag, work())
            runOnUiThread { finish() }
        }
    }

    private fun say(tag: String, message: String) {
        Log.i(TAG, "r=$tag $message")
    }
}

class FakeVpnService : VpnService() {
    private val handler = Handler(Looper.getMainLooper())
    private var descriptor: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "connect" -> connect(split = false)
            "split" -> connect(split = true)
            // A slow protocol: holds the slot for 40 seconds before its tunnel is up.
            "slow" -> handler.postDelayed({ connect(split = false) }, 40_000)
            "disconnect" -> {
                disconnect()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun connect(split: Boolean) {
        val builder = Builder()
            .setSession("Fake VPN")
            .addAddress("10.9.9.9", 32)
            .addRoute("10.9.9.0", 24)
            .allowFamily(OsConstants.AF_INET)
            .allowFamily(OsConstants.AF_INET6)
        // Split tunnelling: only this app is inside, so Ad Shield is outside.
        if (split) builder.addAllowedApplication(packageName)
        descriptor?.close()
        descriptor = builder.establish()
        Log.i(TAG, if (descriptor != null) "established" else "establish-failed")
    }

    private fun disconnect() {
        descriptor?.close()
        descriptor = null
        Log.i(TAG, "disconnected")
    }

    override fun onRevoke() {
        Log.i(TAG, "REVOKED")
        handler.post {
            disconnect()
            stopSelf()
        }
    }
}
