package com.sakinijino.booth

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import kotlin.concurrent.thread

class BoothApplication : Application() {
    internal val updates by lazy { AppUpdates(this) }

    override fun onCreate() {
        super.onCreate()
        Booth.init(this)
    }
}

enum class Phase { IDLE, CHECKING, CONNECTING, LIVE, RECONNECTING, STOPPING, DEMO, ERROR }

interface AstListener {
    fun onStarted()
    fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int)
    fun onReconnecting(attempt: Int, delayMs: Long)
    fun onError(message: String)
    fun onFinished()
}

/** Process-wide session shared by the activity, projection service and overlay. Mutated on main. */
object Booth {
    private lateinit var app: Application
    private lateinit var store: ConfigStore
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var overlay: CaptionOverlay? = null
    private var client: AstClient? = null
    private var transcript = Transcript()
    private var detail = ""
    private var demo: Handler? = null

    var config = BoothConfig()
        private set
    var phase = Phase.IDLE
        private set
    var captureResult: String? = null
        private set
    var heardAudio = false
        private set
    var silent = false
        private set
    val active get() = phase != Phase.IDLE && phase != Phase.ERROR
    val entries get() = transcript.entries
    val overlayVisible get() = overlay != null
    val status get() = when (phase) {
        Phase.IDLE -> "待机中"
        Phase.CHECKING -> if (heardAudio) "已检测到声音" else "等待播放"
        Phase.CONNECTING -> "正在连接"
        Phase.LIVE -> if (silent) "没有收到声音，请播放媒体或检查应用是否允许采集。" else "翻译中"
        Phase.STOPPING -> "收尾中"
        Phase.DEMO -> "离线演示"
        Phase.RECONNECTING, Phase.ERROR -> detail
    }

    internal fun init(application: Application) {
        app = application
        store = ConfigStore(app)
        try {
            config = store.load()
        } catch (_: Exception) {
            end("无法读取本机密钥，请在设置中重新填写。")
        }
    }

    fun listen(callback: () -> Unit): () -> Unit {
        listeners.add(callback)
        callback()
        return { listeners.remove(callback) }
    }

    private fun publish() = listeners.toList().forEach { it() }

    fun save(config: BoothConfig) {
        require(config.volume in 0..150 && config.source != config.target)
        store.save(this.config, config)
        this.config = config
        setVolume(config.volume)
        if (phase == Phase.ERROR && config.ready) phase = Phase.IDLE
        publish()
    }

    fun setVolume(percent: Int) {
        client?.setVolume(percent.coerceIn(0, 150))
    }

    fun showOverlay(visible: Boolean): Boolean {
        if (visible == overlayVisible) return true
        if (visible) {
            if (!Settings.canDrawOverlays(app)) return false
            try {
                overlay = CaptionOverlay(app).also { it.show() }
            } catch (_: Exception) {
                return false
            }
        } else {
            hideOverlay()
        }
        app.getSharedPreferences("caption_panel", 0).edit().putBoolean("enabled", visible).apply()
        publish()
        return true
    }

    private fun hideOverlay() {
        val panel = overlay
        overlay = null
        panel?.hide()
    }

    private fun begin(next: Phase) {
        check(!active)
        if (next != Phase.CHECKING) transcript = Transcript()
        heardAudio = false
        captureResult = null
        phase = next
        silent = false
        if (app.getSharedPreferences("caption_panel", 0).getBoolean("enabled", true)) showOverlay(true)
        publish()
    }

    fun beginCheck() = begin(Phase.CHECKING)

    fun detectedPlayback() {
        if (phase == Phase.CHECKING && !heardAudio) {
            heardAudio = true
            publish()
        }
    }

    fun startDemo() {
        if (active) return
        val timer = Handler(Looper.getMainLooper())
        demo = timer
        begin(Phase.DEMO)
        thread(name = "Booth demo") {
            val events = runCatching {
                app.assets.open("harvard_en_zh_s2s.jsonl").bufferedReader().useLines { readDemo(it) }
            }.getOrNull()
            timer.post {
                if (timer !== demo) return@post
                if (events.isNullOrEmpty()) return@post end("无法加载离线字幕样本。")
                val start = SystemClock.uptimeMillis() - events.first().time
                for (event in events) {
                    timer.postAtTime({
                        transcript.append(event.source, event.final, event.text, event.start, event.end)
                        publish()
                    }, start + event.time)
                }
                timer.postAtTime({ end(null) }, start + events.last().time + 1800)
            }
        }
    }

    fun beginLive(onEnd: (String?) -> Unit): AstClient {
        begin(Phase.CONNECTING)
        val listener = object : AstListener {
            // Late callbacks from a revoked/replaced projection cannot modify the next transcript.
            private fun post(action: () -> Unit) {
                main.post { if (client === session) action() }
            }
            lateinit var session: AstClient
            override fun onStarted() = post {
                if (phase == Phase.STOPPING) return@post
                phase = Phase.LIVE
                publish()
            }
            override fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int) = post {
                transcript.append(source, final, text, startMs, endMs)
                publish()
            }
            override fun onReconnecting(attempt: Int, delayMs: Long) = post {
                if (phase == Phase.STOPPING) return@post
                if (phase == Phase.LIVE) transcript.reconnect()
                phase = Phase.RECONNECTING
                detail = "连接中断，将在 ${delayMs / 1000.0} 秒后进行第 $attempt 次重试。"
                publish()
            }
            override fun onError(message: String) = post { onEnd(message) }
            override fun onFinished() = post { onEnd(null) }
        }
        return AstClient(config, listener).also { listener.session = it; client = it }
    }

    fun setSilent(silent: Boolean) {
        this.silent = silent
        publish()
    }

    fun stop() {
        if (phase == Phase.DEMO) end(null)
        else if (active && phase != Phase.STOPPING) CaptureService.stop(app)
    }

    fun stopping() {
        phase = Phase.STOPPING
        silent = false
        publish()
    }

    fun end(error: String?) {
        demo?.removeCallbacksAndMessages(null)
        demo = null
        client = null
        hideOverlay()
        if (phase == Phase.CHECKING && error == null) {
            captureResult = if (heardAudio) "检测成功，Booth 收到了播放音频。"
                else "未检测到声音，请确认正在播放媒体，且应用允许采集。"
        }
        phase = if (error == null) Phase.IDLE else Phase.ERROR
        silent = false
        detail = error.orEmpty()
        publish()
    }

    fun clear() {
        if (active) return
        transcript = Transcript()
        publish()
    }

    fun export(format: String) = transcript.export(format, config.showSource)
}
