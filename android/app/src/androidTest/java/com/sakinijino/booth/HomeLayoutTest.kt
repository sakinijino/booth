package com.sakinijino.booth

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeLayoutTest {
    private fun View.visibleViews(): Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@visibleViews)
        val group = this@visibleViews as? ViewGroup ?: return@sequence
        for (i in 0 until group.childCount) yieldAll(group.getChildAt(i).visibleViews())
    }

    private fun View.action(label: String): View = visibleViews().first {
        it.contentDescription?.toString()?.substringBefore('，') == label
    }

    private fun ViewGroup.bounds(view: View) = Rect(0, 0, view.width, view.height).also {
        offsetDescendantRectToMyCoords(view, it)
    }

    // Exercise the same root at several window sizes without changing the device's display.
    private fun MainActivity.home(w: Int, h: Int) = BoothScreen(this).apply {
        render()
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(context.dip(dp), View.MeasureSpec.EXACTLY)
        measure(exact(w), exact(h))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test fun transcriptExpandsAboveFixedBottomAction() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                assumeTrue(Booth.phase == Phase.IDLE && !Booth.overlayVisible)
                for ((width, height) in listOf(320 to 548, 690 to 282, 910 to 750)) {
                    val screen = host.home(width, height)
                    val launch = screen.bounds(screen.action(if (Booth.config.ready) "开始翻译" else "配置翻译服务"))
                    val cache = screen.bounds(screen.visibleViews().filterIsInstance<TranscriptView>().single())
                    assertEquals(cache.left, launch.left)
                    assertEquals(cache.right, launch.right)
                    assertTrue(cache.height() > host.dip(90))
                    assertTrue(cache.bottom < launch.top)
                    assertTrue(launch.height() >= host.dip(48))
                    assertTrue(screen.height - launch.bottom in 0..host.dip(16))
                    assertFalse(screen.visibleViews().filterIsInstance<TextView>().any {
                        it.text == "待机中" || " → " in it.text || "启动后" in it.text
                    })
                }
            }
        }
    }

    @Test fun withoutOverlayBothControlsStayReachable() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                assumeTrue(Booth.phase == Phase.IDLE && !Booth.overlayVisible)
                try {
                    Booth.beginPaused()
                    Booth.showOverlay(false)
                    val screen = host.home(320, 430)
                    val controls = screen.bounds(screen.action("翻译控制"))
                    val end = screen.bounds(screen.action("结束翻译"))
                    assertFalse(Rect.intersects(controls, end))
                    assertEquals(controls.top, end.top)
                    for (button in listOf(controls, end)) {
                        assertTrue(button.width() >= host.dip(100))
                        assertTrue(button.height() >= host.dip(48))
                        assertTrue(button.bottom <= screen.height)
                    }
                } finally {
                    Booth.end(null)
                }
            }
        }
    }

    @Test fun errorDetailsStayOutOfTheTranscriptUntilRequested() {
        val diagnostic = "测试错误 · 日志 ID TEST-HOME"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                assumeTrue(Booth.phase == Phase.IDLE && !Booth.overlayVisible)
                try {
                    Booth.end(diagnostic)
                    val root = host.window.decorView
                    assertFalse(root.visibleViews().filterIsInstance<TextView>().any { diagnostic in it.text })
                    assertTrue(root.action("翻译异常").performClick())
                } finally {
                    Booth.end(null)
                }
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                val dialog = WindowInspector.getGlobalWindowViews().single { view ->
                    view.findViewById<TextView>(android.R.id.message)?.text?.toString() == diagnostic
                }
                assertTrue(dialog.findViewById<View>(android.R.id.button1)?.performClick() == true)
            }
        }
    }
}
