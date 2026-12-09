package com.gahmed.adshield

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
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
    size: Float = 15f,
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

fun LinearLayout.sectionLabel(title: String, top: Int = 20): TextView {
    val view = TextView(context)
    view.text = title.uppercase()
    view.textSize = 11.5f
    view.typeface = Typeface.DEFAULT_BOLD
    view.letterSpacing = 0.08f
    view.setTextColor(context.getColor(R.color.ink_secondary))
    view.setPadding(context.dp(4), context.dp(top), 0, context.dp(6))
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

fun Button.style(primary: Boolean, toneColor: Int? = null) {
    val fill = when {
        toneColor != null -> context.getColor(toneColor)
        primary -> context.getColor(R.color.brand)
        else -> context.getColor(R.color.button_secondary)
    }
    val shape = GradientDrawable().apply {
        cornerRadius = context.dp(24).toFloat()
        setColor(fill)
        if (!primary && toneColor == null) {
            setStroke(context.dp(1), context.getColor(R.color.outline))
        }
    }
    background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), shape, shape)
    setTextColor(context.getColor(if (primary || toneColor != null) R.color.on_status else R.color.ink))
    typeface = if (primary || toneColor != null) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun LinearLayout.button(label: String, top: Int = 8, primary: Boolean = false, onClick: () -> Unit): Button {
    val view = Button(context)
    view.text = label
    view.textSize = 14.5f
    view.isAllCaps = false
    view.stateListAnimator = null
    view.minHeight = context.dp(46)
    view.minimumHeight = context.dp(46)
    view.setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
    view.style(primary)
    view.setOnClickListener { onClick() }
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(view, params)
    return view
}

fun LinearLayout.card(top: Int = 8, paddingH: Int = 16, paddingV: Int = 14): LinearLayout {
    val box = LinearLayout(context)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(context.dp(paddingH), context.dp(paddingV), context.dp(paddingH), context.dp(paddingV))
    box.background = GradientDrawable().apply {
        cornerRadius = context.dp(18).toFloat()
        setColor(context.getColor(R.color.surface))
        setStroke(context.dp(1), context.getColor(R.color.outline))
    }
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(box, params)
    return box
}

fun LinearLayout.hairline(top: Int = 0, bottom: Int = 0) {
    val line = View(context)
    line.setBackgroundColor(context.getColor(R.color.outline))
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1))
    params.topMargin = context.dp(top)
    params.bottomMargin = context.dp(bottom)
    addView(line, params)
}

fun LinearLayout.topBar(
    title: String,
    trailingLabel: String? = null,
    onTrailing: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val row = LinearLayout(context)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.setPadding(0, 0, 0, context.dp(10))

    val backShape = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(context.getColor(R.color.surface))
        setStroke(context.dp(1), context.getColor(R.color.outline))
    }
    val back = ImageView(context).apply {
        setImageResource(R.drawable.ic_back)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.ink))
        contentDescription = "Back"
        setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
        background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), backShape, backShape)
        setOnClickListener { onBack() }
    }
    row.addView(back, LinearLayout.LayoutParams(context.dp(40), context.dp(40)))

    val heading = TextView(context).apply {
        text = title
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(context.getColor(R.color.ink))
        setPadding(context.dp(12), 0, context.dp(8), 0)
    }
    row.addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    if (trailingLabel != null && onTrailing != null) {
        val action = Button(context).apply {
            text = trailingLabel
            textSize = 13f
            isAllCaps = false
            stateListAnimator = null
            minHeight = context.dp(36)
            minimumHeight = context.dp(36)
            minWidth = 0
            minimumWidth = 0
            setPadding(context.dp(14), context.dp(6), context.dp(14), context.dp(6))
            style(primary = false)
            setOnClickListener { onTrailing() }
        }
        row.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    addView(row)
}

fun LinearLayout.navRow(
    iconRes: Int,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
): TextView {
    val mask = GradientDrawable().apply {
        cornerRadius = context.dp(14).toFloat()
        setColor(Color.WHITE)
    }
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
        background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), null, mask)
        setOnClickListener { onClick() }
    }

    val iconBg = GradientDrawable().apply {
        cornerRadius = context.dp(10).toFloat()
        setColor(context.getColor(R.color.brand_soft))
    }
    val icon = ImageView(context).apply {
        setImageResource(iconRes)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.brand))
        setPadding(context.dp(7), context.dp(7), context.dp(7), context.dp(7))
        background = iconBg
    }
    row.addView(icon, LinearLayout.LayoutParams(context.dp(34), context.dp(34)))

    val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(12), 0, context.dp(8), 0)
    }
    textCol.text(title, size = 15.5f, bold = true)
    val subView = textCol.text(subtitle.orEmpty(), size = 13f, color = R.color.ink_secondary, top = 2)
    if (subtitle == null) subView.visibility = View.GONE
    row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    val chevron = ImageView(context).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.ink_secondary))
    }
    row.addView(chevron, LinearLayout.LayoutParams(context.dp(18), context.dp(18)))

    addView(row)
    return subView
}

fun LinearLayout.searchPill(hint: String, top: Int = 10, onChanged: (String) -> Unit): EditText {
    val wrap = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(10))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(22).toFloat()
            setColor(context.getColor(R.color.surface))
            setStroke(context.dp(1), context.getColor(R.color.outline))
        }
    }
    val input = EditText(context).apply {
        this.hint = hint
        textSize = 15f
        background = null
        setPadding(0, 0, 0, 0)
        setTextColor(context.getColor(R.color.ink))
        setHintTextColor(context.getColor(R.color.ink_secondary))
        setSingleLine()
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = onChanged(s?.toString().orEmpty())
        })
    }
    wrap.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(wrap, params)
    return input
}

fun LinearLayout.segmented(
    labels: List<String>,
    selectedIndex: Int,
    top: Int = 12,
    onSelected: (Int) -> Unit,
): (Int) -> Unit {
    val track = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(16).toFloat()
            setColor(context.getColor(R.color.surface_elevated))
            setStroke(context.dp(1), context.getColor(R.color.outline))
        }
    }
    val tabs = ArrayList<TextView>(labels.size)
    var current = selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))

    fun render(active: Int) {
        current = active
        for ((idx, tab) in tabs.withIndex()) {
            val isOn = idx == active
            tab.background = if (isOn) {
                GradientDrawable().apply {
                    cornerRadius = context.dp(12).toFloat()
                    setColor(context.getColor(R.color.surface))
                    setStroke(context.dp(1), context.getColor(R.color.outline))
                }
            } else {
                null
            }
            tab.setTextColor(context.getColor(if (isOn) R.color.ink else R.color.ink_secondary))
            tab.typeface = if (isOn) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    for ((idx, label) in labels.withIndex()) {
        val tab = TextView(context).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(context.dp(6), context.dp(9), context.dp(6), context.dp(9))
            setOnClickListener {
                if (idx != current) {
                    render(idx)
                    onSelected(idx)
                }
            }
        }
        tabs += tab
        track.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
    render(current)

    val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    params.topMargin = context.dp(top)
    addView(track, params)
    return { index ->
        if (index in labels.indices && index != current) render(index)
    }
}

fun <T> LinearLayout.optionList(
    options: List<T>,
    selected: T,
    title: (T) -> String,
    detail: (T) -> String,
    picked: (T) -> Unit,
) {
    var current = selected
    val indicators = ArrayList<FrameLayout>(options.size)

    fun renderIndicators() {
        for ((idx, box) in indicators.withIndex()) {
            val isOn = options[idx] == current
            box.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(context.dp(2), context.getColor(if (isOn) R.color.brand else R.color.ink_secondary))
                setColor(Color.TRANSPARENT)
            }
            box.getChildAt(0).visibility = if (isOn) View.VISIBLE else View.GONE
        }
    }

    val mask = GradientDrawable().apply {
        cornerRadius = context.dp(12).toFloat()
        setColor(Color.WHITE)
    }

    for ((index, option) in options.withIndex()) {
        if (index > 0) hairline(top = 2, bottom = 2)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(2), context.dp(10), context.dp(2), context.dp(10))
            background = RippleDrawable(ColorStateList.valueOf(context.getColor(R.color.ripple)), null, mask)
            setOnClickListener {
                if (option != current) {
                    current = option
                    renderIndicators()
                    picked(option)
                }
            }
        }

        val radio = FrameLayout(context)
        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(context.getColor(R.color.brand))
            }
        }
        val dotLp = FrameLayout.LayoutParams(context.dp(10), context.dp(10), Gravity.CENTER)
        radio.addView(dot, dotLp)
        indicators += radio
        val radioLp = LinearLayout.LayoutParams(context.dp(20), context.dp(20))
        radioLp.marginEnd = context.dp(12)
        row.addView(radio, radioLp)

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.text(title(option), size = 15f, bold = true)
        col.text(detail(option), size = 13f, color = R.color.ink_secondary, top = 2)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(row)
    }
    renderIndicators()
}

fun LinearLayout.switchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(2), context.dp(10), context.dp(2), context.dp(10))
    }
    val col = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, 0, context.dp(12), 0)
    }
    col.text(title, size = 15f, bold = true)
    col.text(detail, size = 13f, color = R.color.ink_secondary, top = 2)
    row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

    val toggle = Switch(context).apply {
        isChecked = checked
        setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
    }
    row.setOnClickListener { toggle.toggle() }
    row.addView(toggle)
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
        column.setPadding(dp(18), dp(14), dp(18), dp(32))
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
