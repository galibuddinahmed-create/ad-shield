package com.gahmed.adshield

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

inline fun <reified T : Any> Context.systemService(): T = getSystemService(T::class.java) as T

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (e: Exception) {
    false
}

/** Android 15+ draws every app behind the status and navigation bars. */
fun View.padForSystemBars() {
    if (Build.VERSION.SDK_INT < 35) return
    setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()
        )
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    requestApplyInsets()
}

fun LinearLayout.text(
    value: CharSequence = "",
    size: Float = 16f,
    bold: Boolean = false,
    color: Int = R.color.ink,
    top: Int = 0,
): TextView {
    val view = TextView(context)
    view.text = value
    view.textSize = size
    view.setTextColor(context.getColor(color))
    if (bold) view.typeface = Typeface.DEFAULT_BOLD
    view.setPadding(0, context.dp(top), 0, 0)
    addView(view)
    return view
}

/**
 * Setting the same text again still lays out the screen again. Every second, that costs battery and
 * stops the screen ever going idle (screen readers and UI tests need it to).
 */
fun TextView.show(value: String) {
    if (text.toString() != value) text = value
}

fun LinearLayout.button(label: String, top: Int = 8, onClick: () -> Unit): Button {
    val view = Button(context)
    view.text = label
    view.isAllCaps = false
    view.setOnClickListener { onClick() }
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(view, params)
    return view
}

/** A scrolling screen built in code, refreshed every second while it shows. */
abstract class ColumnActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    protected fun buildColumn(): LinearLayout {
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(20), dp(16), dp(20), dp(32))
        val scroll = ScrollView(this)
        scroll.clipToPadding = false
        scroll.addView(column)
        setContentView(scroll)
        scroll.padForSystemBars()
        return column
    }

    protected open fun refresh() {}

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(tick)
        tick.run()
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }
}
