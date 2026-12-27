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
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
                val captions = find(if (Booth.overlayVisible) "关闭浮动字幕" else "开启浮动字幕")
                assertTrue(gear.width >= (48 * app.resources.displayMetrics.density).toInt())
                assertEquals(gear.width, captions.width)
                assertEquals(gear.height, captions.height)
                assertEquals(Booth.overlayVisible, captions.isSelected)
                assertEquals(captions.contentDescription, captions.tooltipText)
                val gearPosition = IntArray(2).also(gear::getLocationInWindow)
                val captionsPosition = IntArray(2).also(captions::getLocationInWindow)
                assertEquals(gearPosition[1], captionsPosition[1])
                assertEquals(gearPosition[0], captionsPosition[0] + captions.width)
                assertTrue(gear.performClick())
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue(find("外观").isEnabled)
                assertTrue(find("翻译服务设置").isEnabled)
                assertTrue(find("检测系统音频").isEnabled)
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
            val client = Booth.beginLive { Booth.end(it) }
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

    @Test fun demoStopsWithExportableCaptionsAndReleasesOverlay() {
        assumeTrue(onMain { !Booth.active && Booth.entries.isEmpty() && !Booth.overlayVisible })
        val translated = CountDownLatch(1)
        val unsubscribe = onMain {
            Booth.listen {
                if (Booth.entries.firstOrNull()?.translationFinal == true) translated.countDown()
            }
        }
        try {
            onMain {
                Booth.startDemo()
                assertEquals(Phase.DEMO, Booth.phase)
                assertTrue(Booth.active)
                assertEquals(Settings.canDrawOverlays(app), Booth.overlayVisible)
                if (Booth.overlayVisible) {
                    Booth.showOverlay(false)
                    assertFalse(panelAttached())
                    assertTrue(Booth.showOverlay(true))
                }
            }
            assertTrue("First translation did not finish", translated.await(12, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(Settings.canDrawOverlays(app), panelAttached())
                Booth.stop()
                assertEquals(Phase.IDLE, Booth.phase)
                assertFalse(Booth.active)
                assertFalse(Booth.overlayVisible)
                assertFalse(panelAttached())
                val source = "The birch canoe slid on the smooth planks."
                val translation = "桦木独木舟在光滑的木板上滑动。"
                val txt = Booth.export("txt")
                assertTrue(txt.contains(translation))
                assertEquals(Booth.config.showSource, txt.contains(source))
                val srt = Booth.export("srt")
                assertTrue(srt.startsWith("1\n00:00:00,432 --> 00:00:03,152\n"))
                assertTrue(srt.contains(translation))
                val row = JSONArray(Booth.export("json")).getJSONObject(0)
                assertEquals(translation, row.getString("translation"))
                assertEquals(Booth.config.showSource, row.has("source"))
                assertEquals(432, row.getInt("start_ms"))
                assertEquals(3152, row.getInt("end_ms"))
                Booth.clear()
                assertTrue(Booth.entries.isEmpty())
                assertTrue(Booth.export("txt").isEmpty())
            }
        } finally {
            onMain {
                unsubscribe()
                if (Booth.phase == Phase.DEMO) Booth.stop()
                if (!Booth.active) Booth.clear()
            }
        }
    }

    private fun panelAttached() = WindowInspector.getGlobalWindowViews().any { view ->
        (view.layoutParams as? WindowManager.LayoutParams)?.type ==
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && view.isAttachedToWindow
    }
}
