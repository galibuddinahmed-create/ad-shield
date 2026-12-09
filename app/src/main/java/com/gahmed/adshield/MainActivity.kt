package com.gahmed.adshield

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.NumberFormat

class MainActivity : ColumnActivity() {
    private lateinit var stateBadge: TextView
    private lateinit var heroCard: LinearLayout
    private lateinit var shieldRing: FrameLayout
    private lateinit var shieldCore: FrameLayout
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var main: Button
    private lateinit var second: Button
    private lateinit var pauseLonger: Button
    private lateinit var updateModeSegment: (Int) -> Unit
    private lateinit var locationCard: LinearLayout
    private lateinit var locationValue: TextView
    private lateinit var blockedToday: TextView
    private lateinit var blockedTotal: TextView
    private lateinit var blockedSub: TextView
    private lateinit var todo: LinearLayout
    private var shownTodo: List<String>? = null
    private var shownKey: String? = null
    private var shownMainPrimary: Boolean? = null

    override val pollIntervalMs: Long = 2000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = buildColumn()

        // Top header bar with brand name + live status pill
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(4))
        }
        val appTitle = TextView(this).apply {
            text = "Ad Shield"
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.ink))
        }
        header.addView(appTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stateBadge = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            setPadding(dp(10), dp(5), dp(10), dp(5))
        }
        header.addView(stateBadge)
        column.addView(header)

        // Hero protection card
        heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(18), dp(22), dp(18), dp(18))
        }
        val heroParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        heroParams.topMargin = dp(12)
        column.addView(heroCard, heroParams)

        shieldRing = FrameLayout(this)
        shieldCore = FrameLayout(this)
        val shieldIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_shield_hero)
            imageTintList = ColorStateList.valueOf(getColor(R.color.on_status))
        }
        shieldCore.addView(shieldIcon, FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER))
        shieldRing.addView(shieldCore, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        val ringParams = LinearLayout.LayoutParams(dp(72), dp(72))
        ringParams.bottomMargin = dp(12)
        heroCard.addView(shieldRing, ringParams)

        title = heroCard.text(size = 20f, bold = true).apply { gravity = Gravity.CENTER }
        detail = heroCard.text(size = 13.5f, color = R.color.ink_secondary, top = 4).apply { gravity = Gravity.CENTER }

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val actionsParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        actionsParams.topMargin = dp(16)
        heroCard.addView(actions, actionsParams)

        main = Button(this).apply {
            text = "Turn on"
            textSize = 14.5f
            isAllCaps = false
            stateListAnimator = null
            minHeight = dp(46)
            minimumHeight = dp(46)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            style(primary = true)
            setOnClickListener { mainTapped() }
        }
        actions.addView(main, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        second = Button(this).apply {
            text = "Pause 5 minutes"
            textSize = 14.5f
            isAllCaps = false
            stateListAnimator = null
            minHeight = dp(46)
            minimumHeight = dp(46)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            style(primary = false)
            setOnClickListener { secondTapped() }
            setOnLongClickListener {
                if (app.state == State.BLOCKING) {
                    pickPauseDuration()
                    true
                } else {
                    false
                }
            }
        }
        val secondParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        secondParams.marginStart = dp(8)
        actions.addView(second, secondParams)

        pauseLonger = heroCard.button("Pause longer…", top = 8) { pickPauseDuration() }
        pauseLonger.visibility = View.GONE

        // Mode selector (Ad block / Ad block + VPN / VPN only)
        updateModeSegment = column.segmented(
            labels = listOf("Ad block", "Ad block + VPN", "VPN only"),
            selectedIndex = Mode.entries.indexOf(app.store.mode),
            top = 14,
        ) { idx ->
            val picked = Mode.entries[idx]
            if (picked == app.store.mode) return@segmented
            app.store.mode = picked
            refresh()
            if (app.store.enabled) ShieldService.send(this, ShieldService.ACTION_REOPEN)
        }

        locationCard = column.card(top = 8, paddingH = 0, paddingV = 0)
        locationValue = locationCard.navRow(R.drawable.ic_globe, "VPN location", app.store.vpnLocation) {
            pickLocation()
        }

        // 2-column stat tiles
        val statsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val statsParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        statsParams.topMargin = dp(12)
        column.addView(statsRow, statsParams)

        val leftTile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(getColor(R.color.surface))
                setStroke(dp(1), getColor(R.color.outline))
            }
        }
        val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        leftLp.marginEnd = dp(5)
        statsRow.addView(leftTile, leftLp)
        blockedToday = leftTile.text("0", size = 26f, bold = true)
        leftTile.text("Blocked today", size = 12.5f, color = R.color.ink_secondary, top = 2)

        val rightTile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(14), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(getColor(R.color.surface))
                setStroke(dp(1), getColor(R.color.outline))
            }
        }
        val rightLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        rightLp.marginStart = dp(5)
        statsRow.addView(rightTile, rightLp)
        blockedTotal = rightTile.text("0", size = 26f, bold = true)
        blockedSub = rightTile.text("0 lookups today", size = 12.5f, color = R.color.ink_secondary, top = 2)

        // Actionable To-Do card (hidden when empty)
        todo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(todo)

        // Navigation card
        val navCard = column.card(top = 12, paddingH = 0, paddingV = 0)
        navCard.navRow(R.drawable.ic_activity, "What was blocked", "Inspect recent traffic & allow sites") {
            startActivity(Intent(this, LookupsActivity::class.java))
        }
        navCard.hairline()
        navCard.navRow(R.drawable.ic_settings, "Settings", "Lists, OLED theme, excluded apps & rules") {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        column.text(
            "If an app breaks, tap What was blocked and allow its top red domain. Ads inside YouTube, Instagram, Facebook & TikTok share content domains.",
            12f, color = R.color.ink_secondary, top = 16,
        ).apply { gravity = Gravity.CENTER }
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
        val mode = app.store.mode
        val state = when {
            !enabled -> State.OFF
            app.state == State.OFF -> State.STARTING
            else -> app.state
        }
        val status = statusText(state, app.resumesAt)
        title.show(status.title)
        detail.show(status.detail)

        val (fgRes, bgRes, badgeText) = when (state) {
            State.BLOCKING -> Triple(
                R.color.good,
                R.color.good_surface,
                when (mode) {
                    Mode.ADBLOCK -> "PROTECTED"
                    Mode.ADBLOCK_VPN -> "VPN + ADS"
                    Mode.VPN_ONLY -> "VPN ON"
                },
            )
            State.OFF -> Triple(R.color.idle, R.color.idle_surface, "OFF")
            State.STARTING -> Triple(R.color.waiting, R.color.waiting_surface, "STARTING")
            State.PRIVATE_DNS, State.NEEDS_PERMISSION -> Triple(R.color.problem, R.color.problem_surface, "ACTION")
            State.OTHER_VPN, State.WAITING, State.PAUSED -> Triple(R.color.waiting, R.color.waiting_surface, "PAUSED")
        }

        val key = "$fgRes/$bgRes/$badgeText"
        if (key != shownKey) {
            shownKey = key
            val fg = getColor(fgRes)
            val bg = getColor(bgRes)
            val ringAlpha = (fg and 0x00FFFFFF) or 0x26000000
            val borderAlpha = (fg and 0x00FFFFFF) or 0x44000000

            heroCard.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(bg)
                setStroke(dp(1), borderAlpha)
            }
            shieldRing.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ringAlpha)
            }
            shieldCore.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fg)
            }
            stateBadge.text = badgeText
            stateBadge.setTextColor(fg)
            stateBadge.background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(ringAlpha)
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

        updateModeSegment(Mode.entries.indexOf(mode))
        locationCard.visibility = if (mode == Mode.ADBLOCK) View.GONE else View.VISIBLE
        locationValue.show(app.store.vpnLocation)

        val counts = app.stats.counts()
        val number = NumberFormat.getIntegerInstance()
        blockedToday.show(number.format(counts.blocked))
        blockedToday.setTextColor(getColor(if (counts.blocked > 0) R.color.good else R.color.ink))
        blockedTotal.show(number.format(counts.total))
        blockedSub.show("${number.format(counts.lookups)} lookups · all-time")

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
        val box = todo.card(top = 12).apply {
            val warn = getColor(R.color.waiting)
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(getColor(R.color.waiting_surface))
                setStroke(dp(1), (warn and 0x00FFFFFF) or 0x55000000)
            }
        }
        box.text("Setup needed", 16f, bold = true, color = R.color.waiting)
        for (item in items) {
            box.text(item.text, 14f, top = 8)
            box.button(item.button, top = 8, onClick = item.action)
            item.done?.let { done ->
                box.button("I've done this", top = 6) {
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
