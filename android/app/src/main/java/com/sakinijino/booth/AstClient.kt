package com.sakinijino.booth

import android.os.Handler
import android.os.Looper
import com.google.protobuf.InvalidProtocolBufferException
import data.speech.ast.AstService.TranslateResponse
import data.speech.event.Events.Type
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLPeerUnverifiedException

/** One logical translation run. All socket/session state is owned by one short-lived worker. */
class AstClient(
    private val config: BoothConfig,
    private val listener: AstListener,
    private val sockets: WebSocket.Factory? = null,
    private val probe: Boolean = false,
) {
    companion object {
        private const val BACKLOG = 5_000 / PlaybackFrames.FRAME_MS
        private val http by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        /** A real, cancellable StartSession handshake without opening any audio devices. */
        fun testConnection(config: BoothConfig, callback: (String?) -> Unit): () -> Unit {
            val main = Handler(Looper.getMainLooper())
            val canceled = AtomicBoolean()
            val client = AstClient(config, object : AstListener {
                fun result(error: String?) {
                    main.post { if (!canceled.get()) callback(error) }
                }
                override fun onError(message: String) = result(message)
                override fun onFinished() = result(null)
                override fun onStarted() = Unit
                override fun onReconnecting(attempt: Int, delayMs: Long?, reason: String) = Unit
                override fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int) = Unit
            }, probe = true)
            client.start()
            return {
                canceled.set(true)
                client.close()
            }
        }
    }

    private val worker = ScheduledThreadPoolExecutor(1, { task -> Thread(task, "Booth-AST") },
        ThreadPoolExecutor.DiscardPolicy()).apply {
        executeExistingDelayedTasksAfterShutdownPolicy = false
        removeOnCancelPolicy = true
    }
    @Volatile private var player: SpeechPlayer? = null
    @Volatile private var volume = config.volume
    private val backlog = ArrayDeque<ByteArray>()
    private var socket: WebSocket? = null
    private var deadline: ScheduledFuture<*>? = null
    private var logId: String? = null
    private var sessionId = ""
    private var attempt = 0
    private var liveSince: Long? = null
    private var online = true
    @Volatile private var recovering = false
    @Volatile private var stopRequested = false
    private var finishing = false
    private var started = false

    fun start() = worker.execute {
        if (started || stopRequested || worker.isShutdown) return@execute
        started = true
        when {
            !config.ready -> complete("请先填写完整的 API 凭据和资源 ID")
            !supportedPair(config.source, config.target) -> complete("请选择两种不同的语言，其中一种须为中文或英语。")
            !online -> lost("当前没有可用网络")
            else -> connect()
        }
    }

    internal fun networkChanged(available: Boolean, switched: Boolean = false) = worker.execute {
        if (stopRequested || worker.isShutdown || probe || finishing) return@execute
        val wasOnline = online
        online = available
        if (!started) return@execute
        // Reset backoff on a new route, even if the old socket was still handshaking.
        if (switched) attempt = 0
        when {
            !available && wasOnline -> lost("网络连接已断开")
            available && switched && socket != null -> lost("正在切换网络")
            available && recovering && socket == null -> {
                // Cancel a pending retry before waking so a late timer cannot create a second stream.
                deadline?.cancel(false)
                listener.onReconnecting(attempt, 0, "网络已恢复，正在重新连接翻译服务。")
                connect()
            }
        }
    }

    fun setVolume(percent: Int) {
        volume = percent
        player?.setVolume(percent)
    }

    fun sendAudio(pcm: ByteArray) {
        if (probe || stopRequested || recovering || worker.isShutdown || pcm.size != PlaybackFrames.BYTES) return
        val chunk = pcm.copyOf() // capture may immediately reuse its read buffer
        worker.execute {
            if (!started || recovering || finishing || worker.isShutdown) return@execute
            // Preserve opening words only on the first handshake. Never replay an outage.
            if (backlog.size >= BACKLOG) backlog.removeFirst()
            backlog.addLast(chunk)
            flushAudio()
        }
    }

    private fun flushAudio() {
        val ws = socket ?: return
        if (liveSince == null) return
        while (!stopRequested && backlog.isNotEmpty()) {
            val task = AstProtocol.task(sessionId, backlog.first)
            if (ws.queueSize() >= BACKLOG * task.size.toLong() || !ws.send(task)) {
                lost("音频上传中断，请检查网络")
                return
            }
            backlog.removeFirst()
        }
    }

    /** Stop accepting audio but continue receiving final captions and speech. */
    fun finish() {
        stopRequested = true
        worker.execute {
            if (finishing || worker.isShutdown) return@execute
            finishing = true
            deadline?.cancel(false)
            if (liveSince == null || socket?.send(AstProtocol.finish(sessionId)) != true) {
                complete()
            } else {
                deadline = worker.schedule({ complete() }, 5, TimeUnit.SECONDS)
            }
        }
    }

    /** Forced teardown, including a pending handshake, retry timer or playback. */
    fun close() {
        stopRequested = true
        // Don't wait for queued network events to finish before silencing translated speech.
        player?.close()
        worker.execute { complete(notify = false) }
    }

    private fun connect() {
        if (stopRequested || !online || socket != null) return
        logId = null
        sessionId = UUID.randomUUID().toString()
        try {
            socket = (sockets ?: http).newWebSocket(AstProtocol.handshake(config), events)
            handshakeTimeout()
        } catch (_: IllegalArgumentException) {
            complete("API 凭据或资源 ID 包含无效字符")
        }
    }

    private fun handshakeTimeout() {
        deadline?.cancel(false)
        deadline = worker.schedule({ lost("连接超时，请检查网络后重试") }, 10, TimeUnit.SECONDS)
    }

    // Callbacks for an old socket can race a new handshake or a manual stop.
    private fun dispatch(ws: WebSocket, handle: () -> Unit) = worker.execute {
        if (ws === socket) handle()
    }

    private val events = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = dispatch(webSocket) {
            if (stopRequested) return@dispatch
            logId = response.header("X-Tt-Logid")
            handshakeTimeout()
            val start = try {
                AstProtocol.start(sessionId, config)
            } catch (_: IllegalArgumentException) {
                return@dispatch complete("请在设置中检查英译中术语。")
            }
            if (!webSocket.send(start)) lost("翻译会话启动失败")
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = dispatch(webSocket) {
            try {
                receive(TranslateResponse.parseFrom(bytes.toByteArray()))
            } catch (_: InvalidProtocolBufferException) {
                complete("翻译服务返回了无效的消息")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = dispatch(webSocket) {
            lost("服务器已断开连接（$code）")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dispatch(webSocket) {
            if (response != null) logId = response.header("X-Tt-Logid")
            val status = response?.code ?: 0
            when {
                status == 408 || status == 425 || status == 429 -> lost("翻译服务暂时不可用（HTTP $status）")
                status in 400..499 -> complete("连接被拒绝（HTTP $status），请检查 API 凭据和资源 ID")
                t is SSLPeerUnverifiedException || generateSequence(t) { it.cause }.any { it is CertificateException } ->
                    complete("无法验证安全连接，请检查网络和系统时间")
                t is UnknownHostException -> lost("无法解析服务地址，请检查网络")
                t is SocketTimeoutException -> lost("连接超时，请检查网络后重试")
                else -> lost(if (status >= 500) "服务暂时不可用（HTTP $status）" else "连接中断，请检查网络")
            }
        }
    }

    private fun receive(frame: TranslateResponse) {
        val type = frame.event
        when {
            type == Type.SessionFailed || type == Type.ConnectionFailed -> {
                val status = frame.responseMeta.statusCode
                val reason = AstProtocol.failure(status)
                if (AstProtocol.retryable(status)) lost(reason) else complete(reason)
            }
            liveSince == null -> {
                if (type != Type.SessionStarted) {
                    complete("翻译服务返回了意外的启动事件（${frame.eventValue}）")
                    return
                }
                deadline?.cancel(false)
                sessionId = frame.responseMeta.sessionID.ifEmpty { sessionId }
                if (probe) {
                    complete()
                    return
                }
                if (stopRequested) return
                if (config.mode == "s2s") {
                    val owner = socket
                    player = SpeechPlayer(volume) {
                        worker.execute {
                            if (socket === owner) complete("无法播放译音，请检查音频设备或切换到仅字幕模式")
                        }
                    }
                    player?.setVolume(volume)
                }
                liveSince = System.nanoTime()
                recovering = false
                listener.onStarted()
                flushAudio()
            }
            else -> when (type) {
                Type.SourceSubtitleResponse, Type.SourceSubtitleEnd,
                Type.TranslationSubtitleResponse, Type.TranslationSubtitleEnd -> listener.onCaption(
                    type == Type.SourceSubtitleResponse || type == Type.SourceSubtitleEnd,
                    type == Type.SourceSubtitleEnd || type == Type.TranslationSubtitleEnd,
                    frame.text, frame.startTime, frame.endTime
                )
                Type.TTSSentenceStart -> player?.beginSentence()
                Type.TTSResponse -> player?.push(frame.data.toByteArray())
                Type.TTSSentenceEnd, Type.TTSEnded -> player?.endSentence()
                Type.SessionFinished, Type.SessionCanceled -> drain()
                else -> Unit // usage, subtitle-start and future events
            }
        }
    }

    private fun lost(reason: String) {
        if (finishing) return drain()
        if (probe) return complete(reason)
        if (stopRequested) return
        val since = liveSince
        if (since != null) {
            // Keep backing off through a succession of short-lived connections.
            if (System.nanoTime() - since >= TimeUnit.SECONDS.toNanos(20)) attempt = 0
        }
        recovering = true
        backlog.clear()
        player?.close()
        player = null
        liveSince = null
        socket?.cancel()
        socket = null
        deadline?.cancel(false)
        if (!online) {
            attempt = 0
            listener.onReconnecting(0, null, "等待网络恢复，届时将从当前播放位置继续。")
            return
        }
        val delay = AstProtocol.retryDelayMs(++attempt)
        listener.onReconnecting(attempt, delay, withLogId(reason))
        deadline = worker.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
    }

    private fun drain() {
        val output = player ?: return complete()
        if (!finishing) deadline = worker.schedule({ complete() }, 15, TimeUnit.SECONDS)
        finishing = true
        socket?.close(1000, null)
        socket = null
        output.drain { worker.execute { complete() } }
    }

    private fun complete(error: String? = null, notify: Boolean = true) {
        if (worker.isShutdown) return
        deadline?.cancel(false)
        if (notify && error == null) socket?.close(1000, null) else socket?.cancel()
        socket = null
        backlog.clear()
        player?.close()
        worker.shutdown()
        if (!notify) return
        if (error != null) listener.onError(withLogId(error))
        else listener.onFinished()
    }

    private fun withLogId(reason: String): String {
        val id = logId?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,96}")) } ?: return reason
        return "$reason · 日志 ID $id"
    }
}
