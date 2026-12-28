package com.sakinijino.booth.fixture

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private var player: MediaPlayer? = null
    private var session: MediaSession? = null
    private lateinit var elapsed: TextView
    private lateinit var toggle: Button
    private val tick = object : Runnable {
        override fun run() {
            val current = player ?: return
            elapsed.text = "${current.currentPosition / 1000} 秒"
            elapsed.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val gap = (24 * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(gap, gap * 2, gap, gap * 2)
        }
        fun label(title: String, size: Float) = TextView(this).apply {
            text = title
            textSize = size
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(29, 54, 60))
            content.addView(this)
        }
        label("Booth 测试音源", 22f)
        label("英文语音 · 8 kHz · 单声道", 15f)
        elapsed = label("0 秒", 42f).apply { setPadding(0, gap, 0, gap) }
        toggle = Button(this).apply {
            text = "播放"
            textSize = 18f
            minWidth = gap * 8
            backgroundTintList = ColorStateList.valueOf(Color.rgb(0, 100, 94))
            setTextColor(Color.WHITE)
            setOnClickListener { setPlaying(player?.isPlaying != true) }
            content.addView(this)
        }
        label("循环播放，离开页面后停止", 14f).setPadding(0, gap, 0, 0)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        })
    }

    private fun setPlaying(play: Boolean) {
        if (play == (player?.isPlaying ?: false)) return
        val current = player ?: createPlayer()?.also { created ->
            player = created
            // Only a manual start creates a media session. Leaving the fixture tears it down.
            session = MediaSession(this, "Booth audio fixture").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() { if (player === created) setPlaying(true) }
                    override fun onPause() { if (player === created) setPlaying(false) }
                })
                isActive = true
            }
        }
        if (current == null) {
            elapsed.text = "加载失败"
            return
        }
        if (!play) {
            current.pause()
            elapsed.removeCallbacks(tick)
            toggle.text = "继续播放"
        } else {
            current.start()
            tick.run()
            toggle.text = "暂停"
        }
        toggle.keepScreenOn = play
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY)
            .setState(if (play) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                current.currentPosition.toLong(), if (play) 1f else 0f)
            .build())
    }

    private fun createPlayer(): MediaPlayer? {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL)
            .build()
        return MediaPlayer.create(this, R.raw.speech_en_8k, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)?.apply {
            isLooping = true
            setOnErrorListener { _, _, _ ->
                releasePlayer()
                elapsed.text = "播放失败"
                true
            }
        }
    }

    private fun releasePlayer() {
        session?.setCallback(null)
        session?.release()
        session = null
        elapsed.removeCallbacks(tick)
        player?.release()
        player = null
        toggle.keepScreenOn = false
        toggle.text = "播放"
        elapsed.text = "0 秒"
    }

    override fun onStop() {
        releasePlayer()
        super.onStop()
    }
}
