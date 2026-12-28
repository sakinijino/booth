package com.sakinijino.booth

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal fun Context.dip(n: Int) = (resources.displayMetrics.density * n).roundToInt()
internal fun Context.rounded(color: Int, radius: Int, stroke: Int? = null) =
    GradientDrawable().apply {
        cornerRadius = dip(radius).toFloat()
        setColor(color)
        if (stroke != null) setStroke(dip(1), stroke)
    }

internal fun View.paddingDp(horizontal: Int, vertical: Int = horizontal) {
    val x = context.dip(horizontal)
    val y = context.dip(vertical)
    setPadding(x, y, x, y)
}

internal fun LinearLayout.put(v: View, w: Int = MATCH, h: Int = WRAP, weight: Float = 0f, top: Int = 0) {
    fun size(n: Int) = if (n > 0) context.dip(n) else n
    addView(v, LinearLayout.LayoutParams(size(w), size(h), weight).apply { topMargin = context.dip(top) })
}

internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun LinearLayout.card(ink: Ink) {
    background = context.rounded(ink.surface, 18, ink.line)
    elevation = context.dip(1).toFloat()
    clipToOutline = true
}

internal fun MainActivity.label(value: String, size: Int, color: Int = ink.text, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        setLineSpacing(0f, 1.12f)
    }

internal fun MainActivity.appName(size: Int = 30) = label(getString(R.string.app_name), size).apply {
    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    letterSpacing = -1f / 30f
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

// Keep the preferred accessibility scale where it fits, reducing only short, bounded labels.
internal fun TextView.fitSingleLine(minDp: Int) {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    val min = context.dip(minDp)
    val max = textSize.roundToInt()
    if (max > min) setAutoSizeTextTypeUniformWithConfiguration(min, max, 1, TypedValue.COMPLEX_UNIT_PX)
}

internal fun View.visible(show: Boolean) { visibility = if (show) View.VISIBLE else View.GONE }

internal fun MainActivity.headerButton(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
    setImageResource(icon)
    scaleType = ImageView.ScaleType.CENTER
    setPadding(0, 0, 0, 0)
    contentDescription = label
    tooltipText = label
    val selected = intArrayOf(android.R.attr.state_selected)
    imageTintList = ColorStateList(arrayOf(selected, intArrayOf()), intArrayOf(ink.teal, ink.text))
    val surface = StateListDrawable().apply {
        addState(selected, InsetDrawable(context.rounded(ink.soft, 20), context.dip(4)))
        addState(intArrayOf(), context.rounded(Color.TRANSPARENT, 24))
    }
    background = RippleDrawable(ColorStateList.valueOf(ink.ripple), surface, context.rounded(Color.WHITE, 24))
    setOnClickListener { onClick() }
}

internal class Action(
    host: MainActivity,
    title: String,
    icon: Int = 0,
    size: Int = 14,
    endIcon: Boolean = false,
    onClick: () -> Unit,
) : LinearLayout(host) {
    private val ink = host.ink
    private val glyph = ImageView(host)
    private val caption = host.label(title, size, bold = true)
    private var currentIcon = 0

    init {
        gravity = Gravity.CENTER
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setOnClickListener { onClick() }
        minimumHeight = context.dip(44)
        caption.apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            visible(title.isNotEmpty())
        }
        val gap = if (icon != 0 && title.isNotEmpty()) context.dip(7) else 0
        if (endIcon) {
            put(caption, WRAP)
            put(glyph, 16, 16)
            caption.setPadding(0, 0, gap, 0)
        } else {
            put(glyph, 19, 19)
            put(caption, WRAP)
            caption.setPadding(gap, 0, 0, 0)
        }
        update(title, icon)
        style()
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    fun fitCaption() = caption.fitSingleLine(12)

    fun update(title: String, icon: Int = currentIcon) {
        if (caption.text != title) caption.text = title
        if (title.isNotEmpty()) contentDescription = title
        if (currentIcon != icon) {
            glyph.setImageResource(icon)
            currentIcon = icon
        }
        glyph.visible(icon != 0)
    }

    fun style(fg: Int = ink.secondary, bg: Int = Color.TRANSPARENT, radius: Int = 12, border: Boolean = false) {
        glyph.setColorFilter(fg)
        caption.setTextColor(fg)
        background = RippleDrawable(
            ColorStateList.valueOf(ink.ripple),
            context.rounded(bg, radius, if (border) ink.line else null),
            context.rounded(Color.WHITE, radius),
        )
    }

    fun available(enabled: Boolean, dim: Boolean = true) {
        isEnabled = enabled
        alpha = if (enabled || !dim) 1f else .45f
    }
}
