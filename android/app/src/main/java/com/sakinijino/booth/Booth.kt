package com.sakinijino.booth

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.provider.Settings

class BoothApplication : Application() {
    internal val updates by lazy { AppUpdates(this) }

    override fun onCreate() {
        super.onCreate()
        Booth.init(this)
    }
}

enum class Phase { IDLE, CHECKING, CONNECTING, LIVE, RECONNECTING, PAUSED, STOPPING, ERROR }

/** Main-thread commands bound to the current projection, never a new service start. */
internal interface SessionControl {
    fun pause(fromPlayer: Boolean = false)
    fun restart(fromPlayer: Boolean = false)
    val followsPlayback: Boolean get() = false
    fun refreshPlaybackLink() {}
    fun connectionChanged() {}
    fun finish()
}

internal enum class PauseReason { READY, PLAYER, MANUAL }

interface AstListener {
    fun onStarted()
    fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int)
    /** A null delay waits for an Android route, zero means an immediate connection. */
    fun onReconnecting(attempt: Int, delayMs: Long?, reason: String)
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
    private var waitingForNetwork = false
    private var control: SessionControl? = null

    var config = BoothConfig()
        private set
    var phase = Phase.IDLE
        private set
    internal var pauseReason = PauseReason.READY
        private set
    val waitingForPlayback get() = phase == Phase.PAUSED && pauseReason != PauseReason.MANUAL &&
        control?.followsPlayback == true
    var captureResult: String? = null
        private set
    var heardAudio = false
        private set
    var silent = false
        private set
    val active get() = phase != Phase.IDLE && phase != Phase.ERROR
    private val streaming get() = phase == Phase.LIVE || phase == Phase.CONNECTING || phase == Phase.RECONNECTING
    val canPause get() = streaming || phase == Phase.PAUSED
    val entries get() = transcript.entries
    val overlayVisible get() = overlay != null
    val status get() = when (phase) {
        Phase.IDLE -> "待机中"
        Phase.CHECKING -> if (heardAudio) "已检测到声音" else "等待播放"
        Phase.CONNECTING -> "正在连接"
        Phase.LIVE -> if (silent) "没有收到声音，请播放媒体或检查应用是否允许采集。" else "翻译中"
        Phase.STOPPING -> "收尾中"
        Phase.PAUSED -> if (waitingForPlayback) "等待播放" else "已暂停"
        Phase.RECONNECTING -> if (waitingForNetwork) "等待网络" else "正在重连"
        Phase.ERROR -> detail
    }
    val statusDetail get() = if (phase == Phase.RECONNECTING) detail else status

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
        require(config.volume in 0..150 && supportedPair(config.source, config.target))
        val previous = this.config
        store.save(previous, config)
        this.config = config
        val changeStream = config.source != previous.source || config.target != previous.target ||
            config.mode != previous.mode
        val current = control
        if (streaming && changeStream && current != null) {
            // The AST request fixes both languages and output mode for one connection.
            current.restart()
            return
        }
        if (config.volume != previous.volume) setVolume(config.volume)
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
        publish()
        return true
    }

    fun previewOverlay() = !active && !overlayVisible && showOverlay(true)

    fun restoreOverlay(): Boolean {
        if (!active) return false
        val panel = overlay ?: return showOverlay(true)
        panel.restore()
        return true
    }

    private fun hideOverlay() {
        val panel = overlay
        overlay = null
        panel?.hide()
    }

    private fun begin(next: Phase, control: SessionControl?) {
        check(!active)
        hideOverlay()
        this.control = control
        heardAudio = false
        captureResult = null
        phase = next
        silent = false
        if (!showOverlay(true)) publish()
    }

    internal fun beginCheck(control: SessionControl? = null) = begin(Phase.CHECKING, control)

    internal fun beginPaused(control: SessionControl? = null) {
        check(!active)
        pauseReason = PauseReason.READY
        control?.refreshPlaybackLink()
        begin(Phase.PAUSED, control)
    }

    internal fun setPlaybackLink(enabled: Boolean) {
        PlaybackLink.setEnabled(app, enabled)
        if (canPause) {
            control?.refreshPlaybackLink()
            publish()
        }
    }

    internal fun playbackChanged(playing: Boolean) {
        if (control?.followsPlayback != true) return
        if (playing && waitingForPlayback) control?.restart(fromPlayer = true)
        if (!playing && streaming) control?.pause(fromPlayer = true)
    }

    fun detectedPlayback() {
        if (phase == Phase.CHECKING && !heardAudio) {
            heardAudio = true
            publish()
        }
    }

    fun togglePause() {
        if (phase == Phase.PAUSED) control?.restart()
        else if (streaming) control?.pause()
    }

    internal fun paused(fromPlayer: Boolean) {
        disconnect()
        pauseReason = if (fromPlayer) PauseReason.PLAYER else PauseReason.MANUAL
        phase = Phase.PAUSED
        silent = false
        publish()
    }

    internal fun restartLive(onEnd: (String?) -> Unit): AstClient {
        check(canPause)
        disconnect()
        // Opening the paused controls and dismissing them must not discard the last captions.
        if (phase == Phase.PAUSED && pauseReason == PauseReason.READY) transcript = Transcript()
        else transcript.reconnect()
        phase = Phase.CONNECTING
        silent = false
        return newStream(onEnd).also { publish() }
    }

    private fun disconnect() {
        client?.close()
        client = null
    }

    private fun newStream(onEnd: (String?) -> Unit): AstClient {
        val listener = object : AstListener {
            // Late callbacks from a revoked/replaced projection cannot modify the next transcript.
            private fun post(action: () -> Unit) {
                main.post { if (client === session) action() }
            }
            lateinit var session: AstClient
            override fun onStarted() = post {
                if (phase == Phase.STOPPING) return@post
                val restored = phase == Phase.RECONNECTING
                phase = Phase.LIVE
                if (restored) control?.connectionChanged()
                publish()
            }
            override fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int) = post {
                transcript.append(source, final, text, startMs, endMs)
                publish()
            }
            override fun onReconnecting(attempt: Int, delayMs: Long?, reason: String) = post {
                if (phase == Phase.STOPPING) return@post
                if (phase == Phase.LIVE) transcript.reconnect()
                val changed = phase != Phase.RECONNECTING || waitingForNetwork != (delayMs == null)
                waitingForNetwork = delayMs == null
                phase = Phase.RECONNECTING
                detail = if (delayMs == null || delayMs == 0L) reason
                    else "$reason\n\n将在 ${delayMs / 1000.0} 秒后进行第 $attempt 次重试。"
                if (changed) control?.connectionChanged()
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
        if (active && phase != Phase.STOPPING) control?.finish()
    }

    fun stopping() {
        phase = Phase.STOPPING
        silent = false
        publish()
    }

    fun end(error: String?) {
        control = null
        disconnect()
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
