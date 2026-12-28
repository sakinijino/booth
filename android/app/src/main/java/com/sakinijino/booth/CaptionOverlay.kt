package com.sakinijino.booth

import android.app.AppOpsManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import kotlin.math.abs
import kotlin.math.roundToInt

/** A single, non-focusable window. Neither the ball nor a language picker steals player focus. */
internal class CaptionOverlay(context: Context) : ComponentCallbacks {
    private val app = context.applicationContext
    private val ui = if (Build.VERSION.SDK_INT >= 30) {
        val display = app.getSystemService(DisplayManager::class.java)!!.getDisplay(Display.DEFAULT_DISPLAY)
        app.createDisplayContext(display).createWindowContext(LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    } else app
    private val manager = ui.getSystemService(WindowManager::class.java)!!
    private val ops = app.getSystemService(AppOpsManager::class.java)!!
    private val prefs = app.getSharedPreferences("caption_panel", Context.MODE_PRIVATE)
    private var unsubscribe: (() -> Unit)? = null
    private var visible = false
    private var bounds = Point()
    private val panel = CaptionPanel(ui, ::close, { if (visible) resize() })
    private val position = Location("x", "y", .5f, .76f)
    private val dock = Location("ballX", "ballY", 1f, .65f)
    private val location get() = if (panel.minimized) dock else position
    private val params = LayoutParams(
        WRAP, WRAP, LayoutParams.TYPE_APPLICATION_OVERLAY,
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
    private val permissionWatcher = AppOpsManager.OnOpChangedListener { _, _ ->
        panel.post { if (visible && !Settings.canDrawOverlays(app)) close() }
    }

    init {
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> move() }
        panel.dragHandles.forEach { it.setOnTouchListener(Drag()) }
    }

    fun show() {
        if (visible) return
        check(Settings.canDrawOverlays(app))
        resize()
        manager.addView(panel, params)
        visible = true
        try {
            app.registerComponentCallbacks(this)
            ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.packageName, permissionWatcher)
            unsubscribe = Booth.listen(panel::render)
        } catch (e: Exception) {
            hide()
            throw e
        }
    }

    private fun close() { Booth.showOverlay(false) }

    fun restore() {
        if (visible) panel.showCaptions()
    }

    fun hide() {
        if (!visible) return
        visible = false
        unsubscribe?.invoke()
        unsubscribe = null
        app.unregisterComponentCallbacks(this)
        runCatching { ops.stopWatchingMode(permissionWatcher) }
        runCatching { manager.removeViewImmediate(panel) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        panel.post { if (visible) resize() }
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
        panel.fitDisplay(bounds.y)
        params.width = when {
            panel.minimized -> ui.dip(50)
            panel.expanded -> minOf(ui.dip(396), bounds.x - ui.dip(20))
            else -> minOf(ui.dip(620), bounds.x - ui.dip(20))
        }.coerceAtLeast(1)
        params.height = if (panel.minimized) params.width else WRAP
        move(force = true)
    }

    private val rangeX get() = (bounds.x - params.width).coerceAtLeast(1)
    private val rangeY get() = (bounds.y - panel.height).coerceAtLeast(1)

    private fun move(force: Boolean = false) {
        val x = (location.x * rangeX).roundToInt()
        val y = (location.y * rangeY).roundToInt()
        if (!force && params.x == x && params.y == y) return
        params.x = x
        params.y = y
        if (visible) {
            try {
                manager.updateViewLayout(panel, params)
            } catch (_: RuntimeException) {
                panel.post { if (visible) close() }
            }
        }
    }

    private inner class Location(private val keyX: String, private val keyY: String, x: Float, y: Float) {
        var x = prefs.getFloat(keyX, x).coerceIn(0f, 1f)
        var y = prefs.getFloat(keyY, y).coerceIn(0f, 1f)
        fun save() = prefs.edit().putFloat(keyX, x).putFloat(keyY, y).apply()
    }

    // Let Android handle taps, long presses and accessibility. Only take over after the drag threshold.
    private inner class Drag : View.OnTouchListener {
        private val slop = ViewConfiguration.get(ui).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (panel.allowScroll(view)) return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                        val cancel = MotionEvent.obtain(event)
                        cancel.action = MotionEvent.ACTION_CANCEL
                        view.onTouchEvent(cancel)
                        cancel.recycle()
                    }
                    if (dragging) {
                        location.x = ((startX + dx) / rangeX).coerceIn(0f, 1f)
                        location.y = ((startY + dy) / rangeY).coerceIn(0f, 1f)
                        move()
                    }
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> if (dragging) {
                    if (panel.minimized) dock.x = if (dock.x < .5f) 0f else 1f
                    location.save()
                    move()
                }
            }
            return dragging
        }
    }
}
