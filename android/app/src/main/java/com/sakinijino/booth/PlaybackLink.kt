package com.sakinijino.booth

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent

/** Main thread only. Android selects the receiver; a key press is not an acknowledgement. */
internal class PlaybackLink(context: Context) {
    companion object {
        private const val KEY = "linkPlayback"
        private var revision = 0
        private fun prefs(context: Context) = context.getSharedPreferences("caption_panel", Context.MODE_PRIVATE)

        fun enabled(context: Context) = prefs(context).getBoolean(KEY, false)

        fun setEnabled(context: Context, enabled: Boolean) {
            // Switching off and back on must not resume a player from before the change.
            if (PlaybackLink.enabled(context) == enabled) return
            revision++
            prefs(context).edit().putBoolean(KEY, enabled).apply()
        }
    }

    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var observer: AudioManager.AudioPlaybackCallback? = null
    private var pair: PlaybackPair? = null

    fun pause() {
        reset()
        if (!enabled(app) || audio == null) return
        // A gesture made in silence must not pause playback that starts during the delay.
        val playing = runCatching { audio.activePlaybackConfigurations.any { it.capturable() } }
        if (!playing.getOrDefault(false)) return
        val setting = revision
        // SpeechPlayer releases its own track asynchronously after translation stops.
        main.postDelayed({
            if (setting != revision || !enabled(app)) return@postDelayed
            try {
                val track = audio.activePlaybackConfigurations.singleOrNull { it.isMedia() } ?: return@postDelayed
                if (!track.capturable() || !audio.isMusicActive) return@postDelayed
                val ticket = PlaybackPair(setting, SystemClock.elapsedRealtime())
                pair = ticket
                val callback = object : AudioManager.AudioPlaybackCallback() {
                    override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                        if (pair !== ticket) return
                        ticket.changed(configs.any { it.isMedia() }, SystemClock.elapsedRealtime())
                        if (ticket.cancelled) reset()
                    }
                }
                observer = callback
                audio.registerAudioPlaybackCallback(callback, main)
                press(KeyEvent.KEYCODE_MEDIA_PAUSE)
                main.postDelayed({ if (!ticket.confirmed) reset() }, PlaybackPair.RESPONSE_MS)
                main.postDelayed({ reset() }, PlaybackPair.LIFETIME_MS)
            } catch (_: RuntimeException) {
                // Media key routing is optional and may be restricted by the device.
                reset()
            }
        }, 150)
    }

    fun resume() {
        val ticket = pair
        reset()
        if (ticket == null || audio == null || !enabled(app)) return
        if (!ticket.canResume(revision, SystemClock.elapsedRealtime())) return
        runCatching {
            if (!audio.isMusicActive && audio.activePlaybackConfigurations.none { it.isMedia() }) {
                press(KeyEvent.KEYCODE_MEDIA_PLAY)
            }
        }
    }

    fun reset() {
        main.removeCallbacksAndMessages(null)
        pair = null
        observer?.let { runCatching { audio?.unregisterAudioPlaybackCallback(it) } }
        observer = null
    }

    private fun press(code: Int) {
        val down = KeyEvent(KeyEvent.ACTION_DOWN, code)
        audio?.dispatchMediaKeyEvent(down)
        audio?.dispatchMediaKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
    }

    private fun AudioPlaybackConfiguration.isMedia() = when (audioAttributes.usage) {
        AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN -> true
        else -> false
    }

    // Public configurations omit UIDs. Booth's own speech track explicitly forbids capture.
    private fun AudioPlaybackConfiguration.capturable() =
        isMedia() && audioAttributes.allowedCapturePolicy == AudioAttributes.ALLOW_CAPTURE_BY_ALL
}

/** No privileged media-session access. A new playback after a stop invalidates the pairing. */
internal class PlaybackPair(private val revision: Int, private val sentAt: Long) {
    companion object {
        const val RESPONSE_MS = 1_500L
        const val LIFETIME_MS = 120_000L
    }

    var confirmed = false
        private set
    var cancelled = false
        private set

    fun changed(active: Boolean, now: Long) {
        if (confirmed && active) cancelled = true
        if (!confirmed && !active) {
            if (now - sentAt <= RESPONSE_MS) confirmed = true else cancelled = true
        }
    }

    fun canResume(setting: Int, now: Long) =
        confirmed && !cancelled && setting == revision && now - sentAt <= LIFETIME_MS
}
