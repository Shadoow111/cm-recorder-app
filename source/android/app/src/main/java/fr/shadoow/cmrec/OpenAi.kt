package fr.shadoow.cmrec

import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * API OpenAI. Transcription : /v1/audio/transcriptions (25 Mo par fichier ; l'AAC brut n'est pas dans les formats
 * acceptés, il est donc remis dans un fichier M4A sans être réencodé). Rédaction : /v1/responses, sans conservation.
 */
object OpenAi : AiProvider {
    override val id = "openai"
    override val name = "ChatGPT (OpenAI)"
    override val brand = "ChatGPT"
    override val keyUrl = "https://platform.openai.com/api-keys"
    override val steps = R.string.key_steps_openai
    override val data = R.string.data_openai
    override val roles = setOf(Role.LISTEN, Role.WRITE)

    private fun headers(key: String) = mapOf("Authorization" to "Bearer $key")
    private val SPECIAL = listOf("audio", "realtime", "live", "tts", "image", "search", "transcribe", "codex", "embedding", "instruct", "moderation", "whisper")
    /** familles actuelles, de la plus équilibrée à la plus chère, puis la plus légère */
    private val TIERS = listOf("sol", "terra", "astra", "luna")
    private val VERSION = Regex("gpt-(\\d+)(?:\\.(\\d+))?-(${TIERS.joinToString("|")})")

    override fun models(key: String): List<AiModel> =
        guarded { Http.obj("GET", "${Endpoints.openai}/v1/models", headers(key)) }.optJSONArray("data")?.objects()
            ?.map { it.optString("id") }?.filter { it.startsWith("gpt-") }?.distinct()?.sortedDescending()?.map { AiModel(it, it, 0) } ?: emptyList()

    override fun usable(models: List<AiModel>, role: Role) = when (role) {
        Role.LISTEN -> models.filter { "transcribe" in it.id && "live" !in it.id && "diarize" !in it.id && "realtime" !in it.id }
        Role.WRITE -> models.filter { m -> SPECIAL.none { it in m.id } }
    }

    override fun ranked(models: List<AiModel>, role: Role): List<AiModel> {
        val l = usable(models, role)
        if (role == Role.LISTEN) return l.sortedBy { listOf("gpt-transcribe", "gpt-4o-transcribe").indexOf(it.id).let { i -> if (i < 0) 9 else i } }.take(2)
        val known = l.mapNotNull { m -> VERSION.matchEntire(m.id)?.let { m to it.groupValues } }
        return TIERS.take(3).mapNotNull { t -> known.filter { it.second[3] == t }.maxByOrNull { (_, g) -> g[1].toInt() * 100 + (g[2].toIntOrNull() ?: 0) }?.first }
            .ifEmpty { l.take(2) }
    }

    override fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String {
        val m4a = try { Adts.toM4a(audio) } catch (e: IllegalArgumentException) { throw AiError(AiError.Kind.BLOCKED, R.string.err_audio) }
        // ce service transcrit toujours mot à mot : il attend du contexte, pas des consignes
        fun part(n: String, v: String) = Http.Part(n, "text/plain; charset=utf-8", null, v.toByteArray())
        val parts = listOfNotNull(part("model", model.id), part("response_format", "json"),
            context.ifBlank { null }?.let { part("prompt", it) }, Http.Part("file", "audio/mp4", "cours.m4a", m4a))
        val t = guarded { Http.call("POST", "${Endpoints.openai}/v1/audio/transcriptions", headers(key), Http.multipart(parts), readTimeoutMs = 300_000) {
            it.readBytes().decodeToString() } }
        return runCatching { JSONObject(t).getString("text") }.getOrElse { throw IOException("réponse illisible") }.trim()
    }

    override fun write(key: String, model: AiModel, instructions: String, text: String): String =
        guarded { respond(headers(key), model, instructions, text) }

    /** Rédaction par /v1/responses, avec une clé ou avec un compte ChatGPT. */
    internal fun respond(headers: Map<String, String>, model: AiModel, instructions: String, input: Any): String {
        val body = JSONObject().put("model", model.id).put("instructions", instructions).put("input", input).put("stream", true).put("store", false)
        val out = StringBuilder(); var end: String? = null; var refused: String? = null
        fun fail(e: JSONObject?): Nothing = throw HttpError(when (e?.str("code") ?: e?.str("type")) {
            "rate_limit_exceeded", "insufficient_quota", "subscription_sharing_usage_limit_exceeded" -> 429
            "subscription_sharing_user_not_eligible" -> 403
            "subscription_sharing_invalid_user" -> 401
            "model_not_found" -> 404
            "invalid_prompt" -> 400
            else -> 500
        }, JSONObject().put("error", e ?: JSONObject()).toString(), null)
        Http.call("POST", "${Endpoints.openai}/v1/responses", headers, Http.json(body), readTimeoutMs = 300_000) { inp ->
            Http.events(inp) { o ->
                when (o.optString("type")) {
                    "response.output_text.delta" -> out.append(o.optString("delta"))
                    "response.refusal.delta" -> refused = (refused ?: "") + o.optString("delta")
                    "response.completed" -> end = "ok"
                    "response.incomplete" -> end = o.optJSONObject("response")?.optJSONObject("incomplete_details")?.str("reason") ?: "incomplete"
                    "response.failed" -> fail(o.optJSONObject("response")?.optJSONObject("error"))
                    "error" -> fail(o.optJSONObject("error") ?: o)
                }
            }
        }
        refused?.let { throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, it.take(200)) }
        return when (end) {
            "ok" -> out.toString()
            null -> throw IOException("réponse interrompue")
            "max_output_tokens" -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_too_long)
            else -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, end!!)
        }
    }

    private fun <T> guarded(f: () -> T): T = try { f() } catch (e: HttpError) {
        val err = e.json?.optJSONObject("error")
        throw when (e.code) {
            401 -> AiError(AiError.Kind.KEY, R.string.err_ai_key)
            402 -> AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
            403 -> AiError(AiError.Kind.KEY, R.string.err_ai_forbidden)
            404 -> AiError(AiError.Kind.MODEL, R.string.err_ai_model)
            // crédit ou plafond épuisé : attendre ne sert à rien
            429 -> if (err?.str("type") == "insufficient_quota" || err?.str("code") == "insufficient_quota") AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
                else Providers.quota(e)
            400, 413, 415, 422 -> AiError(AiError.Kind.OTHER, R.string.err_ai_refused, (err?.str("message") ?: "").take(200))
            else -> e
        }
    }
}

/** Flux AAC de l'enregistreur : trames ADTS indépendantes, remises telles quelles dans un fichier MP4 audio. */
object Adts {
    private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    fun toM4a(b: ByteArray): ByteArray {
        require(b.size > 7 && sync(b, 0)) { "pas un flux ADTS" }
        val obj = ((b[2].toInt() and 0xC0) shr 6) + 1; val fi = (b[2].toInt() and 0x3C) shr 2
        val ch = ((b[2].toInt() and 1) shl 2) or ((b[3].toInt() and 0xC0) shr 6)
        require(fi < RATES.size && ch in 1..2) { "en-tête ADTS inconnu" }
        val fmt = android.media.MediaFormat.createAudioFormat("audio/mp4a-latm", RATES[fi], ch)
        fmt.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(byteArrayOf(((obj shl 3) or (fi shr 1)).toByte(), (((fi and 1) shl 7) or (ch shl 3)).toByte())))
        fmt.setInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
        val tmp = File.createTempFile("cours", ".m4a")
        try {
            val mux = android.media.MediaMuxer(tmp.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val track = mux.addTrack(fmt); mux.start()
                val info = android.media.MediaCodec.BufferInfo(); val buf = java.nio.ByteBuffer.wrap(b)
                var i = 0; var n = 0L
                while (i + 7 <= b.size && sync(b, i)) {
                    val len = ((b[i + 3].toInt() and 3) shl 11) or ((b[i + 4].toInt() and 0xFF) shl 3) or ((b[i + 5].toInt() and 0xFF) shr 5)
                    val head = if (b[i + 1].toInt() and 1 == 1) 7 else 9
                    if (len <= head || i + len > b.size) break          // dernière trame coupée
                    info.set(i + head, len - head, n * 1024 * 1_000_000 / RATES[fi], android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    mux.writeSampleData(track, buf, info)
                    i += len; n++
                }
                require(n > 0) { "aucune trame" }
                mux.stop()
            } finally { mux.release() }
            return tmp.readBytes()
        } catch (e: IllegalStateException) { throw IllegalArgumentException(e) } finally { tmp.delete() }
    }

    private fun sync(b: ByteArray, i: Int) = b[i] == 0xFF.toByte() && (b[i + 1].toInt() and 0xF6) == 0xF0
}
