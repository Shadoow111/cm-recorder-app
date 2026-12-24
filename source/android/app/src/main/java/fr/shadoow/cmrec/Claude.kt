package fr.shadoow.cmrec

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * API Claude (Anthropic), Messages. Les modèles lisent du texte et des images, pas l'audio :
 * Claude rédige, un autre service transcrit.
 */
object Claude : AiProvider {
    override val id = "claude"
    override val name = "Claude (Anthropic)"
    override val brand = "Claude"
    override val keyUrl = "https://platform.claude.com/settings/keys"
    override val steps = R.string.key_steps_claude
    override val data = R.string.data_claude
    override val roles = setOf(Role.WRITE)

    private const val VERSION = "2026-10-21"
    /** une demande refusée à tort par le filtre (cours de sécurité informatique, de biologie...) est reprise par un autre modèle */
    private const val FALLBACK = "server-side-fallback-2026-07-01"
    private val CAN_FALLBACK = Regex("claude-(?:opus-5(?:-[56])?|sonnet-5-[56]|fable-5(?:-[12])?)")
    private val NAMED = Regex("claude-(opus|sonnet|haiku)-(\\d+)(?:-(\\d{1,2}))?")

    private fun headers(key: String) = mapOf("x-api-key" to key, "anthropic-version" to VERSION)

    override fun models(key: String): List<AiModel> {
        val out = mutableListOf<AiModel>(); var after = ""
        do {
            val o = guarded { Http.obj("GET", "${Endpoints.claude}/v1/models?limit=100$after", headers(key)) }
            o.optJSONArray("data")?.objects()?.forEach { m ->
                val id = m.optString("id"); out += AiModel(id, m.optString("display_name").ifBlank { id }, m.optInt("max_tokens", 8192))
            }
            val last = o.str("last_id")
            after = if (o.optBoolean("has_more") && !last.isNullOrBlank()) "&after_id=${Http.enc(last)}" else ""
        } while (after.isNotEmpty())
        return out.distinctBy { it.id }
    }

    override fun usable(models: List<AiModel>, role: Role) = if (role == Role.WRITE) models else emptyList()

    override fun ranked(models: List<AiModel>, role: Role): List<AiModel> {
        val l = usable(models, role); val known = l.mapNotNull { m -> NAMED.matchEntire(m.id)?.let { m to it.groupValues } }
        return listOf("opus", "sonnet", "haiku").mapNotNull { f ->
            known.filter { it.second[1] == f }.maxByOrNull { (_, g) -> g[2].toInt() * 100 + (g[3].toIntOrNull() ?: 0) }?.first
        }.ifEmpty { l.take(2) }
    }

    override fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String =
        throw AiError(AiError.Kind.OTHER, R.string.err_ai_none)

    override fun write(key: String, model: AiModel, instructions: String, text: String): String {
        val body = JSONObject().put("model", model.id).put("max_tokens", model.maxOutput.coerceIn(1024, 64_000)).put("stream", true)
            .put("system", instructions).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", text)))
        val h = headers(key).toMutableMap()
        if (CAN_FALLBACK.matches(model.id)) { body.put("fallbacks", "default").put("output_config", JSONObject().put("effort", "medium")); h["anthropic-beta"] = FALLBACK }
        val out = StringBuilder(); var stop: String? = null; var done = false
        guarded {
            Http.call("POST", "${Endpoints.claude}/v1/messages", h, Http.json(body), readTimeoutMs = 300_000) { inp ->
                Http.events(inp) { o ->
                    when (o.optString("type")) {
                        "content_block_delta" -> o.optJSONObject("delta")?.let { if (it.optString("type") == "text_delta") out.append(it.optString("text")) }
                        "message_delta" -> o.optJSONObject("delta")?.str("stop_reason")?.let { stop = it }
                        "message_stop" -> done = true
                        // l'erreur arrive après un code 200 : on retrouve le code habituel d'après son type
                        "error" -> throw HttpError(when (o.optJSONObject("error")?.optString("type")) {
                            "rate_limit_error" -> 429; "authentication_error" -> 401; "invalid_request_error" -> 400; "billing_error" -> 402; else -> 529
                        }, o.toString(), null)
                    }
                }
            }
        }
        if (!done) throw IOException("réponse interrompue")
        return when (stop) {
            "end_turn", "stop_sequence" -> out.toString()
            "max_tokens", "model_context_window_exceeded" -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_too_long)
            else -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, stop ?: "?")
        }
    }

    private fun <T> guarded(f: () -> T): T = try { f() } catch (e: HttpError) {
        val err = e.json?.optJSONObject("error")
        throw when (e.code) {
            401 -> AiError(AiError.Kind.KEY, R.string.err_ai_key)
            402 -> AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
            403 -> AiError(AiError.Kind.KEY, R.string.err_ai_forbidden)
            404 -> AiError(AiError.Kind.MODEL, R.string.err_ai_model)
            429 -> if (err?.optJSONObject("details")?.str("error_code") == "enforced_spend_limit_reached") AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
                else Providers.quota(e)
            400, 413 -> AiError(AiError.Kind.OTHER, R.string.err_ai_refused, (err?.str("message") ?: "").take(200))
            else -> e       // 5xx, 529 : réessai automatique
        }
    }
}
