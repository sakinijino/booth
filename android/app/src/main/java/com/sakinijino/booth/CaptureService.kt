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
import kotlin.concurrent.thread

/** A projection grant belongs to exactly one session. Never replay it on service restart. */
class CaptureService : Service() {
    companion object {
        private const val CHANNEL = "translation"
        private const val START = "com.sakinijino.booth.START"
        private const val STOP = "com.sakinijino.booth.STOP"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context, resultCode: Int, data: Intent, checkOnly: Boolean) {
            require(resultCode == Activity.RESULT_OK)
            context.startForegroundService(
                Intent(context, CaptureService::class.java).setAction(START)
                    .putExtra("projection", data).putExtra("checkOnly", checkOnly)
            )
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(STOP))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = session
        if (current != null) {
            if (intent?.action == STOP) current.finish()
        } else if (intent?.action == START && !Booth.active) {
            val checkOnly = intent.getBooleanExtra("checkOnly", false)
            val next = Session(checkOnly)
            session = next
            try {
                startForeground(NOTIFICATION_ID, notification(checkOnly), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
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

    private fun notification(checkOnly: Boolean): Notification {
        getSystemService(NotificationManager::class.java)!!.createNotificationChannel(
            NotificationChannel(CHANNEL, "实时翻译", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (checkOnly) "Booth · 检测系统音频" else "Booth · 实时翻译")
            .setContentText(if (checkOnly) "仅在本机检测，不保存、不上传" else "正在翻译设备播放的声音，点按查看字幕")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (checkOnly) "停止检测" else "停止翻译", stop).build())
            .apply {
                if (Build.VERSION.SDK_INT >= 31) {
                    setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                }
            }
            .build()
    }

    // State transitions and ownership are serialized on main. Only the recorder thread reads capturing.
    private inner class Session(private val checkOnly: Boolean) : MediaProjection.Callback() {
        private var projection: MediaProjection? = null
        private var client: AstClient? = null
        @Volatile private var capturing = false
        private val timeout = Runnable { end(if (checkOnly) null else "等待尾句超时，翻译已停止。") }

        fun start(grant: Intent) {
            val token = requireNotNull(getSystemService(MediaProjectionManager::class.java)!!
                .getMediaProjection(Activity.RESULT_OK, grant))
            projection = token
            token.registerCallback(this, main)
            val stream = if (checkOnly) {
                Booth.beginCheck()
                main.postDelayed(timeout, 30_000)
                null
            } else Booth.beginLive(::end)
            client = stream
            capturing = true
            stream?.start()
            thread(name = "Booth playback capture") {
                try {
                    capture(token, stream)
                } catch (_: SecurityException) {
                    failCapture("录音或系统音频授权已失效，请重新授权。")
                } catch (_: Exception) {
                    failCapture("无法读取系统音频，请检查录音权限和设备支持情况后重试。")
                }
            }
        }

        private fun failCapture(message: String) {
            main.post { if (capturing) end(message) }
        }

        private fun capture(token: MediaProjection, stream: AstClient?) {
            if (!capturing) return
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException()
            }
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
            val recorder = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(mix)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minimum * 2, PlaybackFrames.BYTES * 4))
                .build()
            try {
                if (!capturing) return
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val frames = PlaybackFrames()
                var heardAudio = false
                var lastRead = SystemClock.elapsedRealtime()
                // Nonblocking reads keep recorder lifetime confined to this thread even on revocation.
                while (capturing) {
                    val count = recorder.read(frames.buffer, frames.used, frames.remaining, AudioRecord.READ_NON_BLOCKING)
                    check(count >= 0)
                    if (count == 0) {
                        check(SystemClock.elapsedRealtime() - lastRead < 5_000)
                        SystemClock.sleep(20)
                        continue
                    }
                    lastRead = SystemClock.elapsedRealtime()
                    val pcm = frames.advance(count) ?: continue
                    if (!capturing) break
                    if (stream == null) {
                        if (!heardAudio && pcm.any { it != 0.toByte() }) {
                            heardAudio = true
                            main.post { if (capturing) Booth.detectedPlayback() }
                        }
                        continue
                    }
                    frames.silenceChange?.let { silent ->
                        main.post { if (capturing) Booth.setSilent(silent) }
                    }
                    stream.sendAudio(pcm)
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }

        override fun onStop() {
            // The system may revoke sharing independently of the app or the notification.
            finish()
        }

        fun finish() {
            if (!capturing) return
            if (checkOnly) return end(null)
            stopCapture()
            Booth.stopping()
            main.postDelayed(timeout, 5_000)
            client?.finish()
        }

        private fun stopCapture() {
            capturing = false
            projection?.let {
                runCatching { it.unregisterCallback(this) }
                runCatching { it.stop() }
            }
            projection = null
        }

        fun end(error: String?) {
            if (session !== this) return
            session = null
            main.removeCallbacks(timeout)
            stopCapture()
            client?.close()
            client = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Booth.end(error)
        }
    }
}
