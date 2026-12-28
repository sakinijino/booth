package com.sakinijino.booth

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionControlTest {
    // Exercise the real session model without starting a recorder, cloud client or media player.
    private class Control : SessionControl {
        var pauses = 0
        var restarts = 0
        var finishes = 0
        override var followsPlayback = false
        val playerEvents = mutableListOf<Boolean>()
        override fun pause(fromPlayer: Boolean) {
            if (fromPlayer) playerEvents.add(false)
            pauses++
            Booth.paused(fromPlayer)
        }
        override fun restart(fromPlayer: Boolean) {
            if (fromPlayer) playerEvents.add(true)
            restarts++
            Booth.restartLive(Booth::end)
        }
        override fun finish() {
            finishes++
            Booth.end(null)
        }
    }

    private fun withControl(test: (Control) -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            result = runCatching {
                assumeTrue(!Booth.active && !Booth.overlayVisible && Booth.entries.isEmpty())
                val original = Booth.config
                try {
                    test(Control())
                } finally {
                    if (Booth.active) Booth.end(null)
                    if (Booth.config != original) Booth.save(original)
                }
            }
        }
        checkNotNull(result).getOrThrow()
    }

    @Test fun grantAloneNeverStartsAStreamOrControlsThePlayer() = withControl { control ->
        val history = Booth.entries
        Booth.beginPaused(control)
        assertEquals(Phase.PAUSED, Booth.phase)
        assertFalse(Booth.waitingForPlayback)
        Booth.playbackChanged(true)
        Booth.save(Booth.config.copy(source = Booth.config.target, target = Booth.config.source))
        assertEquals(0, control.restarts)
        assertEquals(0, control.pauses)
        Booth.stop()
        assertEquals(Phase.IDLE, Booth.phase)
        assertEquals(1, control.finishes)
        assertSame(history, Booth.entries)
    }

    @Test fun linkedPlaybackFollowsNewMediaUntilManuallyPaused() = withControl { control ->
        control.followsPlayback = true
        Booth.beginPaused(control)
        assertTrue(Booth.waitingForPlayback)
        Booth.playbackChanged(false)
        assertEquals(0, control.restarts)
        Booth.playbackChanged(true)
        Booth.playbackChanged(true)
        assertEquals(Phase.CONNECTING, Booth.phase)
        Booth.playbackChanged(false)
        assertEquals(PauseReason.PLAYER, Booth.pauseReason)
        assertTrue(Booth.waitingForPlayback)
        Booth.playbackChanged(true)
        assertEquals(listOf(true, false, true), control.playerEvents)
        Booth.togglePause()
        assertFalse(Booth.waitingForPlayback)
        Booth.playbackChanged(false)
        Booth.playbackChanged(true)
        assertEquals(Phase.PAUSED, Booth.phase)
        assertEquals(2, control.restarts)
        Booth.togglePause()
        Booth.playbackChanged(false)
        assertTrue(Booth.waitingForPlayback)
        Booth.stop()
        Booth.playbackChanged(true)
        assertEquals(Phase.IDLE, Booth.phase)
        assertEquals(3, control.restarts)
    }

    @Test fun liveChangesReplaceOnlyAffectedStreamsAndPreserveHistory() = withControl { control ->
        Booth.beginPaused(control)
        Booth.restartLive(Booth::end)
        val history = Booth.entries
        val initial = Booth.config
        Booth.save(initial.copy(volume = (initial.volume + 1) % 151, showSource = !initial.showSource))
        assertEquals(0, control.restarts)
        Booth.save(Booth.config.copy(source = initial.target, target = initial.source))
        assertEquals(1, control.restarts)
        Booth.save(Booth.config.copy(mode = if (initial.mode == "s2s") "s2t" else "s2s"))
        assertEquals(2, control.restarts)
        assertEquals(0, control.pauses)
        assertSame(history, Booth.entries)

        Booth.setSilent(true)
        Booth.togglePause()
        assertEquals(Phase.PAUSED, Booth.phase)
        assertTrue(Booth.active)
        assertFalse(Booth.silent)
        Booth.save(initial)
        assertEquals(2, control.restarts)
        assertEquals(Phase.PAUSED, Booth.phase)
        repeat(3) {
            Booth.togglePause()
            assertEquals(Phase.CONNECTING, Booth.phase)
            Booth.togglePause()
            assertEquals(Phase.PAUSED, Booth.phase)
        }
        assertEquals(5, control.restarts)
        assertEquals(4, control.pauses)
        assertSame(history, Booth.entries)
        Booth.stop()
        Booth.togglePause()
        assertEquals(1, control.finishes)
        assertEquals(Phase.IDLE, Booth.phase)
        assertFalse(Booth.overlayVisible)
    }

    @Test fun pauseCannotStartTranslationWhileCheckingOrStopping() = withControl { control ->
        Booth.beginCheck(control)
        Booth.togglePause()
        assertEquals(Phase.CHECKING, Booth.phase)
        Booth.stop()
        Booth.beginPaused(control)
        Booth.restartLive(Booth::end)
        Booth.stopping()
        Booth.togglePause()
        Booth.stop()
        assertEquals(Phase.STOPPING, Booth.phase)
        assertEquals(0, control.pauses)
        assertEquals(0, control.restarts)
        assertEquals(1, control.finishes)
    }
}
