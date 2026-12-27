package com.sakinijino.booth

import android.app.AppOpsManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** The panel has its own display context so it can outlive a rotated or backgrounded activity. */
class CaptionOverlay(context: Context) : ComponentCallbacks {
    private val app = context.applicationContext
    private val ui = if (Build.VERSION.SDK_INT >= 30) {
        val display = app.getSystemService(DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)
        app.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else app
    private val manager = ui.getSystemService(WindowManager::class.java)!!
    private val ops = app.getSystemService(AppOpsManager::class.java)!!
    private val accent = Color.rgb(133, 230, 201)
    private val secondary = Color.rgb(190, 212, 206)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val prefs = app.getSharedPreferences("caption_panel", Context.MODE_PRIVATE)
    private val sizes = floatArrayOf(17f, 20f, 24f, 28f)
    private var size = prefs.getInt("size", 1).coerceIn(sizes.indices)
    private var horizontal = prefs.getFloat("x", 0.5f)
    private var vertical = prefs.getFloat("y", 0.73f)
    private var unsubscribe: (() -> Unit)? = null
    private var visible = false
    private var following = true
    private var bounds = Point()
    private var bodyHeight = 0
    private val params = LayoutParams(
        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply {
        @Suppress("RtlHardcoded")
        gravity = Gravity.TOP or Gravity.LEFT
        title = "Booth 浮动字幕"
        if (Build.VERSION.SDK_INT >= 30) {
            fitInsetsTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        }
    }

    private val root = LinearLayout(ui)
    private val status = TextView(ui)
    private val captions = TextView(ui)
    private val latest = button("回到最新", "回到最新字幕") { follow() }
    private val body = object : ScrollView(ui) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val limit = minOf(bodyHeight, MeasureSpec.getSize(heightMeasureSpec))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }
    private val permissionWatcher = AppOpsManager.OnOpChangedListener { _, _ ->
        root.post {
            if (visible && !Settings.canDrawOverlays(app)) Booth.showOverlay(false)
        }
    }

    init {
        root.apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply {
                setColor(0xF2112522.toInt())
                setStroke(dp(1), 0x449AE9D4)
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(7), dp(1), dp(7), dp(13))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> position() }
        }

        val header = LinearLayout(ui).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnTouchListener(drag)
        }
        header.addView(waveform(), dp(36), dp(40))
        status.apply {
            setTextColor(accent)
            textSize = 12f
            typeface = medium
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            contentDescription = "拖动标题栏移动浮动字幕"
        }
        header.addView(status, LinearLayout.LayoutParams(0, dp(44), 1f))
        latest.visibility = View.GONE
        latest.setTextColor(accent)
        latest.textSize = 12f
        header.addView(latest, dp(74), dp(44))
        header.addView(button("Aa", "切换字幕字号") {
            size = (size + 1) % sizes.size
            prefs.edit().putInt("size", size).apply()
            captions.textSize = sizes[size]
            if (following) follow()
        }, dp(44), dp(44))
        header.addView(button("×", "关闭浮动字幕") { Booth.showOverlay(false) }.apply {
            textSize = 24f
            typeface = Typeface.DEFAULT
        }, dp(44), dp(44))
        root.addView(header, LayoutParams.MATCH_PARENT, dp(44))

        captions.apply {
            textSize = sizes[size]
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setLineSpacing(dp(2).toFloat(), 1.1f)
            setPadding(dp(10), 0, dp(10), dp(2))
            includeFontPadding = false
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        body.addView(captions, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        body.setOnScrollChangeListener { _, _, y, _, oldY ->
            if (captions.height - y - body.height <= dp(12)) {
                following = true
            } else if (oldY > y) {
                following = false
            }
            latest.visibility = if (following) View.GONE else View.VISIBLE
        }
        root.addView(body, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }

    fun show() {
        if (visible) return
        check(Settings.canDrawOverlays(app)) { "请允许 Booth 显示在其他应用上层。" }
        resize()
        manager.addView(root, params)
        visible = true
        try {
            app.registerComponentCallbacks(this)
            ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.packageName, permissionWatcher)
            unsubscribe = Booth.listen(::render)
        } catch (e: Exception) {
            hide()
            throw e
        }
    }

    fun hide() {
        if (!visible) return
        visible = false
        unsubscribe?.invoke()
        unsubscribe = null
        app.unregisterComponentCallbacks(this)
        runCatching { ops.stopWatchingMode(permissionWatcher) }
        runCatching { manager.removeViewImmediate(root) }
    }

    private fun render() {
        if (!visible) return
        status.text = when {
            Booth.phase == Phase.DEMO -> "Booth · 离线演示"
            Booth.phase == Phase.LIVE && Booth.silent -> "Booth · 未检测到声音"
            Booth.phase == Phase.LIVE -> "Booth · 实时翻译"
            else -> Booth.status
        }
        val bilingual = Booth.config.showSource
        if (Booth.phase == Phase.CHECKING) {
            status.text = "Booth · 本机检测"
            captions.text = if (Booth.heardAudio) "已检测到播放音频" else "请在目标应用播放音频…"
            return
        }
        val entries = Booth.entries.takeLast(30)
        val text = SpannableStringBuilder()
        fun line(value: String, color: Int, scale: Float) {
            if (value.isBlank()) return
            if (text.isNotEmpty()) text.append('\n')
            val start = text.length
            text.append(value.trim())
            text.setSpan(ForegroundColorSpan(color), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(RelativeSizeSpan(scale), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val last = entries.indexOfLast { it.translation.isNotBlank() }
        entries.forEachIndexed { index, entry ->
            if (bilingual) line(entry.source, if (index < last) 0xAABED4CE.toInt() else secondary, 0.75f)
            line(entry.translation, if (index == last) Color.WHITE else secondary, 1f)
        }
        if (text.isEmpty()) {
            line(if (Booth.silent) "请播放支持音频采集的内容" else "等待字幕…", secondary, 0.8f)
        }
        if (text != captions.text) {
            captions.text = text
            if (following) follow()
        }
    }

    private fun follow() {
        following = true
        latest.visibility = View.GONE
        body.post { if (visible && following) body.scrollTo(0, captions.height) }
    }

    private fun button(label: String, description: String, click: () -> Unit) = TextView(ui).apply {
        text = label
        contentDescription = description
        textSize = 16f
        typeface = medium
        gravity = Gravity.CENTER
        setTextColor(secondary)
        background = RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
            GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(20).toFloat() }
        )
        setOnClickListener { click() }
    }

    private fun waveform() = object : View(ui) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            strokeWidth = dp(2).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val bars = intArrayOf(2, 5, 8, 4, 2)
        override fun onDraw(canvas: Canvas) {
            bars.forEachIndexed { i, value ->
                val x = width / 2f + (i - 2) * dp(4)
                canvas.drawLine(x, height / 2f - dp(value), x, height / 2f + dp(value), paint)
            }
        }
    }

    private fun dp(value: Int) = (value * ui.resources.displayMetrics.density).roundToInt()

    override fun onConfigurationChanged(newConfig: Configuration) {
        root.post { if (visible) resize() }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onLowMemory() = Unit

    @Suppress("DEPRECATION")
    private fun resize() {
        bounds = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(params.fitInsetsTypes)
            Point(metrics.bounds.width() - bars.left - bars.right, metrics.bounds.height() - bars.top - bars.bottom)
        } else {
            Point().also { manager.defaultDisplay.getSize(it) }
        }
        params.width = minOf(dp(600), bounds.x - dp(24)).coerceAtLeast(1)
        bodyHeight = minOf(dp(162), bounds.y / 3)
        body.requestLayout()
        position(force = true)
    }

    private fun position(force: Boolean = false) {
        val x = (horizontal * (bounds.x - params.width).coerceAtLeast(0)).roundToInt()
        val y = (vertical * (bounds.y - root.height).coerceAtLeast(0)).roundToInt()
        if (!force && params.x == x && params.y == y) return
        params.x = x
        params.y = y
        if (visible) {
            try {
                manager.updateViewLayout(root, params)
            } catch (_: RuntimeException) {
                root.post { if (visible) Booth.showOverlay(false) }
            }
        }
    }

    private val drag get() = object : View.OnTouchListener {
        private var offsetX = 0f
        private var offsetY = 0f
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    offsetX = event.rawX - params.x
                    offsetY = event.rawY - params.y
                }
                MotionEvent.ACTION_MOVE -> {
                    horizontal = ((event.rawX - offsetX) / (bounds.x - params.width).coerceAtLeast(1)).coerceIn(0f, 1f)
                    vertical = ((event.rawY - offsetY) / (bounds.y - root.height).coerceAtLeast(1)).coerceIn(0f, 1f)
                    position()
                }
                MotionEvent.ACTION_UP -> {
                    prefs.edit().putFloat("x", horizontal).putFloat("y", vertical).apply()
                    view.performClick()
                }
            }
            return true
        }
    }
}
