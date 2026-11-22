package com.gahmed.adshield

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.format.DateUtils
import android.widget.Button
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
    private lateinit var myRules: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = buildColumn()
        column.text("Settings", 24f, bold = true)

        column.text("Notification", 18f, bold = true, top = 18)
        notificationState = column.text(bold = true, top = 4)
        notificationInfo = column.text(size = 14f, color = R.color.ink_secondary, top = 4)
        notificationButton = column.button("Hide notification") {
            if (!Notices.openSwitch(this)) {
                toast("Open your phone's Settings → Apps → Ad Shield → Notifications → Blocking status.")
            }
        }

        column.text("How much to block", 18f, bold = true, top = 18)
        column.choices(Strength.entries, app.store.strength, { it.title }, { it.detail }) {
            app.store.strength = it
            app.filters.strengthChanged()
        }

        column.text("Lookups that aren't blocked", 18f, bold = true, top = 18)
        column.choices(LookupMode.entries, app.store.lookupMode, { it.title }, { it.detail }) {
            app.store.lookupMode = it
            app.resolver.clear()
        }

        column.text("Blocklists", 18f, bold = true, top = 18)
        listInfo = column.text(size = 14f, color = R.color.ink_secondary, top = 4)
        updateButton = column.button("Update now") { app.filters.updateNow() }

        column.text("My rules", 18f, bold = true, top = 18)
        column.button("Add a site to block") { addRule(allow = false) }
        column.button("Add a site to allow", top = 0) { addRule(allow = true) }
        myRules = LinearLayout(this)
        myRules.orientation = LinearLayout.VERTICAL
        column.addView(myRules)

        column.text("Help", 18f, bold = true, top = 18)
        column.button("Copy report") { copyReport() }
        column.text("The report has settings and counts, no site names.", 13f, color = R.color.ink_secondary)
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
            app.store.strength.sources.joinToString(" + ") { it.title },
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
            radio.setPadding(0, context.dp(6), 0, context.dp(6))
            group.addView(radio)
        }
        group.check(options.indexOf(selected) + 1)
        group.setOnCheckedChangeListener { _, id -> options.getOrNull(id - 1)?.let(picked) }
        addView(group)
    }

    private fun addRule(allow: Boolean) {
        val input = EditText(this)
        input.hint = "example.com"
        input.setSingleLine()
        AlertDialog.Builder(this)
            .setTitle(if (allow) "Always allow" else "Always block")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val name = input.text.toString().trim().lowercase()
                    .substringAfter("://").substringBefore('/').substringBefore(':').removePrefix("www.")
                if (RuleList.isDomain(name)) {
                    saveRule(name, allow)
                } else {
                    toast("Type an address like example.com")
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
            myRules.button("Remove", top = 0) { saveRule(name, null) }
        }
    }

    private fun copyReport() {
        val counts = app.stats.counts()
        val underlying = app.upstream.underlying
        val report = listOf(
            "Ad Shield ${packageManager.getPackageInfo(packageName, 0).versionName}",
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, build ${Build.DISPLAY}",
            "enabled=${app.store.enabled} state=${app.state}",
            "other VPN seen now=${NetworkWatch.otherVpnActive(this)} before=${app.store.sawOtherVpn}",
            "hold until=${Date(app.store.holdUntil)} paused until=${Date(app.store.pausedUntil)}",
            "network validated=${underlying?.validated} dns servers=${underlying?.servers?.size} private dns on=${underlying?.privateDns != null}",
            "lookups=${app.store.lookupMode} last route=${app.upstream.lastRoute} last problem=${app.upstream.lastProblem}",
            "strength=${app.store.strength} rules=${app.filters.ruleCount} updated=${Date(app.filters.updatedAt())}",
            "list problem=${app.filters.problem}",
            "today lookups=${counts.lookups} blocked=${counts.blocked}",
            "notification hidden=${Notices.hidden(this)} can alert=${Notices.canAlert(this)}",
            "battery unrestricted=${systemService<PowerManager>().isIgnoringBatteryOptimizations(packageName)}",
        ).joinToString("\n")
        systemService<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("Ad Shield report", report))
        toast("Copied. Paste it to Claude.")
    }
}
