package com.sakinijino.booth

import com.google.protobuf.ByteString
import data.speech.ast.AstService.ReqParams
import data.speech.ast.AstService.TranslateRequest
import data.speech.common.Rpcmeta.RequestMeta
import data.speech.event.Events.Type
import data.speech.understanding.AuBase.Audio
import data.speech.understanding.AuBase.Corpus
import data.speech.understanding.AuBase.User
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import java.util.UUID

/** Same wire format and headers as booth-core. Keys belong only in the HTTPS upgrade. */
internal object AstProtocol {
    const val MAX_TERMS = 1_000
    private val user = User.newBuilder().setUid("booth_client").setDid("booth_client").build()
    private val target = Audio.newBuilder().setFormat("ogg_opus").setRate(24_000).build()

    fun handshake(config: BoothConfig): Request = Request.Builder()
        .url("wss://openspeech.bytedance.com/api/v4/ast/v2/translate")
        .apply {
            if (config.singleKey) {
                header("X-Api-Key", config.apiKey.trim())
            } else {
                header("X-Api-App-Key", config.appKey.trim())
                header("X-Api-Access-Key", config.accessKey.trim())
            }
        }
        .header("X-Api-Resource-Id", config.resourceId.trim())
        .header("X-Api-Connect-Id", UUID.randomUUID().toString())
        .build()

    private fun frame(id: String, type: Type) = TranslateRequest.newBuilder()
        .setRequestMeta(RequestMeta.newBuilder().setSessionID(id))
        .setEvent(type)
        .setUser(user)

    // The API expects "wav" metadata but bare little-endian mono PCM, without a WAV header.
    private fun audio(pcm: ByteString) = Audio.newBuilder()
        .setFormat("wav").setRate(PlaybackFrames.SAMPLE_RATE).setBits(16).setChannel(1).setBinaryData(pcm)

    /** Parse the optional English → Chinese hints without putting user content in errors. */
    fun parseEnZhTerms(text: String): Corpus? {
        val seen = mutableSetOf<String>()
        val corpus = Corpus.newBuilder()
        text.lineSequence().forEachIndexed { index, line ->
            if (line.isBlank()) return@forEachIndexed
            require(seen.size < MAX_TERMS) { "英译中术语最多支持 $MAX_TERMS 条。" }
            val source = line.substringBefore('=').trim()
            val translation = if ('=' in line) line.substringAfter('=').trim() else null
            require(source.isNotEmpty() && translation != "") { "第 ${index + 1} 行的原词或译文为空。" }
            require(seen.add(source)) { "第 ${index + 1} 行的原词重复。" }
            if (translation == null) corpus.addHotWordsList(source)
            else corpus.putGlossaryList(source, translation)
        }
        return if (seen.isEmpty()) null else corpus.build()
    }

    fun start(id: String, config: BoothConfig) = frame(id, Type.StartSession)
        .setSourceAudio(audio(ByteString.EMPTY))
        .setTargetAudio(target)
        .setRequest(
            ReqParams.newBuilder().setMode(config.mode)
                .setSourceLanguage(config.source).setTargetLanguage(config.target)
                .apply {
                    if (config.source == "en" && config.target == "zh") {
                        parseEnZhTerms(config.enZhTerms)?.let { setCorpus(it) }
                    }
                }
        )
        .build().toByteArray().toByteString()

    fun task(id: String, pcm: ByteArray) = frame(id, Type.TaskRequest)
        .setSourceAudio(audio(ByteString.copyFrom(pcm)))
        .setTargetAudio(target)
        .build().toByteArray().toByteString()

    fun finish(id: String) = frame(id, Type.FinishSession).build().toByteArray().toByteString()

    // AST v2 reports a stalled audio upload as SessionFailed, even if the socket stayed open.
    fun retryable(status: Int) = status in 55000000..55099999 ||
        status in setOf(11301, 11303, 11305, 45000081)

    fun retryDelayMs(attempt: Int) = (500L shl (attempt - 1).coerceIn(0, 6)).coerceAtMost(30_000)

    // Avoid echoing untrusted server messages or exception details that could contain keys.
    fun failure(status: Int): String {
        val reason = when (status) {
            11200 -> "没有访问权限，请检查 API 凭据和资源授权"
            11100, 11500, 45000001 -> "请求参数无效，请检查语言和翻译模式"
            11302 -> "翻译额度已用完，请检查服务配额"
            11104, 11105, 45000002 -> "服务未检测到声音，请检查播放内容"
            45000081 -> "翻译服务等待音频超时"
            11301, 11303, 11305, in 55000000..55099999 -> "翻译服务暂时不可用"
            else -> "翻译服务返回错误"
        }
        return "$reason（状态码 $status）"
    }
}
