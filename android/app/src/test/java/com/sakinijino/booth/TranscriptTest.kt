package com.sakinijino.booth

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class TranscriptTest {
    @Test fun replaysAllTenPairsFromSharedFixture() {
        val transcript = Transcript()
        File("../../testdata/replay/harvard_en_zh_s2s.jsonl").useLines { lines ->
            for (line in lines) {
                val event = JSONObject(line)
                val name = event.getString("name")
                if (name !in setOf("SourceSubtitleResponse", "SourceSubtitleEnd",
                        "TranslationSubtitleResponse", "TranslationSubtitleEnd")) continue
                transcript.append(name.startsWith("Source"), name.endsWith("End"), event.getString("text"),
                    event.optInt("start_ms"), event.optInt("end_ms"))
            }
        }
        assertEquals(10, transcript.entries.size)
        assertTrue(transcript.entries.all { it.sourceFinal && it.translationFinal })
        assertEquals(10, JSONArray(transcript.export("json", false)).length())
        assertEquals(10, transcript.export("srt", true).split(" --> ").size - 1)
        assertTrue(transcript.export("txt", true).startsWith("The birch canoe slid on the smooth planks.\n"))
    }

    @Test fun independentCursorsAndSessionTimes() {
        val t = Transcript()
        t.append(true, false, "こん", 0, 0)
        t.append(true, false, "にち", 0, 0)
        assertEquals("こんにち", t.entries[0].source)
        assertEquals("", t.export("txt", true))
        t.append(true, true, "こんにちは。", 20, 400)
        t.append(true, true, "次", 510, 730)
        t.append(false, true, "你好。", 20, 400)
        assertEquals("你好。", t.entries[0].translation)
        assertEquals("你好。\n", t.export("txt", false))
        t.reconnect()
        t.append(false, true, "结束", 30, 350)
        assertEquals("", t.entries[1].translation)
        assertEquals(760L, t.entries[2].startMs)
        assertTrue(t.export("srt", false).contains("2\n00:00:00,760 --> 00:00:01,080\n结束"))
    }

    @Test fun apiKeyIsExclusiveAndDoesNotLeak() {
        val c = BoothConfig(appKey = "app", accessKey = "legacy", apiKey = "new-token", singleKey = true)
        assertTrue(c.ready)
        assertFalse(c.toString().contains("new-token"))
        val req = AstProtocol.handshake(c)
        assertEquals("new-token", req.header("X-Api-Key"))
        assertNull(req.header("X-Api-App-Key"))
        assertNull(req.header("X-Api-Access-Key"))
        assertNull(AstProtocol.handshake(c.copy(singleKey = false)).header("X-Api-Key"))
    }
}
