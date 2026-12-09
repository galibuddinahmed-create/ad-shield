package com.gahmed.adshield

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.format.DateUtils
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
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

        val noticeCard = column.card(top = 8)
        noticeCard.text("Notification", 18f, bold = true)
        notificationState = noticeCard.text(bold = true, top = 4)
        notificationInfo = noticeCard.text(size = 14f, color = R.color.ink_secondary, top = 4)
        notificationButton = noticeCard.button("Hide notification", top = 10) {
            if (!Notices.openSwitch(this)) {
                toast("Open your phone's Settings → Apps → Ad Shield → Notifications → Blocking status.")
            }
        }

        val listCard = column.card()
        listCard.text("Blocklists", 18f, bold = true)
        listInfo = listCard.text(size = 14f, color = R.color.ink_secondary, top = 4)
        updateButton = listCard.button("Update now", top = 10) { app.filters.updateNow() }

        val strengthCard = column.card()
        strengthCard.text("How much to block", 18f, bold = true)
        strengthCard.choices(Strength.entries, app.store.strength, { it.title }, { it.detail }) {
            app.store.strength = it
            app.filters.strengthChanged()
        }

        val extraCard = column.card()
        extraCard.text("Extra protection", 18f, bold = true)
        extraCard.toggle(
            "Xiaomi trackers",
            "Blocks MIUI / HyperOS telemetry while keeping system updates and push working.",
            app.store.blockXiaomi,
        ) {
            app.store.blockXiaomi = it
            app.filters.listsChanged()
        }
        extraCard.toggle(
            "Malware & scams (HaGeZi TIF)",
            "Blocks known phishing, scam, and malware domains.",
            app.store.blockThreats,
        ) {
            app.store.blockThreats = it
            app.filters.listsChanged()
        }

        val lookupCard = column.card()
        lookupCard.text("Lookups that aren't blocked", 18f, bold = true)
        lookupCard.choices(LookupMode.entries, app.store.lookupMode, { it.title }, { it.detail }) {
            app.store.lookupMode = it
            app.resolver.clear()
        }
        lookupCard.toggle(
            "Use faster DNS-over-TLS",
            "Reuses encrypted port-853 connections and falls back to HTTPS when needed.",
            app.store.useDot,
        ) {
            app.store.useDot = it
            app.resolver.clear()
        }

        val appsCard = column.card()
        appsCard.text("Excluded apps", 18f, bold = true)
        excludedInfo = appsCard.text(size = 14f, color = R.color.ink_secondary, top = 4)
        appsCard.button("Choose excluded apps", top = 10) {
            startActivity(Intent(this, ExcludedAppsActivity::class.java))
        }

        val themeCard = column.card()
        themeCard.text("Appearance", 18f, bold = true)
        themeCard.choices(ThemeMode.entries, app.store.themeMode, { it.title }, { it.detail }) {
            if (it == app.store.themeMode) return@choices
            app.store.themeMode = it
            recreate()
        }

        val rulesCard = column.card()
        rulesCard.text("My rules", 18f, bold = true)
        rulesCard.button("Add a site to block", top = 10) { addRule(allow = false) }
        rulesCard.button("Add a site to allow", top = 8) { addRule(allow = true) }
        rulesCard.button("Copy rules", top = 8) { copyRules() }
        rulesCard.button("Paste rules", top = 8) { pasteRules() }
        myRules = LinearLayout(this)
        myRules.orientation = LinearLayout.VERTICAL
        rulesCard.addView(myRules)

        val helpCard = column.card()
        helpCard.text("Help", 18f, bold = true)
        helpCard.button("Copy report", top = 10) { copyReport() }
        helpCard.text("The report has settings and counts, no site names.", 13f, color = R.color.ink_secondary, top = 6)
        column.text(
            "Blocklists: HaGeZi DNS Blocklists and AdGuard DNS filter, both under the GPL-3.0 licence.",
            13f, color = R.color.ink_secondary, top = 18,
        )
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
            "${NumberFormat.getIntegerInstance().format(filters.ruleCount)} rules, stored on this phone",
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

    private fun <T> LinearLayout.choices(
        options: List<T>,
        selected: T,
        title: (T) -> String,
        detail: (T) -> String,
        picked: (T) -> Unit,
    ) {
        val group = RadioGroup(context)
        for ((index, option) in options.withIndex()) {
            val radio = RadioButton(context)
            radio.id = index + 1
            radio.text = "${title(option)}\n${detail(option)}"
            radio.setTextColor(context.getColor(R.color.ink))
            radio.setPadding(0, context.dp(6), 0, context.dp(6))
            group.addView(radio)
        }
        group.check(options.indexOf(selected) + 1)
        group.setOnCheckedChangeListener { _, id -> options.getOrNull(id - 1)?.let(picked) }
        addView(group)
    }

    private fun LinearLayout.toggle(title: String, detail: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
        val box = CheckBox(context)
        box.text = "$title\n$detail"
        box.isChecked = checked
        box.setTextColor(context.getColor(R.color.ink))
        box.setPadding(0, context.dp(8), 0, context.dp(4))
        box.setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        addView(box)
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
        if (rules.isEmpty()) myRules.text("None yet.", 14f, color = R.color.ink_secondary, top = 8)
        for ((name, allow) in rules.sortedBy { it.first }) {
            myRules.text("${if (allow) "Allowed" else "Blocked"}: $name", 15f, top = 10)
            myRules.button("Remove", top = 6) { saveRule(name, null) }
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
