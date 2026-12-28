package com.sakinijino.booth

import data.speech.ast.AstService.TranslateRequest
import data.speech.ast.AstService.TranslateResponse
import data.speech.common.Rpcmeta.ResponseMeta
import data.speech.event.Events.Type
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Drive the real client through an in-memory WebSocket upgrade and protobuf exchange. */
class AstClientTest : AstListener, WebSocket.Factory {
    private val sockets = LinkedBlockingQueue<Socket>()
    private val events = LinkedBlockingQueue<String>()
    private val reasons = LinkedBlockingQueue<String>()
    private val config = BoothConfig(appKey = "test", accessKey = "secret", mode = "s2t")
    private val client = AstClient(config, this, this)

    override fun onStarted() { events.add("live") }
    override fun onFinished() { events.add("finished") }
    override fun onError(message: String) { events.add(message) }
    override fun onReconnecting(attempt: Int, delayMs: Long?, reason: String) {
        reasons.add(reason)
        events.add(if (delayMs == null) "offline" else "retry $attempt $delayMs")
    }
    override fun onCaption(source: Boolean, final: Boolean, text: String, startMs: Int, endMs: Int) {
        events.add("$source $final $text $startMs $endMs")
    }

    override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
        val socket = Socket(request, listener)
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(101).message("Switching Protocols").header("X-Tt-Logid", "test-log").build()
        listener.onOpen(socket, response)
        sockets.add(socket)
        return socket
    }

    private class Socket(private val request: Request, private val listener: WebSocketListener) : WebSocket {
        val sent = LinkedBlockingQueue<TranslateRequest>()
        override fun request() = request
        override fun queueSize() = 0L
        override fun send(text: String) = false
        override fun send(bytes: ByteString) = sent.add(TranslateRequest.parseFrom(bytes.toByteArray()))
        override fun close(code: Int, reason: String?) = true
        @Volatile var cancelled = false
        override fun cancel() { cancelled = true }

        fun reject(status: Int) {
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("test").build()
            listener.onFailure(this, java.io.IOException("HTTP $status"), response)
        }

        fun reply(type: Type, id: String = "", code: Int = 0, text: String = "") {
            val frame = TranslateResponse.newBuilder().setEvent(type).setText(text)
                .setStartTime(12).setEndTime(90)
                .setResponseMeta(ResponseMeta.newBuilder().setStatusCode(code).setSessionID(id))
                .build()
            listener.onMessage(this, frame.toByteArray().toByteString())
        }
    }

    private fun <T> LinkedBlockingQueue<T>.next() = checkNotNull(poll(3, TimeUnit.SECONDS))

    @After fun tearDown() = client.close()

    @Test fun firstHandshakePreservesOpeningAudioAndUsesServerId() {
        client.start()
        val pcm = ByteArray(PlaybackFrames.BYTES)
        repeat(63) {
            pcm[0] = it.toByte()
            client.sendAudio(pcm)
        }
        val socket = sockets.next()
        assertEquals(Type.StartSession, socket.sent.next().event)
        socket.reply(Type.SessionStarted, id = "accepted")
        assertEquals("live", events.next())
        for (n in 1..62) {
            val task = socket.sent.next()
            assertEquals(Type.TaskRequest, task.event)
            assertEquals("accepted", task.requestMeta.sessionID)
            assertEquals(n.toByte(), task.sourceAudio.binaryData.byteAt(0))
        }
    }

    @Test fun stopDuringFirstHandshakeDiscardsBufferedAudio() {
        client.start()
        val socket = sockets.next()
        assertEquals(Type.StartSession, socket.sent.next().event)
        client.sendAudio(ByteArray(PlaybackFrames.BYTES))
        client.finish()
        socket.reply(Type.SessionStarted)
        assertEquals("finished", events.next())
        assertTrue(socket.sent.isEmpty())
    }

    @Test fun audioPacketTimeoutReconnectsAtLiveEdgeAndIgnoresOldSocket() {
        client.start()
        val first = sockets.next()
        val startId = first.sent.next().requestMeta.sessionID
        first.reply(Type.SessionStarted)
        assertEquals("live", events.next())
        val pcm = ByteArray(PlaybackFrames.BYTES)
        client.sendAudio(pcm)
        assertEquals(startId, first.sent.next().requestMeta.sessionID)

        first.reply(Type.SessionFailed, code = 45000081)
        assertEquals("retry 1 500", events.next())
        val detail = reasons.next()
        assertTrue(detail.contains("45000081") && detail.contains("test-log"))
        assertTrue(first.cancelled)
        repeat(63) {
            pcm[0] = it.toByte()
            client.sendAudio(pcm)
        }
        val next = sockets.next()
        assertNotEquals(startId, next.sent.next().requestMeta.sessionID)
        first.reply(Type.SessionFinished)
        next.reply(Type.SessionStarted, id = "server")
        assertEquals("live", events.next())
        pcm[0] = 77
        client.sendAudio(pcm)
        val task = next.sent.next()
        assertEquals("server", task.requestMeta.sessionID)
        assertEquals(77.toByte(), task.sourceAudio.binaryData.byteAt(0))
        next.reply(Type.SourceSubtitleResponse, text = "part")
        assertEquals("true false part 12 90", events.next())
        client.finish()
        assertEquals(Type.FinishSession, next.sent.next().event)
        next.reply(Type.TranslationSubtitleEnd, text = "译文")
        next.reply(Type.SessionFinished)
        assertEquals("false true 译文 12 90", events.next())
        assertEquals("finished", events.next())
    }

    @Test fun offlineBeforePlaybackWaitsForRouteAndStopCancelsRecovery() {
        client.networkChanged(false)
        client.start()
        assertEquals("offline", events.next())
        assertTrue(sockets.isEmpty())
        client.networkChanged(true)
        assertEquals("retry 0 0", events.next())
        val first = sockets.next()
        first.reply(Type.SessionStarted)
        assertEquals("live", events.next())
        client.networkChanged(false)
        assertEquals("offline", events.next())
        assertTrue(first.cancelled)
        client.finish()
        client.networkChanged(true)
        assertEquals("finished", events.next())
        assertTrue(sockets.isEmpty())
    }

    @Test fun routeLossCancelsRetryAndRestorationCreatesOnlyOneSocket() {
        client.start()
        val first = sockets.next()
        first.reply(Type.ConnectionFailed, code = 55000031)
        assertEquals("retry 1 500", events.next())
        client.networkChanged(false)
        assertEquals("offline", events.next())
        assertNull(sockets.poll(650, TimeUnit.MILLISECONDS))
        client.networkChanged(true)
        client.networkChanged(true)
        assertEquals("retry 0 0", events.next())
        val second = sockets.next()
        first.reply(Type.SessionFailed, code = 11200)
        second.reply(Type.SessionStarted)
        assertEquals("live", events.next())
        assertTrue(sockets.isEmpty())
        client.networkChanged(true, switched = true)
        assertEquals("retry 1 500", events.next())
        assertTrue(second.cancelled)
        client.close()
        client.networkChanged(true)
        assertNull(sockets.poll(650, TimeUnit.MILLISECONDS))
    }

    @Test fun longOutageNeverConsumesTheSessionAndRetryDelayIsBounded() {
        client.start()
        repeat(12) { n ->
            val socket = sockets.next()
            socket.reject(408)
            assertEquals("retry ${n + 1} ${AstProtocol.retryDelayMs(n + 1)}", events.next())
            client.networkChanged(true)
            assertEquals("retry ${n + 1} 0", events.next())
        }
        val oldRoute = sockets.next()
        client.networkChanged(true, switched = true)
        assertEquals("retry 1 500", events.next())
        assertTrue(oldRoute.cancelled)
        val last = sockets.next()
        last.reply(Type.SessionStarted)
        assertEquals("live", events.next())
        last.reject(403)
        assertTrue(events.next().contains("403"))
    }

    @Test fun fatalRejectionIncludesSupportId() {
        client.start()
        val socket = sockets.next()
        socket.sent.next()
        socket.reply(Type.SessionFailed, code = 11200)
        val failure = events.next()
        assertTrue(failure.contains("11200") && failure.contains("test-log"))
    }

    @Test fun probeDoesNotSendAudioOrReconnect() {
        val probe = AstClient(config.copy(mode = "s2s"), this, this, probe = true)
        try {
            probe.start()
            probe.sendAudio(ByteArray(PlaybackFrames.BYTES))
            val socket = sockets.next()
            assertEquals(Type.StartSession, socket.sent.next().event)
            socket.reply(Type.SessionStarted)
            assertEquals("finished", events.next())
            assertTrue(socket.sent.isEmpty())
        } finally {
            probe.close()
        }
    }
}
