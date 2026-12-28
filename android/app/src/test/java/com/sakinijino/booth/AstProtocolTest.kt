package com.sakinijino.booth

import data.speech.ast.AstService.TranslateRequest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class AstProtocolTest {
    private val config = BoothConfig(appKey = "test-app", accessKey = "test-access")
    private val id = "golden-session-id"

    // These bytes come from the original v1 client, shared with booth-core/src/frames.rs.
    @Test fun goldenFrames() {
        assertEquals(
            "0a133211676f6c64656e2d73657373696f6e2d696410641a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74220c220377617638807d401048012a0e22086f67675f6f70757338c0bb01320d0a037332731202656e1a027a68",
            AstProtocol.start(id, config).hex()
        )
        assertEquals(
            "0a133211676f6c64656e2d73657373696f6e2d696410c8011a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e742212220377617638807d401048017204010203042a0e22086f67675f6f70757338c0bb01",
            AstProtocol.task(id, byteArrayOf(1, 2, 3, 4)).hex()
        )
        assertEquals(
            "0a133211676f6c64656e2d73657373696f6e2d696410661a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74",
            AstProtocol.finish(id).hex()
        )
    }

    @Test fun termsAreSeparatedAndOnlySentOnEnglishToChineseStart() {
        fun request(c: BoothConfig) = TranslateRequest.parseFrom(AstProtocol.start(id, c).toByteArray()).request
        val withTerms = config.copy(enZhTerms = "  Booth  \r\n \n a = 甲 = 乙 \n AST ")
        val corpus = request(withTerms).corpus
        assertEquals(listOf("Booth", "AST"), corpus.hotWordsListList)
        assertEquals(mapOf("a" to "甲 = 乙"), corpus.glossaryListMap)
        assertFalse(request(config.copy(enZhTerms = "  \n")).hasCorpus())
        assertFalse(request(withTerms.copy(source = "zh", target = "en")).hasCorpus())
        assertFalse(request(withTerms.copy(source = "ja")).hasCorpus())
        assertFalse(request(withTerms.copy(target = "ja")).hasCorpus())
        assertFalse(withTerms.toString().contains("甲"))
    }

    @Test fun termsRejectMissingSidesDuplicatesAndOverflowsWithoutEchoingContent() {
        val limit = (1..1000).joinToString("\n\n") { "private$it" }
        assertEquals(1000, AstProtocol.parseEnZhTerms(limit)?.hotWordsListCount)
        for (invalid in listOf(" = private", "private =  ", "private\n private = 译", "private=a\nprivate=b", "$limit\nextra")) {
            val error = assertThrows(IllegalArgumentException::class.java) { AstProtocol.parseEnZhTerms(invalid) }
            assertFalse(error.message.orEmpty().contains("private"))
        }
    }

    @Test fun languageChoicesWorkInBothDirections() {
        assertTrue(supportedPair("en", "ja"))
        assertTrue(supportedPair("ja", "en"))
        assertTrue(supportedPair("ja", "zh"))
        assertTrue(supportedPair("zh", "ja"))
        assertFalse(supportedPair("ja", "fr"))
        assertFalse(supportedPair("zh", "zh"))
    }

    @Test fun credentialsOnlyTravelInUpgradeHeaders() {
        val check = config.copy(source = "zh", target = "en", mode = "s2t")
        val request = AstProtocol.handshake(check)
        assertEquals("https://openspeech.bytedance.com/api/v4/ast/v2/translate", request.url.toString())
        assertEquals("test-app", request.header("X-Api-App-Key"))
        assertEquals("test-access", request.header("X-Api-Access-Key"))
        assertEquals(config.resourceId, request.header("X-Api-Resource-Id"))
        assertNotEquals(request.header("X-Api-Connect-Id"), AstProtocol.handshake(check).header("X-Api-Connect-Id"))
        val start = TranslateRequest.parseFrom(AstProtocol.start(id, check).toByteArray())
        assertEquals("s2t", start.request.mode)
        assertEquals("zh", start.request.sourceLanguage)
        assertEquals("en", start.request.targetLanguage)
        assertTrue(start.requestMeta.appKey.isEmpty())
    }

    @Test fun retriesAreBoundedAndCredentialErrorsAreFatal() {
        assertEquals(listOf(500L, 1000L, 2000L, 4000L, 8000L, 16000L, 30000L, 30000L),
            (1..8).map(AstProtocol::retryDelayMs))
        assertTrue(listOf(11301, 11303, 11305, 45000081, 55000001, 55000031).all(AstProtocol::retryable))
        assertFalse(listOf(11200, 11302, 45000001, 45000151, 55100000).any(AstProtocol::retryable))
    }

    @Test fun realOpusPagesAreIndependentOfFragmentBoundaries() {
        val bytes = File("../../testdata/replay/sentence_001.ogg").readBytes()
        val whole = mutableListOf<ByteArray>()
        OggOpus { whole.add(it) }.push(bytes)
        assertEquals(145, whole.size) // 1 OpusHead, 144 audio packets, no OpusTags
        val parts = mutableListOf<ByteArray>()
        val reader = OggOpus { parts.add(it) }
        reader.push(bytes.copyOfRange(0, 3000))
        assertEquals(13, parts.size)
        for (i in 3000 until bytes.size step 17) {
            reader.push(bytes.copyOfRange(i, minOf(i + 17, bytes.size)))
        }
        assertEquals(whole.size, parts.size)
        whole.indices.forEach { assertArrayEquals(whole[it], parts[it]) }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonOgg() = OggOpus {}.push(ByteArray(27))
}
