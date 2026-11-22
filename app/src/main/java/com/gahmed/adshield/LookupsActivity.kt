package com.gahmed.adshield

import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout

class LookupsActivity : ColumnActivity() {
    private lateinit var search: EditText
    private lateinit var onlyBlocked: CheckBox
    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = buildColumn()
        column.text("What was blocked", 24f, bold = true)
        column.text(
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
        column.addView(search)

        onlyBlocked = CheckBox(this)
        onlyBlocked.text = "Only blocked"
        onlyBlocked.isChecked = true
        onlyBlocked.setOnCheckedChangeListener { _, _ -> rebuild() }
        column.addView(onlyBlocked)
        column.button("Refresh", top = 0) { rebuild() }

        rows = LinearLayout(this)
        rows.orientation = LinearLayout.VERTICAL
        column.addView(rows)
    }

    // Not redrawn every second, or rows would move under the finger.
    override fun onResume() {
        super.onResume()
        rebuild()
    }

    private fun rebuild() {
        rows.removeAllViews()
        val wanted = search.text.toString().trim().lowercase()
        val allowed = app.store.allowed
        val blocked = app.store.blocked
        val shown = app.stats.recent()
            .filter { (it.blocked || !onlyBlocked.isChecked) && wanted in it.name }
            .take(150)
        if (shown.isEmpty()) {
            rows.text("Nothing yet. Use a few apps, then come back.", 15f, color = R.color.ink_secondary, top = 16)
            return
        }
        for (item in shown) {
            val name = rows.text(item.name, 15f, bold = true, color = if (item.blocked) R.color.problem else R.color.ink, top = 14)
            val mine = when (item.name) {
                in allowed -> " · you allowed it"
                in blocked -> " · you blocked it"
                else -> ""
            }
            val ago = DateUtils.getRelativeTimeSpanString(item.at, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS)
            val more = rows.text(
                "${if (item.blocked) "Blocked" else "Allowed"} · $ago · ${item.times}×$mine",
                13f, color = R.color.ink_secondary,
            )
            name.setOnClickListener { choose(item.name) }
            more.setOnClickListener { choose(item.name) }
        }
    }

    private fun choose(name: String) {
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf("Always allow", "Always block", "Use the normal lists")) { _, which ->
                val allow = when (which) {
                    0 -> true
                    1 -> false
                    else -> null
                }
                app.store.setRule(name, allow)
                app.filters.rulesChanged()
                rebuild()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
