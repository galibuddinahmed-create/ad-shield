package com.gahmed.adshield

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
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

fun Button.style(primary: Boolean) {
    val shape = GradientDrawable().apply {
        cornerRadius = context.dp(12).toFloat()
        if (primary) {
            setColor(context.getColor(R.color.brand))
        } else {
            setColor(context.getColor(R.color.button_secondary))
            setStroke(context.dp(1), context.getColor(R.color.outline))
        }
    }
    background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), shape, shape)
    setTextColor(context.getColor(if (primary) R.color.on_status else R.color.ink))
    typeface = if (primary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
}

fun LinearLayout.button(label: String, top: Int = 8, primary: Boolean = false, onClick: () -> Unit): Button {
    val view = Button(context)
    view.text = label
    view.isAllCaps = false
    view.stateListAnimator = null
    view.minHeight = context.dp(46)
    view.setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
    view.style(primary)
    view.setOnClickListener { onClick() }
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(view, params)
    return view
}

fun LinearLayout.card(top: Int = 14): LinearLayout {
    val box = LinearLayout(context)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
    box.background = GradientDrawable().apply {
        cornerRadius = context.dp(14).toFloat()
        setColor(context.getColor(R.color.surface))
        setStroke(context.dp(1), context.getColor(R.color.outline))
    }
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(box, params)
    return box
}

fun LinearLayout.topBar(title: String, onBack: () -> Unit) {
    val row = LinearLayout(context)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(0, 0, 0, context.dp(6))

    val back = Button(context)
    back.text = "←"
    back.textSize = 18f
    back.isAllCaps = false
    back.stateListAnimator = null
    back.style(primary = false)
    back.setPadding(0, 0, 0, 0)
    back.setOnClickListener { onBack() }
    val backParams = LinearLayout.LayoutParams(context.dp(44), context.dp(40))
    backParams.marginEnd = context.dp(12)
    row.addView(back, backParams)

    val heading = TextView(context)
    heading.text = title
    heading.textSize = 24f
    heading.typeface = Typeface.DEFAULT_BOLD
    heading.setTextColor(context.getColor(R.color.ink))
    row.addView(heading)

    addView(row)
}

fun Context.withThemeMode(): Context {
    val override = when (Store(this).themeMode) {
        ThemeMode.SYSTEM -> return this
        ThemeMode.OLED -> Configuration.UI_MODE_NIGHT_YES
        ThemeMode.LIGHT -> Configuration.UI_MODE_NIGHT_NO
    }
    val config = Configuration(resources.configuration)
    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or override
    return createConfigurationContext(config)
}

/** A scrolling screen built in code, refreshed on state changes and optional polling. */
abstract class ColumnActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val listener = { refresh() }
    private var appliedTheme: ThemeMode? = null
    protected open val pollIntervalMs: Long = 0L

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.withThemeMode())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedTheme = app.store.themeMode
    }

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (pollIntervalMs > 0L) handler.postDelayed(this, pollIntervalMs)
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
        if (appliedTheme != null && app.store.themeMode != appliedTheme) {
            recreate()
            return
        }
        app.addListener(listener)
        handler.removeCallbacks(tick)
        tick.run()
    }

    override fun onPause() {
        app.removeListener(listener)
        handler.removeCallbacks(tick)
        super.onPause()
    }
}
