package com.gahmed.adshield

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateUtils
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

class LookupsActivity : Activity() {
    private lateinit var search: EditText
    private lateinit var onlyBlocked: Switch
    private lateinit var emptyView: TextView
    private lateinit var listView: ListView
    private lateinit var adapter: LookupAdapter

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

        root.topBar("What was blocked", trailingLabel = "Refresh", onTrailing = { rebuild() }) { finish() }
        root.text(
            "Newest first. Tap any domain to allow or block it. Changes take up to 10 seconds to reach apps. Never saved to storage.",
            13f, color = R.color.ink_secondary, top = 2,
        )

        search = root.searchPill("Search domains", top = 10) { rebuild() }

        val filterCard = root.card(top = 10, paddingH = 14, paddingV = 8)
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val filterLabel = TextView(this).apply {
            text = "Only blocked"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(getColor(R.color.ink))
        }
        filterRow.addView(filterLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        onlyBlocked = Switch(this).apply {
            isChecked = true
            setOnCheckedChangeListener { _, _ -> rebuild() }
        }
        filterRow.setOnClickListener { onlyBlocked.toggle() }
        filterRow.addView(onlyBlocked)
        filterCard.addView(filterRow)

        emptyView = root.text("Nothing yet. Use a few apps, then come back.", 14.5f, color = R.color.ink_secondary, top = 20).apply {
            gravity = Gravity.CENTER
        }
        adapter = LookupAdapter()
        listView = ListView(this).apply {
            divider = ColorDrawable(getColor(R.color.outline))
            dividerHeight = dp(1)
            setPadding(0, dp(6), 0, dp(24))
            clipToPadding = false
            emptyView = this@LookupsActivity.emptyView
            setOnItemClickListener { _, _, position, _ ->
                this@LookupsActivity.adapter.getItem(position)?.let { choose(it.name) }
            }
        }
        listView.adapter = adapter
        val listParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        listParams.topMargin = dp(8)
        root.addView(listView, listParams)
    }

    // Not redrawn every second, or rows would move under the finger.
    override fun onResume() {
        super.onResume()
        rebuild()
    }

    private fun rebuild() {
        val wanted = search.text.toString().trim().lowercase()
        val shown = app.stats.recent()
            .filter { (it.blocked || !onlyBlocked.isChecked) && wanted in it.name }
            .take(150)
        adapter.setItems(shown)
    }

    private fun choose(name: String) {
        val parent = parentDomain(name)
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions += "Always allow" to { applyRule(name, true) }
        actions += "Always block" to { applyRule(name, false) }
        if (parent != null) {
            actions += "Always allow $parent" to { applyRule(parent, true) }
        }
        actions += "Use the normal lists" to { applyRule(name, null) }

        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun applyRule(domain: String, allow: Boolean?) {
        app.store.setRule(domain, allow)
        app.filters.rulesChanged()
        rebuild()
    }

    private fun parentDomain(name: String): String? {
        val dot = name.indexOf('.')
        if (dot < 0) return null
        val parent = name.substring(dot + 1)
        val parts = parent.split('.')
        if (parts.size < 2) return null
        if (parts.size == 2 && parts[1].length == 2 && parts[0] in SECOND_LEVEL_TLDS) return null
        return parent
    }

    private class RowViews(
        val dot: View,
        val name: TextView,
        val detail: TextView,
        val count: TextView,
    )

    private inner class LookupAdapter : ArrayAdapter<Lookup>(this, 0) {
        private val selectableBg: Int by lazy {
            val tv = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            tv.resourceId
        }

        fun setItems(items: List<Lookup>) {
            setNotifyOnChange(false)
            clear()
            addAll(items)
            notifyDataSetChanged()
        }

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row: LinearLayout
            val views: RowViews
            if (convertView == null) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    if (selectableBg != 0) setBackgroundResource(selectableBg)
                }
                val dot = View(context)
                val dotLp = LinearLayout.LayoutParams(dp(8), dp(8))
                dotLp.marginEnd = dp(12)
                row.addView(dot, dotLp)

                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val nameView = col.text(size = 15f, bold = true)
                val detailView = col.text(size = 12.5f, color = R.color.ink_secondary, top = 2)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val countView = TextView(context).apply {
                    textSize = 11.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(getColor(R.color.ink_secondary))
                    setPadding(dp(8), dp(3), dp(8), dp(3))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(getColor(R.color.surface_elevated))
                    }
                }
                val countLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                countLp.marginStart = dp(8)
                row.addView(countView, countLp)

                views = RowViews(dot, nameView, detailView, countView)
                row.tag = views
            } else {
                row = convertView as LinearLayout
                views = row.tag as RowViews
            }

            val item = getItem(position)!!
            views.dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(getColor(if (item.blocked) R.color.problem else R.color.good))
            }
            views.name.text = item.name
            views.name.setTextColor(getColor(if (item.blocked) R.color.problem else R.color.ink))

            val custom = app.filters.policy().customRuleFor(item.name)
            val mine = when {
                custom == null -> ""
                custom.second && custom.first == item.name -> " · you allowed it"
                custom.second -> " · allowed via ${custom.first}"
                custom.first == item.name -> " · you blocked it"
                else -> " · blocked via ${custom.first}"
            }
            val why = if (item.blocked && !item.reason.isNullOrEmpty() && custom == null) " (${item.reason})" else ""
            val ago = DateUtils.getRelativeTimeSpanString(item.at, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS)
            views.detail.text = "${if (item.blocked) "Blocked" else "Allowed"}$why · $ago$mine"
            views.count.text = "${item.times}×"
            return row
        }
    }

    private companion object {
        val SECOND_LEVEL_TLDS = setOf("co", "com", "org", "net", "edu", "gov", "ac", "sch")
    }
}
