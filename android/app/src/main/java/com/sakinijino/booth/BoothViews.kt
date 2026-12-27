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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal object Ink {
    val base = 0xfff3f6f5.toInt()
    val text = 0xff182d2a.toInt()
    val secondary = 0xff546c67.toInt()
    val line = 0xffdce8e4.toInt()
    val soft = 0xffe7f5f0.toInt()
    val teal = 0xff007961.toInt()
    val danger = 0xffb54131.toInt()
    val blush = 0xfffff0eb.toInt()
}

internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal fun Context.dip(n: Int) = (resources.displayMetrics.density * n).roundToInt()
internal fun Context.rounded(color: Int, radius: Int, stroke: Boolean = false) =
    GradientDrawable().apply {
        cornerRadius = dip(radius).toFloat()
        setColor(color)
        if (stroke) setStroke(dip(1), Ink.line)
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
internal fun LinearLayout.card() {
    background = context.rounded(Color.WHITE, 18, true)
    elevation = context.dip(1).toFloat()
    clipToOutline = true
}

internal fun Context.label(value: String, size: Int, color: Int = Ink.text, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        setLineSpacing(0f, 1.12f)
    }

internal fun View.visible(show: Boolean) { visibility = if (show) View.VISIBLE else View.GONE }

internal fun Context.headerButton(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
    setImageResource(icon)
    scaleType = ImageView.ScaleType.CENTER
    setPadding(0, 0, 0, 0)
    contentDescription = label
    tooltipText = label
    val selected = intArrayOf(android.R.attr.state_selected)
    imageTintList = ColorStateList(arrayOf(selected, intArrayOf()), intArrayOf(Ink.teal, Ink.text))
    val surface = StateListDrawable().apply {
        addState(selected, InsetDrawable(context.rounded(Ink.soft, 20), context.dip(4)))
        addState(intArrayOf(), context.rounded(Color.TRANSPARENT, 24))
    }
    background = RippleDrawable(ColorStateList.valueOf(0x20182d2a), surface, context.rounded(Color.WHITE, 24))
    setOnClickListener { onClick() }
}

internal class Action(
    context: Context,
    title: String,
    icon: Int = 0,
    size: Int = 14,
    endIcon: Boolean = false,
    onClick: () -> Unit,
) : LinearLayout(context) {
    private val glyph = ImageView(context)
    private val caption = context.label(title, size, bold = true)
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

    fun update(title: String, icon: Int = currentIcon) {
        if (caption.text != title) caption.text = title
        if (title.isNotEmpty()) contentDescription = title
        if (currentIcon != icon) {
            glyph.setImageResource(icon)
            currentIcon = icon
        }
        glyph.visible(icon != 0)
    }

    fun style(fg: Int = Ink.secondary, bg: Int = Color.TRANSPARENT, radius: Int = 12, border: Boolean = false) {
        glyph.setColorFilter(fg)
        caption.setTextColor(fg)
        background = RippleDrawable(
            ColorStateList.valueOf(0x25008870),
            context.rounded(bg, radius, border),
            context.rounded(Color.WHITE, radius),
        )
    }

    fun available(enabled: Boolean, dim: Boolean = true) {
        isEnabled = enabled
        alpha = if (enabled || !dim) 1f else .45f
    }
}
