package com.sakinijino.booth

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.RequiresPermission
import java.util.concurrent.Executors

/** A projection grant belongs to exactly one session. Never replay it on service restart. */
class CaptureService : Service() {
    companion object {
        private const val CHANNEL = "translation"
        private const val START = "com.sakinijino.booth.START"
        private const val STOP = "com.sakinijino.booth.STOP"
        private const val PAUSE = "com.sakinijino.booth.PAUSE"
        private const val RESUME = "com.sakinijino.booth.RESUME"
        private const val EXPAND = "com.sakinijino.booth.EXPAND"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, resultCode: Int, data: Intent, checkOnly: Boolean) {
            require(resultCode == Activity.RESULT_OK)
            context.startForegroundService(
                Intent(context, CaptureService::class.java).setAction(START)
                    .putExtra("projection", data).putExtra("checkOnly", checkOnly)
            )
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val notifications by lazy { getSystemService(NotificationManager::class.java)!! }
    private var session: Session? = null

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = session
        if (current != null) {
            // An old or double-tapped notification must not toggle a different session.
            if (intent != null && intent.identifier == current.id) {
                when (intent.action) {
                    STOP -> Booth.stop()
                    PAUSE -> if (Booth.phase != Phase.PAUSED) Booth.togglePause()
                    RESUME -> if (Booth.phase == Phase.PAUSED) Booth.togglePause()
                    EXPAND -> Booth.restoreOverlay()
                }
            }
        } else if (intent?.action == START && !Booth.active) {
            val checkOnly = intent.getBooleanExtra("checkOnly", false)
            val next = Session(checkOnly)
            session = next
            try {
                notifications.createNotificationChannel(
                    NotificationChannel(CHANNEL, "实时翻译", NotificationManager.IMPORTANCE_LOW)
                )
                startForeground(NOTIFICATION_ID, notification(next, paused = !checkOnly),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                val grant = requireNotNull(intent.getParcelableExtra<Intent>("projection"))
                next.start(grant)
            } catch (_: SecurityException) {
                next.end("未获得系统音频授权，请允许录音和屏幕共享后重试。")
            } catch (_: Exception) {
                next.end("无法启动系统音频采集，请重新授权后再试。")
            }
        } else {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        session?.end("翻译服务已停止。")
        super.onDestroy()
    }

    private fun notification(owner: Session, paused: Boolean): Notification {
        val checkOnly = owner.checkOnly
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        fun action(title: String, command: String): Notification.Action {
            val intent = Intent(this, CaptureService::class.java).setAction(command).setIdentifier(owner.id)
            val pending = PendingIntent.getService(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, title, pending).build()
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(when {
                checkOnly -> "Booth · 检测系统音频"
                paused -> "Booth · 翻译已暂停"
                Booth.phase == Phase.RECONNECTING -> "Booth · ${Booth.status}"
                else -> "Booth · 实时翻译"
            })
            .setContentText(when {
                checkOnly -> "仅在本机检测，不保存、不上传"
                Booth.waitingForPlayback -> "未采集音频，播放媒体时自动翻译"
                paused -> "未采集音频，点「继续」开始翻译"
                Booth.phase == Phase.RECONNECTING -> "连接恢复后从当前播放位置继续"
                else -> "正在翻译设备播放的声音，点按查看字幕"
            })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(open)
            .apply {
                if (!checkOnly) {
                    addAction(if (paused) action("继续", RESUME) else action("暂停", PAUSE))
                    if (Settings.canDrawOverlays(this@CaptureService)) addAction(action("展开字幕", EXPAND))
                }
                addAction(action(if (checkOnly) "停止检测" else "结束翻译", STOP))
                if (Build.VERSION.SDK_INT >= 31) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
            }
            .build()
    }

    // A unique identity for each recorder, even when pausing and resuming in the same frame.
    private class Capture(val stream: AstClient?)

    private inner class Session(val checkOnly: Boolean) : MediaProjection.Callback(), SessionControl {
        val id = SystemClock.elapsedRealtimeNanos().toString()
        private var projection: MediaProjection? = null
        private val link = PlaybackLink(this@CaptureService)
        private val network = TranslationNetwork(this@CaptureService, main)
        override val followsPlayback get() = link.watching
        // Keep one audio policy per projection. Only the reader thread touches the recorder.
        private val reader = Executors.newSingleThreadExecutor { Thread(it, "Booth playback capture") }
        private var recorder: AudioRecord? = null
        @Volatile private var current: Capture? = null
        private val timeout = Runnable { end(if (checkOnly) null else "等待尾句超时，翻译已停止。") }

        fun start(grant: Intent) {
            val token = requireNotNull(getSystemService(MediaProjectionManager::class.java)!!
                .getMediaProjection(Activity.RESULT_OK, grant))
            projection = token
            token.registerCallback(this, main)
            if (checkOnly) {
                Booth.beginCheck(this)
                main.postDelayed(timeout, 30_000)
                startCapture(token, null)
            } else {
                // Hold only the projection grant until the first explicit or linked play.
                Booth.beginPaused(this)
                if (Booth.waitingForPlayback) updateNotification(paused = true)
            }
        }

        override fun refreshPlaybackLink() {
            link.watch { playing ->
                if (session === this && projection != null) Booth.playbackChanged(playing)
            }
            if (Booth.phase == Phase.PAUSED) updateNotification(paused = true)
        }

        override fun pause(fromPlayer: Boolean) {
            if (session !== this || checkOnly || current == null) return
            current = null
            network.stop()
            Booth.paused(fromPlayer)
            if (!fromPlayer) link.pause()
            updateNotification(paused = true)
        }

        override fun restart(fromPlayer: Boolean) {
            val token = projection ?: return
            if (session !== this || checkOnly || !Booth.canPause) return
            val resume = Booth.phase == Phase.PAUSED
            val wasReconnecting = Booth.phase == Phase.RECONNECTING
            current = null
            if (resume && !fromPlayer) link.prepareResume()
            startCapture(token, Booth.restartLive(::end), resume && !fromPlayer)
            if (resume || wasReconnecting) updateNotification(paused = false)
        }

        override fun connectionChanged() {
            if (session === this && current != null) updateNotification(paused = false)
        }

        private fun updateNotification(paused: Boolean) {
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            notifications.notify(NOTIFICATION_ID, notification(this, paused))
        }

        private fun startCapture(token: MediaProjection, stream: AstClient?, resume: Boolean = false) {
            val next = Capture(stream)
            current = next
            if (stream != null) network.watch(stream)
            reader.execute {
                try {
                    capture(token, next, resume)
                } catch (_: SecurityException) {
                    failCapture(next, "录音或系统音频授权已失效，请重新授权。")
                } catch (_: Exception) {
                    failCapture(next, "无法读取系统音频，请检查录音权限和设备支持情况后重试。")
                }
            }
        }

        private fun failCapture(capture: Capture, message: String) {
            main.post { if (current === capture) end(message) }
        }

        @RequiresPermission(Manifest.permission.RECORD_AUDIO)
        private fun createRecorder(token: MediaProjection): AudioRecord {
            val mix = AudioPlaybackCaptureConfiguration.Builder(token)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(PlaybackFrames.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
            val minimum = AudioRecord.getMinBufferSize(format.sampleRate, format.channelMask, format.encoding)
            check(minimum > 0)
            return AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(mix)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, PlaybackFrames.BYTES * 4))
                .build()
        }

        private fun capture(token: MediaProjection, capture: Capture, resume: Boolean) {
            if (current !== capture) return
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException()
            }
            val stream = capture.stream
            val input = recorder ?: createRecorder(token).also { recorder = it }
            if (current !== capture) return
            try {
                input.startRecording()
                check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                if (current !== capture) return
                // Failed capture must not start a billable session or resume video on its own.
                stream?.start()
                if (resume) main.post { if (current === capture) link.resume() }
                val frames = PlaybackFrames()
                var heardAudio = false
                var lastRead = SystemClock.elapsedRealtime()
                // Nonblocking reads keep recorder lifetime confined to this thread even on revocation.
                while (current === capture) {
                    val count = input.read(frames.buffer, frames.used, frames.remaining, AudioRecord.READ_NON_BLOCKING)
                    check(count >= 0)
                    if (count == 0) {
                        check(SystemClock.elapsedRealtime() - lastRead < 5_000)
                        SystemClock.sleep(20)
                        continue
                    }
                    lastRead = SystemClock.elapsedRealtime()
                    val pcm = frames.advance(count) ?: continue
                    if (current !== capture) break
                    if (stream == null) {
                        if (!heardAudio && pcm.any { it != 0.toByte() }) {
                            heardAudio = true
                            main.post { if (current === capture) Booth.detectedPlayback() }
                        }
                        continue
                    }
                    frames.silenceChange?.let { silent ->
                        main.post { if (current === capture) Booth.setSilent(silent) }
                    }
                    stream.sendAudio(pcm)
                }
            } finally {
                try {
                    if (input.recordingState == AudioRecord.RECORDSTATE_RECORDING) input.stop()
                } catch (_: RuntimeException) {
                    // Never leave a potentially live recorder attached to a paused session.
                    releaseRecorder()
                    main.post { if (projection != null) end("系统音频未能正常暂停，已结束共享。") }
                }
            }
        }

        private fun releaseRecorder() {
            val input = recorder
            recorder = null
            runCatching { input?.release() }
        }

        override fun onStop() {
            // The system may revoke sharing independently of the app or the notification.
            finish()
        }

        override fun finish() {
            if (session !== this || projection == null) return
            // A paused session still owns the projection and must handle external revocation.
            val client = current?.stream ?: return end(null)
            stopCapture()
            Booth.stopping()
            main.postDelayed(timeout, 5_000)
            client.finish()
        }

        private fun stopCapture() {
            current = null
            network.stop()
            val token = projection
            projection = null
            if (token != null) {
                runCatching { token.unregisterCallback(this) }
                runCatching { token.stop() }
                reader.execute(::releaseRecorder)
            }
            reader.shutdown()
            link.reset()
        }

        fun end(error: String?) {
            if (session !== this) return
            session = null
            main.removeCallbacks(timeout)
            stopCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Booth.end(error)
        }
    }
}
