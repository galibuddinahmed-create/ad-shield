package com.gahmed.adshield

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import java.text.NumberFormat

class MainActivity : ColumnActivity() {
    private lateinit var banner: LinearLayout
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var main: Button
    private lateinit var second: Button
    private lateinit var pauseLonger: Button
    private lateinit var modeGroup: RadioGroup
    private lateinit var locationButton: Button
    private lateinit var blockedToday: TextView
    private lateinit var blockedMore: TextView
    private lateinit var todo: LinearLayout
    private var shownTodo: List<String>? = null
    private var shownColor = 0
    private var shownMainPrimary: Boolean? = null

    override val pollIntervalMs: Long = 2000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = buildColumn()
        column.text("Ad Shield", 26f, bold = true)

        banner = LinearLayout(this)
        banner.orientation = LinearLayout.VERTICAL
        banner.setPadding(dp(16), dp(14), dp(16), dp(14))
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        params.topMargin = dp(14)
        column.addView(banner, params)
        title = banner.text(size = 21f, bold = true, color = R.color.on_status)
        detail = banner.text(size = 15f, color = R.color.on_status, top = 4)

        main = column.button("Turn on", top = 12, primary = true) { mainTapped() }
        second = column.button("Pause 5 minutes", top = 8) { secondTapped() }
        second.setOnLongClickListener {
            if (app.state == State.BLOCKING) {
                pickPauseDuration()
                true
            } else {
                false
            }
        }
        pauseLonger = column.button("Pause longer…", top = 8) { pickPauseDuration() }
        pauseLonger.visibility = View.GONE

        val modeCard = column.card(top = 16)
        modeCard.text("Mode", 18f, bold = true)
        modeGroup = RadioGroup(this)
        for ((index, option) in Mode.entries.withIndex()) {
            val radio = RadioButton(this)
            radio.id = index + 1
            radio.text = "${option.title}\n${option.detail}"
            radio.setTextColor(getColor(R.color.ink))
            radio.setPadding(0, dp(6), 0, dp(6))
            modeGroup.addView(radio)
        }
        modeGroup.check(Mode.entries.indexOf(app.store.mode) + 1)
        modeGroup.setOnCheckedChangeListener { _, id ->
            val picked = Mode.entries.getOrNull(id - 1) ?: return@setOnCheckedChangeListener
            if (picked == app.store.mode) return@setOnCheckedChangeListener
            app.store.mode = picked
            refresh()
            if (app.store.enabled) ShieldService.send(this, ShieldService.ACTION_REOPEN)
        }
        modeCard.addView(modeGroup)
        locationButton = modeCard.button("VPN location: ${app.store.vpnLocation}", top = 8) { pickLocation() }

        val statsCard = column.card(top = 16)
        blockedToday = statsCard.text(size = 28f, bold = true)
        blockedMore = statsCard.text(size = 14f, color = R.color.ink_secondary, top = 2)

        todo = LinearLayout(this)
        todo.orientation = LinearLayout.VERTICAL
        column.addView(todo)

        column.button("What was blocked", top = 16) { startActivity(Intent(this, LookupsActivity::class.java)) }
        column.button("Settings", top = 8) { startActivity(Intent(this, SettingsActivity::class.java)) }
        column.text(
            "If an app stops working, open it, then come back to What was blocked, tap the top red name and choose Always allow. " +
                "Ads inside YouTube, Instagram, Facebook and TikTok can't be blocked this way.",
            13f, color = R.color.ink_secondary, top = 16,
        )
    }

    override fun onResume() {
        super.onResume()
        // Restarts the service if the phone's battery saver killed it. Never takes another VPN's slot.
        if (app.store.enabled) ShieldService.send(this, ShieldService.ACTION_CHECK)
    }

    private fun mainTapped() {
        if (app.store.enabled && app.state != State.NEEDS_PERMISSION) {
            ShieldService.send(this, ShieldService.ACTION_OFF)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else {
            turnOn()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Blocking works without the notification, so carry on either way.
        if (requestCode == REQUEST_NOTIFICATIONS) turnOn()
    }

    private fun turnOn() {
        // prepare() would disconnect a running VPN, so with one on, just wait for it to finish.
        if (NetworkWatch.otherVpnActive(this)) {
            ShieldService.send(this, ShieldService.ACTION_ON)
            toast("Your VPN is on. Blocking starts after you disconnect it.")
            return
        }
        val consent = VpnService.prepare(this)
        if (consent == null) {
            ShieldService.send(this, ShieldService.ACTION_ON)
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(consent, REQUEST_VPN)
        } catch (e: Exception) {
            toast("Android didn't show the permission box. Check that no VPN is set to Always-on.")
        }
    }

    @Deprecated("Plain activities have no other way to get this result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_VPN) return
        if (resultCode == Activity.RESULT_OK) {
            ShieldService.send(this, ShieldService.ACTION_ON)
        } else {
            toast("Not turned on. If no box appeared, another VPN is set to Always-on: switch that off first.")
        }
    }

    private fun secondTapped() {
        val blocking = app.state == State.BLOCKING
        ShieldService.send(this, if (blocking) ShieldService.ACTION_PAUSE else ShieldService.ACTION_RESUME)
    }

    private fun pickLocation() {
        val options = Riseup(this).cachedLocations()
        AlertDialog.Builder(this)
            .setTitle("VPN location")
            .setItems(options.toTypedArray()) { _, which ->
                val chosen = options[which]
                if (chosen == app.store.vpnLocation) return@setItems
                app.store.vpnLocation = chosen
                refresh()
                if (app.store.enabled && app.store.mode != Mode.ADBLOCK) {
                    ShieldService.send(this, ShieldService.ACTION_REOPEN)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickPauseDuration() {
        val options = arrayOf("5 minutes", "15 minutes", "1 hour")
        val durations = longArrayOf(300_000L, 900_000L, 3_600_000L)
        AlertDialog.Builder(this)
            .setTitle("Pause blocking for")
            .setItems(options) { _, which ->
                ShieldService.pause(this, durations[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun refresh() {
        val enabled = app.store.enabled
        val state = when {
            !enabled -> State.OFF
            app.state == State.OFF -> State.STARTING
            else -> app.state
        }
        val status = statusText(state, app.resumesAt)
        title.show(status.title)
        detail.show(status.detail)
        val color = when (state) {
            State.BLOCKING -> R.color.good
            State.OFF, State.STARTING -> R.color.idle
            State.PRIVATE_DNS, State.NEEDS_PERMISSION -> R.color.problem
            State.OTHER_VPN, State.WAITING, State.PAUSED -> R.color.waiting
        }
        if (color != shownColor) {
            shownColor = color
            banner.background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(getColor(color))
            }
        }

        val mainLabel = when {
            !enabled -> "Turn on"
            state == State.NEEDS_PERMISSION -> "Allow"
            else -> "Turn off"
        }
        val mainPrimary = !enabled || state == State.NEEDS_PERMISSION
        if (shownMainPrimary != mainPrimary) {
            shownMainPrimary = mainPrimary
            main.style(mainPrimary)
        }
        main.show(mainLabel)
        val secondLabel = when (state) {
            State.BLOCKING -> "Pause 5 minutes"
            State.PAUSED, State.WAITING -> "Resume now"
            else -> null
        }
        second.visibility = if (secondLabel == null) View.GONE else View.VISIBLE
        if (secondLabel != null) second.show(secondLabel)
        pauseLonger.visibility = if (state == State.PAUSED) View.VISIBLE else View.GONE

        val mode = app.store.mode
        val expectedId = Mode.entries.indexOf(mode) + 1
        if (modeGroup.checkedRadioButtonId != expectedId) modeGroup.check(expectedId)
        locationButton.visibility = if (mode == Mode.ADBLOCK) View.GONE else View.VISIBLE
        locationButton.show("VPN location: ${app.store.vpnLocation}")

        val counts = app.stats.counts()
        val number = NumberFormat.getIntegerInstance()
        blockedToday.show("${number.format(counts.blocked)} blocked today")
        blockedMore.show("out of ${number.format(counts.lookups)} lookups · ${number.format(counts.total)} blocked in total")

        refreshTodo()
    }

    private class Todo(val text: String, val button: String, val done: (() -> Unit)? = null, val action: () -> Unit)

    private fun refreshTodo() {
        val items = ArrayList<Todo>()
        if (privateDnsOn()) {
            items += Todo(
                "Switch Private DNS off. While it has an address in it, lookups go around Ad Shield. " +
                    "In Settings, search for Private DNS and choose Off.",
                "Open settings",
            ) {
                if (!tryStart(Intent("android.settings.PRIVATE_DNS_SETTINGS"))) tryStart(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            }
        }
        if (app.store.enabled) {
            if (!systemService<PowerManager>().isIgnoringBatteryOptimizations(packageName)) {
                items += Todo("Let Ad Shield run in the background, so the phone doesn't switch it off.", "Allow background use") {
                    allowBackground()
                }
            }
            if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true) && !app.store.autostartDone) {
                items += Todo(
                    "Xiaomi phones: switch on Autostart for Ad Shield, so blocking returns after a restart.",
                    "Open Autostart",
                    done = { app.store.autostartDone = true },
                ) { openAutostart() }
            }
        }

        val keys = items.map { it.text }
        if (keys == shownTodo) return
        shownTodo = keys
        todo.removeAllViews()
        if (items.isEmpty()) return
        val box = todo.card(top = 16)
        box.text("To do", 18f, bold = true)
        for (item in items) {
            box.text(item.text, 15f, top = 10)
            box.button(item.button, top = 8, onClick = item.action)
            item.done?.let { done ->
                box.button("I've done this", top = 8) {
                    done()
                    refresh()
                }
            }
        }
    }

    private fun privateDnsOn(): Boolean {
        val connectivity = systemService<ConnectivityManager>()
        val network = NetworkWatch.realNetwork(connectivity) ?: return false
        return connectivity.getLinkProperties(network)?.privateDnsServerName != null
    }

    @SuppressLint("BatteryLife")
    private fun allowBackground() {
        val asked = tryStart(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        if (!asked) tryStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    private fun openAutostart() {
        val screen = Intent().setComponent(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        if (!tryStart(screen)) {
            tryStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    private companion object {
        const val REQUEST_VPN = 1
        const val REQUEST_NOTIFICATIONS = 2
    }
}
