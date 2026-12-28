package com.sakinijino.booth

import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class BoothSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    // Propagate assertion failures to JUnit without crashing the application's main looper.
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    @Test fun mainActivityLaunchesAndCanRecreate() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
            scenario.onActivity { assertTrue(it.window.decorView.isAttachedToWindow) }
        }
    }

    private fun find(title: String): View {
        fun search(view: View): View? {
            if (!view.isShown) return null
            if (view.contentDescription?.toString()?.substringBefore('，') == title) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) search(view.getChildAt(i))?.let { return it }
            }
            return null
        }
        return checkNotNull(WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull(::search)) { title }
    }

    @Test fun gearOpensSettingsMenuAndUpdatePanelSurvivesRecreation() {
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            onMain {
                val gear = find("设置")
                assertTrue(gear.width >= (48 * app.resources.displayMetrics.density).toInt())
                assertTrue(runCatching { find("开启浮动字幕") }.isFailure)
                assertTrue(runCatching { find("体验离线字幕") }.isFailure)
                assertTrue(gear.performClick())
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue(find("外观").isEnabled)
                assertTrue(find("翻译服务设置").isEnabled)
                assertTrue(find("检测系统音频").isEnabled)
                assertTrue(find("字幕预览").isEnabled)
                assertTrue(find("版本与更新").performClick())
            }
            instrumentation.waitForIdleSync()
            onMain { assertTrue(find("立即检查").isClickable) }
            scenario.recreate()
            instrumentation.waitForIdleSync()
            onMain { assertTrue(find("完成").performClick()) }
        }
    }

    @Test fun appearancePersistsAcrossRecreationDuringAnAudioSession() {
        assumeTrue(onMain { !Booth.active && Booth.entries.isEmpty() && !Booth.overlayVisible })
        val original = Appearance.load(app)
        try {
            Appearance.LIGHT.save(app)
            androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    assertEquals(Ink.LIGHT, it.ink)
                    Booth.beginCheck()
                }
                val hadOverlay = onMain { Booth.overlayVisible }
                Appearance.DARK.save(app)
                scenario.recreate()
                scenario.onActivity {
                    assertEquals(Appearance.DARK, it.appearance)
                    assertEquals(Ink.DARK, it.ink)
                    assertEquals(Phase.CHECKING, Booth.phase)
                    assertEquals(hadOverlay, Booth.overlayVisible)
                    assertTrue(find("设置").performClick())
                }
                instrumentation.waitForIdleSync()
                onMain {
                    assertFalse(find("翻译服务设置").isEnabled)
                    assertTrue(find("外观").isEnabled)
                    assertEquals("外观，深色", find("外观").contentDescription)
                }
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            }
        } finally {
            original.save(app)
            onMain { if (Booth.phase == Phase.CHECKING) Booth.end(null) }
        }
    }

    @Test fun settingsRoundTripWithoutPlaintextCredentials() {
        val file = "session-test-${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(file, Context.MODE_PRIVATE)
        val isolated = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        try {
            val store = ConfigStore(isolated)
            val defaults = store.load()
            assertFalse(defaults.ready)
            val config = BoothConfig(
                appKey = "test-app-${UUID.randomUUID()}", accessKey = "test-access-${UUID.randomUUID()}",
                source = "zh", target = "en", mode = "s2t", volume = 65, showSource = false, autoScroll = false,
            )
            store.save(defaults, config)
            assertTrue(config.ready)
            assertEquals(config, ConfigStore(isolated).load())
            val stored = prefs.all.toString()
            for (key in listOf(config.appKey, config.accessKey)) {
                assertFalse(stored.contains(key))
                assertFalse(config.toString().contains(key))
            }
            assertFalse(prefs.getString("credentials", null).isNullOrBlank())
            val terms = config.copy(enZhTerms = "PrivateTerm\naudio = 音频")
            store.save(config, terms)
            assertEquals(terms, ConfigStore(isolated).load())
            assertFalse(prefs.all.toString().contains("PrivateTerm"))
            val cleared = config.copy(appKey = "", accessKey = "")
            store.save(terms, cleared)
            assertFalse(prefs.contains("credentials"))
            assertEquals(cleared, ConfigStore(isolated).load())
        } finally {
            app.deleteSharedPreferences(file)
        }
    }

    @Test fun captureSessionCanStopDuringConnection() {
        assumeTrue(onMain { !Booth.active && Booth.entries.isEmpty() && !Booth.overlayVisible })
        onMain {
            // Exercise the service's state transitions without a projection grant or network traffic.
            Booth.beginPaused()
            val client = Booth.restartLive { Booth.end(it) }
            try {
                assertEquals(Phase.CONNECTING, Booth.phase)
                assertTrue(Booth.active)
                Booth.stopping()
                assertEquals(Phase.STOPPING, Booth.phase)
                assertTrue(Booth.active)
            } finally {
                client.close()
                Booth.end(null)
            }
            assertEquals(Phase.IDLE, Booth.phase)
            assertFalse(Booth.active)
            assertFalse(Booth.silent)
            assertFalse(Booth.overlayVisible)
            assertFalse(panelAttached())
        }
    }

    @Test fun inAppPreviewAlsoWorksWithoutOverlayPermission() {
        assumeTrue(onMain { !Booth.active && !Booth.overlayVisible })
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.openControls() }
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue(find("原文语言").isEnabled)
                assertTrue(find("联动播放器").isEnabled)
                assertTrue(find("返回字幕").performClick())
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue(find("关闭预览").performClick())
                assertFalse(Booth.active || Booth.overlayVisible)
            }
        }
    }

    @Test fun previewNeverStartsCaptureOrReplacesTranscript() {
        assumeTrue(onMain { !Booth.active && !Booth.overlayVisible })
        val history = onMain { Booth.entries }
        val original = onMain { Booth.config }
        try {
            onMain {
                val allowed = Settings.canDrawOverlays(app)
                assertEquals(allowed, Booth.previewOverlay())
                assertFalse(Booth.active)
                assertEquals(allowed, Booth.overlayVisible)
                assertTrue(history === Booth.entries)
            }
            instrumentation.waitForIdleSync()
            onMain {
                if (Booth.overlayVisible) {
                    assertTrue(panelAttached())
                    assertTrue(find("关闭预览").performClick())
                }
                assertFalse(Booth.active)
                assertFalse(Booth.overlayVisible)
                assertFalse(panelAttached())
                assertEquals(original, Booth.config)
            }
        } finally {
            onMain { Booth.showOverlay(false) }
        }
    }

    @Test fun pauseShowsControlsAndCanBeMinimizedWithoutEndingCapture() {
        assumeTrue(Settings.canDrawOverlays(app))
        assumeTrue(onMain { !Booth.active && !Booth.overlayVisible && Booth.entries.isEmpty() })
        val control = object : SessionControl {
            override fun pause(fromPlayer: Boolean) = Booth.paused(fromPlayer)
            override fun restart(fromPlayer: Boolean) { Booth.restartLive(Booth::end) }
            override fun finish() = Booth.end(null)
        }
        fun click(title: String) {
            instrumentation.waitForIdleSync()
            onMain { assertTrue(find(title).performClick()) }
        }
        val original = onMain { Booth.config }
        try {
            onMain { Booth.beginPaused(control) }
            assertEquals(Phase.PAUSED, onMain { Booth.phase })
            click("交换语言")
            assertEquals(original.target, onMain { Booth.config.source })
            click("返回字幕")
            click("继续翻译")
            assertEquals(Phase.CONNECTING, onMain { Booth.phase })
            click("暂停翻译")
            click("缩成悬浮球")
            assertEquals(Phase.PAUSED, onMain { Booth.phase })
            click("展开悬浮字幕")
            click("继续翻译")
            click("暂停翻译")
            click("结束翻译")
            assertFalse(onMain { Booth.active || panelAttached() })
        } finally {
            onMain {
                if (Booth.active) Booth.end(null)
                if (Booth.config != original) Booth.save(original)
            }
        }
    }

    private fun panelAttached() = WindowInspector.getGlobalWindowViews().any { view ->
        (view.layoutParams as? WindowManager.LayoutParams)?.type ==
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && view.isAttachedToWindow
    }
}
