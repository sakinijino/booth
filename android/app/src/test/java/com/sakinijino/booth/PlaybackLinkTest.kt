package com.sakinijino.booth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLinkTest {
    private val pair = PlaybackPair(revision = 2, sentAt = 50)

    @Test fun existingMediaIsOnlyABaselineAndShortTrackGapsAreIgnored() {
        val edges = PlaybackEdges(playing = true)
        val events = mutableListOf<Boolean>()
        edges.sample(true, 0, events::add)
        edges.sample(false, 50, events::add)
        edges.sample(true, 300, events::add)
        edges.sample(true, 800, events::add)
        assertTrue(events.isEmpty())
        edges.sample(false, 900, events::add)
        assertNull(edges.sample(false, 1_500, events::add))
        edges.sample(false, 1_600, events::add)
        assertEquals(listOf(false), events)
    }

    @Test fun briefAudioDoesNotStartTranslationAndRepeatedEventsDoNotDeferPlayback() {
        val edges = PlaybackEdges(playing = false)
        val events = mutableListOf<Boolean>()
        edges.sample(true, 10, events::add)
        assertNull(edges.sample(false, 80, events::add))
        edges.sample(true, 200, events::add)
        edges.sample(true, 290, events::add)
        assertTrue(events.isEmpty())
        edges.sample(true, 330, events::add)
        edges.sample(true, 470, events::add)
        assertEquals(listOf(true), events)
    }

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
