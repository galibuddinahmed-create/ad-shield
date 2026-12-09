package com.gahmed.adshield

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.format.DateUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.gahmed.adshield.core.RuleList
import java.text.NumberFormat
import java.util.Date

class SettingsActivity : ColumnActivity() {
    private lateinit var notificationState: TextView
    private lateinit var notificationInfo: TextView
    private lateinit var notificationButton: Button
    private lateinit var listInfo: TextView
    private lateinit var updateButton: Button
    private lateinit var excludedInfo: TextView
    private lateinit var myRules: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = buildColumn()
        column.topBar("Settings") { finish() }

        column.sectionLabel("Notification", top = 8)
        val noticeCard = column.card()
        notificationState = noticeCard.text(size = 16f, bold = true)
        notificationInfo = noticeCard.text(size = 13.5f, color = R.color.ink_secondary, top = 4)
        notificationButton = noticeCard.button("Hide notification", top = 12) {
            if (!Notices.openSwitch(this)) {
                toast("Open your phone's Settings → Apps → Ad Shield → Notifications → Blocking status.")
            }
        }

        column.sectionLabel("Blocklists")
        val listCard = column.card()
        listInfo = listCard.text(size = 13.5f, color = R.color.ink_secondary)
        updateButton = listCard.button("Update now", top = 12) { app.filters.updateNow() }

        column.sectionLabel("Appearance")
        column.segmented(
            labels = listOf("Follow phone", "True OLED", "Light"),
            selectedIndex = ThemeMode.entries.indexOf(app.store.themeMode),
            top = 0,
        ) { idx ->
            val picked = ThemeMode.entries[idx]
            if (picked == app.store.themeMode) return@segmented
            app.store.themeMode = picked
            recreate()
        }

        column.sectionLabel("Protection")
        val protectCard = column.card(paddingV = 6)
        protectCard.optionList(Strength.entries, app.store.strength, { it.title }, { it.detail }) {
            app.store.strength = it
            app.filters.strengthChanged()
        }
        protectCard.hairline(top = 4, bottom = 4)
        protectCard.switchRow(
            "Xiaomi trackers",
            "Blocks MIUI / HyperOS telemetry while keeping system updates and push working.",
            app.store.blockXiaomi,
        ) {
            app.store.blockXiaomi = it
            app.filters.listsChanged()
        }
        protectCard.hairline(top = 2, bottom = 2)
        protectCard.switchRow(
            "Malware & scams (HaGeZi TIF)",
            "Blocks known phishing, scam, and malware domains.",
            app.store.blockThreats,
        ) {
            app.store.blockThreats = it
            app.filters.listsChanged()
        }

        column.sectionLabel("DNS & Privacy")
        val dnsCard = column.card(paddingV = 6)
        dnsCard.optionList(LookupMode.entries, app.store.lookupMode, { it.title }, { it.detail }) {
            app.store.lookupMode = it
            app.resolver.clear()
        }
        dnsCard.hairline(top = 4, bottom = 4)
        dnsCard.switchRow(
            "Use faster DNS-over-TLS",
            "Reuses encrypted port-853 connections and falls back to HTTPS when needed.",
            app.store.useDot,
        ) {
            app.store.useDot = it
            app.resolver.clear()
        }

        column.sectionLabel("Apps")
        val appsCard = column.card(paddingH = 0, paddingV = 0)
        excludedInfo = appsCard.navRow(R.drawable.ic_shield_hero, "Excluded apps", "All apps are protected.") {
            startActivity(Intent(this, ExcludedAppsActivity::class.java))
        }

        column.sectionLabel("My rules")
        val rulesCard = column.card()
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rulesCard.addView(row1)
        row1.addPairButton("Add a site to block", endMargin = 4) { addRule(allow = false) }
        row1.addPairButton("Add a site to allow", startMargin = 4) { addRule(allow = true) }

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val row2Lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        row2Lp.topMargin = dp(8)
        rulesCard.addView(row2, row2Lp)
        row2.addPairButton("Copy rules", endMargin = 4) { copyRules() }
        row2.addPairButton("Paste rules", startMargin = 4) { pasteRules() }

        myRules = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rulesCard.addView(myRules)

        column.sectionLabel("Diagnostics")
        val helpCard = column.card()
        helpCard.button("Copy report", top = 0) { copyReport() }
        helpCard.text("The report has settings and counts, never site names.", 12.5f, color = R.color.ink_secondary, top = 8)

        column.text(
            "Blocklists: HaGeZi DNS Blocklists & AdGuard DNS filter (GPL-3.0). VPN test: RiseupVPN via sing-box.",
            12f, color = R.color.ink_secondary, top = 16,
        ).apply { gravity = Gravity.CENTER }
    }

    private fun LinearLayout.addPairButton(
        label: String,
        startMargin: Int = 0,
        endMargin: Int = 0,
        onClick: () -> Unit,
    ) {
        val btn = Button(context).apply {
            text = label
            textSize = 13.5f
            isAllCaps = false
            stateListAnimator = null
            minHeight = dp(42)
            minimumHeight = dp(42)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            style(primary = false)
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.marginStart = dp(startMargin)
        lp.marginEnd = dp(endMargin)
        addView(btn, lp)
    }

    override fun onResume() {
        super.onResume()
        rebuildRules()
    }

    override fun refresh() {
        refreshNotification()
        val filters = app.filters
        val updated = filters.updatedAt()
        val lines = listOfNotNull(
            app.store.activeSources().joinToString(" + ") { it.title },
            "${NumberFormat.getIntegerInstance().format(filters.ruleCount)} rules stored on this phone",
            if (updated > 0) {
                "Updated ${DateUtils.getRelativeTimeSpanString(updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)}"
            } else {
                null
            },
            filters.problem,
        )
        listInfo.show(lines.joinToString("\n"))
        updateButton.isEnabled = !filters.updating
        updateButton.show(if (filters.updating) "Updating…" else "Update now")

        val excludedCount = app.store.excludedApps.size
        excludedInfo.show(
            if (excludedCount == 0) {
                "All apps are protected."
            } else {
                "$excludedCount app${if (excludedCount == 1) "" else "s"} bypass ad blocking."
            }
        )
    }

    private fun refreshNotification() {
        val hidden = Notices.hidden(this)
        val on = app.store.enabled
        notificationState.show(
            when {
                hidden -> "Hidden"
                on -> "Showing"
                else -> "Shows while Ad Shield is on"
            }
        )
        notificationInfo.show(
            when {
                // Hiding it before it has appeared once doesn't stick: Android switches it back on.
                !hidden && !on -> "To hide it, turn on Ad Shield first."
                !hidden -> "To hide it, tap below, switch it off on the next screen, then press Back. Blocking carries on."
                Notices.canAlert(this) -> "Blocking carries on. You'll still get an alert if it stops working."
                else -> "Blocking carries on. Its alerts are off too, so it can't warn you if it stops working."
            }
        )
        notificationButton.show(if (hidden) "Show notification" else "Hide notification")
        notificationButton.isEnabled = hidden || on
    }

    private fun addRule(allow: Boolean) {
        val input = EditText(this)
        input.hint = "example.com"
        input.setSingleLine()
        AlertDialog.Builder(this)
            .setTitle(if (allow) "Always allow" else "Always block")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val raw = input.text.toString().trim().lowercase()
                val hadScheme = "://" in raw
                var name = raw.substringAfter("://").substringBefore('/').substringBefore(':').trimEnd('.')
                if (hadScheme) name = name.removePrefix("www.")
                if (RuleList.isDomain(name)) {
                    saveRule(name, allow)
                } else {
                    toast("Type an address like example.com")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun copyRules() {
        val exported = app.store.exportRules()
        if (exported.isEmpty()) {
            toast("No custom rules to copy.")
            return
        }
        systemService<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("Ad Shield rules", exported))
        toast("Copied ${app.store.allowed.size + app.store.blocked.size} rules.")
    }

    private fun pasteRules() {
        val input = EditText(this)
        input.hint = "+allowed.example.com\n-blocked.example.com"
        input.minLines = 4
        val clip = systemService<ClipboardManager>().primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        if (!clip.isNullOrBlank()) input.setText(clip)
        AlertDialog.Builder(this)
            .setTitle("Paste rules")
            .setView(input)
            .setPositiveButton("Import") { _, _ ->
                val count = app.store.importRules(input.text.toString())
                if (count > 0) {
                    app.filters.rulesChanged()
                    rebuildRules()
                    toast("Imported $count rule${if (count == 1) "" else "s"}.")
                } else {
                    toast("No valid +domain or -domain lines found.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveRule(name: String, allow: Boolean?) {
        app.store.setRule(name, allow)
        app.filters.rulesChanged()
        rebuildRules()
    }

    private fun rebuildRules() {
        myRules.removeAllViews()
        val rules = app.store.allowed.map { it to true } + app.store.blocked.map { it to false }
        if (rules.isEmpty()) {
            myRules.text("No custom rules yet.", 13.5f, color = R.color.ink_secondary, top = 12)
            return
        }
        myRules.hairline(top = 12)
        for ((index, pair) in rules.sortedBy { it.first }.withIndex()) {
            val (name, allow) = pair
            if (index > 0) myRules.hairline()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.text(name, size = 14.5f, bold = true)
            info.text(
                if (allow) "Allowed" else "Blocked",
                size = 12f,
                color = if (allow) R.color.good else R.color.problem,
                top = 2,
            )
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val remove = Button(this).apply {
                text = "Remove"
                textSize = 12.5f
                isAllCaps = false
                stateListAnimator = null
                minHeight = dp(34)
                minimumHeight = dp(34)
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(12), dp(4), dp(12), dp(4))
                style(primary = false)
                setOnClickListener { saveRule(name, null) }
            }
            row.addView(remove, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            myRules.addView(row)
        }
    }

    private fun copyReport() {
        val counts = app.stats.counts()
        val underlying = app.upstream.underlying
        val report = listOf(
            "Ad Shield ${packageManager.getPackageInfo(packageName, 0).versionName}",
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, build ${Build.DISPLAY}",
            "enabled=${app.store.enabled} state=${app.state} mode=${app.store.mode} vpn=${app.store.vpnLocation} theme=${app.store.themeMode} vpnError=${app.vpnError}",
            "other VPN seen now=${NetworkWatch.otherVpnActive(this)} before=${app.store.sawOtherVpn}",
            "hold until=${Date(app.store.holdUntil)} paused until=${Date(app.store.pausedUntil)}",
            "network validated=${underlying?.validated} dns servers=${underlying?.servers?.size} private dns on=${underlying?.privateDns != null}",
            "lookups=${app.store.lookupMode} dot=${app.store.useDot} last route=${app.upstream.lastRoute} last problem=${app.upstream.lastProblem}",
            "strength=${app.store.strength} xiaomi=${app.store.blockXiaomi} threat=${app.store.blockThreats} excluded=${app.store.excludedApps.size}",
            "rules=${app.filters.ruleCount} updated=${Date(app.filters.updatedAt())}",
            "list problem=${app.filters.problem}",
            "today lookups=${counts.lookups} blocked=${counts.blocked}",
            "notification hidden=${Notices.hidden(this)} can alert=${Notices.canAlert(this)}",
            "battery unrestricted=${systemService<PowerManager>().isIgnoringBatteryOptimizations(packageName)}",
        ).joinToString("\n")
        systemService<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("Ad Shield report", report))
        toast("Copied. Paste it to Claude.")
    }
}
