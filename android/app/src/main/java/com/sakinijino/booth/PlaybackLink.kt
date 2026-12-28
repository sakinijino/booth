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
    private var observer: Watch? = null
    private var pair: PlaybackPair? = null
    private val keys = Handler(Looper.getMainLooper())
    val watching get() = observer != null

    /** Register before sampling. Neither opening Booth nor enabling the option is a play event. */
    fun watch(onChange: (Boolean) -> Unit) {
        reset()
        if (!enabled(app) || audio == null) return
        try {
            val watch = Watch(audio, onChange)
            observer = watch
            audio.registerAudioPlaybackCallback(watch, main)
            watch.baseline()
        } catch (_: RuntimeException) {
            // Restricted devices must still allow manual translation.
            reset()
        }
    }

    private inner class Watch(
        private val manager: AudioManager,
        private val onChange: (Boolean) -> Unit,
    ) : AudioManager.AudioPlaybackCallback(), Runnable {
        private lateinit var edges: PlaybackEdges

        private fun hasPlayback() = manager.activePlaybackConfigurations.any { it.capturable() }

        fun baseline() {
            val playing = hasPlayback()
            edges = PlaybackEdges(playing)
            sample(playing)
        }

        override fun run() {
            if (observer !== this) return
            // Callbacks can be queued. Never start a stream based on a stale event.
            val active = runCatching { hasPlayback() }.getOrNull()
            if (active != null) sample(active) else main.postDelayed(this, 2_000)
        }

        override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
            if (observer !== this) return
            pair?.let {
                it.changed(configs.any { track -> track.isMedia() }, SystemClock.elapsedRealtime())
                if (it.cancelled) clearPair()
            }
            main.removeCallbacks(this)
            main.post(this)
        }

        private fun sample(active: Boolean) {
            main.removeCallbacks(this)
            val delay = edges.sample(active, SystemClock.elapsedRealtime(), onChange)
            // Some players release the last track without a final callback. No polling while idle.
            if (observer === this && delay != null) main.postDelayed(this, delay)
        }
    }

    fun pause() {
        clearPair()
        if (!watching || audio == null) return
        // A gesture made in silence must not pause playback that starts during the delay.
        val playing = runCatching { audio.activePlaybackConfigurations.any { it.capturable() } }
        if (!playing.getOrDefault(false)) return
        val setting = revision
        // SpeechPlayer releases its own track asynchronously after translation stops.
        keys.postDelayed({
            if (setting != revision || !enabled(app)) return@postDelayed
            try {
                val track = audio.activePlaybackConfigurations.singleOrNull { it.isMedia() } ?: return@postDelayed
                if (!track.capturable() || !audio.isMusicActive) return@postDelayed
                pair = PlaybackPair(setting, SystemClock.elapsedRealtime())
                press(KeyEvent.KEYCODE_MEDIA_PAUSE)
                keys.postDelayed({ if (pair?.confirmed != true) clearPair() }, PlaybackPair.RESPONSE_MS)
                keys.postDelayed({ clearPair() }, PlaybackPair.LIFETIME_MS)
            } catch (_: RuntimeException) {
                // Media key routing is optional and may be restricted by the device.
                clearPair()
            }
        }, 150)
    }

    fun prepareResume() {
        // Supersede a pending pause key or stop edge before the recorder starts asynchronously.
        if (pair == null) clearPair()
        runCatching { observer?.baseline() }
    }

    fun resume() {
        val ticket = pair
        clearPair()
        if (ticket == null || audio == null || !enabled(app)) return
        if (!ticket.canResume(revision, SystemClock.elapsedRealtime())) return
        runCatching {
            if (!audio.isMusicActive && audio.activePlaybackConfigurations.none { it.isMedia() }) {
                press(KeyEvent.KEYCODE_MEDIA_PLAY)
            }
        }
    }

    private fun clearPair() {
        keys.removeCallbacksAndMessages(null)
        pair = null
    }

    fun reset() {
        clearPair()
        main.removeCallbacksAndMessages(null)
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

/** A track switch can briefly drop playback. Confirm each edge against a fresh system sample. */
internal class PlaybackEdges(private var playing: Boolean) {
    private var deadline: Long? = null

    /** Delay until the next sample, or null if callbacks alone suffice. */
    fun sample(active: Boolean, now: Long, onChange: (Boolean) -> Unit): Long? {
        if (active != playing) {
            val due = deadline ?: (now + if (active) 120 else 550).also { deadline = it }
            if (now < due) return due - now
            playing = active
            onChange(active)
        }
        deadline = null
        return if (playing) 3_000L else null
    }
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
