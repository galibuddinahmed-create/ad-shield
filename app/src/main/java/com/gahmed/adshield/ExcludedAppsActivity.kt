package com.gahmed.adshield

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import kotlin.concurrent.thread

class ExcludedAppsActivity : Activity() {
    private class AppEntry(val label: String, val packageName: String)

    private lateinit var search: EditText
    private lateinit var statusText: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: AppAdapter
    private var allApps: List<AppEntry> = emptyList()
    private var changed = false

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.withThemeMode())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(14), dp(18), 0)
        setContentView(root)
        root.padForSystemBars()

        root.topBar("Excluded apps") { finish() }
        root.text(
            "Traffic from switched-on apps goes straight out, bypassing Ad Shield.",
            13.5f, color = R.color.ink_secondary, top = 2,
        )

        search = root.searchPill("Search apps", top = 10) { filter() }

        statusText = root.text("Loading apps…", 14.5f, color = R.color.ink_secondary, top = 20).apply {
            gravity = Gravity.CENTER
        }
        adapter = AppAdapter()
        listView = ListView(this).apply {
            divider = ColorDrawable(getColor(R.color.outline))
            dividerHeight = dp(1)
            setPadding(0, dp(6), 0, dp(24))
            clipToPadding = false
            emptyView = statusText
            setOnItemClickListener { _, _, position, _ ->
                this@ExcludedAppsActivity.adapter.getItem(position)?.let { toggle(it) }
            }
        }
        listView.adapter = adapter
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        params.topMargin = dp(8)
        root.addView(listView, params)

        loadApps()
    }

    override fun onPause() {
        super.onPause()
        if (changed) {
            changed = false
            if (app.store.enabled) ShieldService.send(this, ShieldService.ACTION_REOPEN)
        }
    }

    private fun loadApps() {
        val pm = packageManager
        val self = packageName
        val excluded = app.store.excludedApps
        thread {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(launcher, 0)
            val seen = HashSet<String>()
            val items = ArrayList<AppEntry>()
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == self || !seen.add(pkg)) continue
                val label = info.loadLabel(pm).toString().ifBlank { pkg }
                items += AppEntry(label, pkg)
            }
            val sorted = items.sortedWith(
                compareByDescending<AppEntry> { it.packageName in excluded }.thenBy { it.label.lowercase() }
            )
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                allApps = sorted
                statusText.text = "No matching apps."
                filter()
            }
        }
    }

    private fun filter() {
        val wanted = search.text.toString().trim().lowercase()
        val shown = if (wanted.isEmpty()) {
            allApps
        } else {
            allApps.filter { wanted in it.label.lowercase() || wanted in it.packageName.lowercase() }
        }
        adapter.setItems(shown)
    }

    private fun toggle(entry: AppEntry) {
        val nowExcluded = entry.packageName !in app.store.excludedApps
        app.store.setExcludedApp(entry.packageName, nowExcluded)
        changed = true
        adapter.notifyDataSetChanged()
    }

    private inner class AppAdapter : ArrayAdapter<AppEntry>(this, 0) {
        private val selectableBg: Int by lazy {
            val tv = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            tv.resourceId
        }

        fun setItems(items: List<AppEntry>) {
            setNotifyOnChange(false)
            clear()
            addAll(items)
            notifyDataSetChanged()
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row: LinearLayout
            val toggle: Switch
            val titleView: TextView
            val pkgView: TextView
            if (convertView == null) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    if (selectableBg != 0) setBackgroundResource(selectableBg)
                }
                val labels = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, dp(12), 0)
                }
                titleView = labels.text(size = 15f, bold = true)
                pkgView = labels.text(size = 12f, color = R.color.ink_secondary, top = 2)
                row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                toggle = Switch(context).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                }
                row.addView(toggle)
                row.tag = Triple(toggle, titleView, pkgView)
            } else {
                row = convertView as LinearLayout
                @Suppress("UNCHECKED_CAST")
                val triple = row.tag as Triple<Switch, TextView, TextView>
                toggle = triple.first
                titleView = triple.second
                pkgView = triple.third
            }

            val entry = getItem(position)!!
            toggle.isChecked = entry.packageName in app.store.excludedApps
            titleView.text = entry.label
            pkgView.text = entry.packageName
            return row
        }
    }
}
