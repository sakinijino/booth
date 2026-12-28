package com.sakinijino.booth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLinkTest {
    private val pair = PlaybackPair(revision = 2, sentAt = 50)

    @Test fun resumeRequiresAPromptStop() {
        assertFalse(pair.canResume(2, 100))
        pair.changed(active = true, now = 120)
        assertFalse(pair.canResume(2, 130))
        pair.changed(active = false, now = 160)
        assertTrue(pair.canResume(2, 900))
        assertFalse(pair.canResume(2, 51 + PlaybackPair.LIFETIME_MS))
    }

    @Test fun ignoredPauseDoesNotClaimAnUnrelatedStop() {
        pair.changed(active = false, now = 51 + PlaybackPair.RESPONSE_MS)
        assertFalse(pair.canResume(2, 3_000))
    }

    @Test fun subsequentPlaybackOrPreferenceChangeCancelsResume() {
        pair.changed(active = false, now = 90)
        assertFalse(pair.canResume(3, 100))
        pair.changed(active = true, now = 110)
        pair.changed(active = false, now = 120)
        assertFalse(pair.canResume(2, 150))
    }
}
