package com.gahmed.adshield

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

class LookupsActivity : Activity() {
    private lateinit var search: EditText
    private lateinit var onlyBlocked: CheckBox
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
        root.setPadding(dp(20), dp(16), dp(20), 0)
        setContentView(root)
        root.padForSystemBars()

        root.topBar("What was blocked") { finish() }
        root.text(
            "Newest first. Tap a name to allow or block it. A change can take 10 seconds to reach apps. This list is never saved.",
            14f, color = R.color.ink_secondary, top = 4,
        )

        search = EditText(this)
        search.hint = "Search"
        search.setSingleLine()
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = rebuild()
        })
        root.addView(search)

        onlyBlocked = CheckBox(this)
        onlyBlocked.text = "Only blocked"
        onlyBlocked.isChecked = true
        onlyBlocked.setOnCheckedChangeListener { _, _ -> rebuild() }
        root.addView(onlyBlocked)
        root.button("Refresh", top = 4) { rebuild() }

        emptyView = root.text("Nothing yet. Use a few apps, then come back.", 15f, color = R.color.ink_secondary, top = 16)
        adapter = LookupAdapter()
        listView = ListView(this).apply {
            divider = ColorDrawable(getColor(R.color.outline))
            dividerHeight = dp(1)
            setPadding(0, dp(8), 0, dp(24))
            clipToPadding = false
            emptyView = this@LookupsActivity.emptyView
            setOnItemClickListener { _, _, position, _ ->
                this@LookupsActivity.adapter.getItem(position)?.let { choose(it.name) }
            }
        }
        listView.adapter = adapter
        val listParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        listParams.topMargin = dp(6)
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
            val nameView: TextView
            val detailView: TextView
            if (convertView == null) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    if (selectableBg != 0) setBackgroundResource(selectableBg)
                }
                nameView = row.text(size = 15f, bold = true)
                detailView = row.text(size = 13f, color = R.color.ink_secondary, top = 2)
                row.tag = nameView to detailView
            } else {
                row = convertView as LinearLayout
                @Suppress("UNCHECKED_CAST")
                val pair = row.tag as Pair<TextView, TextView>
                nameView = pair.first
                detailView = pair.second
            }

            val item = getItem(position)!!
            nameView.text = item.name
            nameView.setTextColor(getColor(if (item.blocked) R.color.problem else R.color.ink))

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
            detailView.text = "${if (item.blocked) "Blocked" else "Allowed"}$why · $ago · ${item.times}×$mine"
            return row
        }
    }

    private companion object {
        val SECOND_LEVEL_TLDS = setOf("co", "com", "org", "net", "edu", "gov", "ac", "sch")
    }
}
