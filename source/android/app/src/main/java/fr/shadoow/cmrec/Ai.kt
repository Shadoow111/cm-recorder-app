package fr.shadoow.cmrec

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime

data class AiModel(val id: String, val label: String, val maxOutput: Int, /** ne fait que transcrire */ val listen: Boolean = false)

/** Erreur du fournisseur. kind décide de la suite : attendre, redemander une clé, ou s'arrêter. */
class AiError(val kind: Kind, res: Int, vararg args: Any, val resumeAt: Long = 0) : UserError(res, *args) {
    enum class Kind { KEY, QUOTA, BLOCKED, MODEL, OTHER }
    /** service concerné, affiché devant le message */
    var who = ""
}

/** Les deux tâches, qui peuvent être confiées à deux services différents. */
enum class Role { LISTEN, WRITE }

/**
 * Fournisseur d'IA. Pour en ajouter un : implémenter cette interface et l'ajouter à [Providers.all].
 * Tous les appels sont bloquants (à faire hors du fil principal).
 */
interface AiProvider {
    val id: String
    val name: String
    /** nom court */
    val brand: String
    /** page où créer une clé, et étapes pour y arriver */
    val keyUrl: String
    val steps: Int
    /** ce que ce service fait des données reçues, en une phrase */
    val data: Int
    /** ce que ce service sait faire */
    val roles: Set<Role>
    fun models(key: String): List<AiModel>
    /** modèles que l'utilisateur peut choisir pour cette tâche */
    fun usable(models: List<AiModel>, role: Role): List<AiModel> = models
    /** modèles à essayer quand l'utilisateur ne choisit pas, du préféré au dernier recours */
    fun ranked(models: List<AiModel>, role: Role): List<AiModel>
    /** audio : trames AAC de l'enregistreur (ADTS). context : matière du cours. */
    fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String
    fun write(key: String, model: AiModel, instructions: String, text: String): String
}

object Providers {
    val all: List<AiProvider> = listOf(Gemini, ChatGpt, OpenAi, OpenRouter, Claude)
    /** ChatGPT s'utilise avec un compte ou avec une clé : un seul choix à l'écran */
    val shown: List<AiProvider> get() = all - ChatGpt
    fun get(id: String) = all.firstOrNull { it.id == id } ?: all.first()

    fun of(ctx: Context, role: Role): AiProvider =
        get(Prefs(ctx).run { if (role == Role.LISTEN) listener else writer }).takeIf { role in it.roles } ?: Gemini
    fun choose(ctx: Context, role: Role, p: AiProvider) = Prefs(ctx).run { if (role == Role.LISTEN) listener = p.id else writer = p.id }
    fun hasKey(ctx: Context, p: AiProvider) = Secrets.has(ctx, Secrets.ai(p.id))
    fun key(ctx: Context, p: AiProvider) = Secrets.get(ctx, Secrets.ai(p.id))
    /** Les deux tâches ont un service et sa clé : un enregistrement peut devenir un PDF. */
    fun ready(ctx: Context) = Role.entries.all { hasKey(ctx, of(ctx, it)) }

    /** Une clé vient d'être ajoutée ou retirée : une tâche sans clé passe à un service qui en a une. */
    fun assign(ctx: Context) = Role.entries.forEach { r ->
        if (!hasKey(ctx, of(ctx, r))) all.firstOrNull { r in it.roles && hasKey(ctx, it) }?.let { choose(ctx, r, it) }
    }

    private val cache = HashMap<String, Pair<Long, List<AiModel>>>()

    /** Liste des modèles, gardée une heure en mémoire. */
    @Synchronized
    fun models(p: AiProvider, key: String, fresh: Boolean = false): List<AiModel> {
        val now = System.currentTimeMillis()
        val tag = p.id + key.hashCode()
        cache[tag]?.let { if (!fresh && now - it.first < 3_600_000) return it.second }
        return p.models(key).also { cache[tag] = now to it }
    }

    /** Modèles à essayer : celui choisi s'il existe encore, sinon le choix automatique et ses remplaçants. */
    fun candidates(ctx: Context, p: AiProvider, key: String, role: Role): List<AiModel> {
        val l = models(p, key); val mine = Prefs(ctx).model(p.id)
        p.usable(l, role).firstOrNull { it.id == mine }?.let { return listOf(it) }
        return p.ranked(l, role).ifEmpty { throw AiError(AiError.Kind.MODEL, R.string.err_ai_no_model) }
    }

    /** modèles saturés ou au bout de leur quota, laissés de côté un moment */
    private val aside = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun clearAside() = aside.clear()

    /** Lance f avec le premier modèle disponible. Un modèle saturé ou sans quota laisse la place au suivant. */
    suspend fun <T> withModel(ctx: Context, p: AiProvider, key: String, role: Role, f: suspend (AiModel) -> T): T =
        try { pick(ctx, p, key, role, f) } catch (e: AiError) { e.who = p.brand; throw e }

    private suspend fun <T> pick(ctx: Context, p: AiProvider, key: String, role: Role, f: suspend (AiModel) -> T): T {
        val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { candidates(ctx, p, key, role) }
        val ready = all.filter { (aside[it.id] ?: 0) < System.currentTimeMillis() }.ifEmpty { all }
        val errors = mutableListOf<Exception>()
        for (m in ready) {
            try { return f(m) } catch (e: AiError) {
                if (e.kind != AiError.Kind.QUOTA && e.kind != AiError.Kind.MODEL) throw e
                errors += e; aside[m.id] = maxOf(e.resumeAt, System.currentTimeMillis() + 600_000)
            } catch (e: HttpError) {
                if (e.code < 500) throw e
                errors += e; aside[m.id] = System.currentTimeMillis() + 600_000
            } catch (e: java.net.SocketTimeoutException) {
                errors += e; aside[m.id] = System.currentTimeMillis() + 600_000
            }
        }
        // saturation passagère : on réessaie bientôt ; sinon on attend le premier quota qui se libère
        aside.clear()
        throw errors.firstOrNull { it !is AiError } ?: errors.filterIsInstance<AiError>().filter { it.kind == AiError.Kind.QUOTA }
            .minByOrNull { it.resumeAt } ?: errors.first()
    }

    /** Vérifie la clé pour de vrai : la liste des modèles ne prouve pas que la génération est permise. */
    suspend fun test(ctx: Context, p: AiProvider, key: String): AiModel {
        clearAside()
        try { models(p, key, fresh = true) } catch (e: AiError) { e.who = p.brand; throw e }
        return withModel(ctx, p, key, Role.WRITE) { m -> p.write(key, m, "Answer only with the word: ok", "Connection test."); m }
    }

    /** Limite par minute : reprise après le délai annoncé, une minute à défaut. */
    fun quota(e: HttpError) = AiError(AiError.Kind.QUOTA, R.string.err_ai_quota,
        resumeAt = System.currentTimeMillis() + (((e.retryAfterSec ?: 60.0) + 2) * 1000).toLong())
}

/**
 * API Gemini (Google AI Studio), méthode generateContent : prise en charge et sans conservation
 * des échanges, alors que l'API Interactions les enregistre par défaut.
 * Limites (docs/audio, docs/files) : AAC accepté, 20 Mo par requête audio comprise, 9 h 30 d'audio,
 * 32 jetons par seconde. Un envoi de 10 minutes pèse environ 3,2 Mo une fois encodé.
 */
object Gemini : AiProvider {
    override val id = "gemini"
    override val name = "Gemini (Google)"
    override val brand = "Gemini"
    override val steps = R.string.key_steps_gemini
    override val data = R.string.data_gemini
    override val roles = setOf(Role.LISTEN, Role.WRITE)
    override val keyUrl = "https://aistudio.google.com/apikey"

    private fun headers(key: String) = mapOf("x-goog-api-key" to key)

    override fun models(key: String): List<AiModel> {
        val out = mutableListOf<AiModel>()
        var page = ""
        do {
            val o = guarded { Http.obj("GET", "${Endpoints.gemini}/v1beta/models?pageSize=200$page", headers(key)) }
            o.optJSONArray("models")?.objects()?.forEach { m ->
                val id = m.optString("name").removePrefix("models/")
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if ("\"generateContent\"" in methods && id.startsWith("gemini-") && SPECIAL.none { it in id })
                    out += AiModel(id, m.optString("displayName", id).ifBlank { id }, m.optInt("outputTokenLimit", 8192))
            }
            val next = o.optString("nextPageToken")
            page = if (next.isBlank()) "" else "&pageToken=${Http.enc(next)}"
        } while (page.isNotEmpty())
        return out.distinctBy { it.id }
    }

    /** Modèles qui ne savent pas transcrire ou rédiger un long texte. */
    private val SPECIAL = listOf("tts", "image", "live", "embedding", "robotics", "computer", "native-audio", "transcribe", "translate", "decision", "omni", "banana")
    private val VERSION = Regex("gemini-(\\d+)(?:\\.(\\d+))?-flash(-lite)?")

    override fun ranked(models: List<AiModel>, role: Role): List<AiModel> {
        fun named(id: String) = models.filter { it.id == id }          // alias tenu à jour par Google
        fun newest(lite: Boolean) = models.mapNotNull { m -> VERSION.matchEntire(m.id)?.let { m to it.groupValues } }
            .filter { (_, g) -> (g[3].isNotEmpty()) == lite }
            .sortedByDescending { (_, g) -> g[1].toInt() * 100 + (g[2].toIntOrNull() ?: 0) }.map { it.first }
        val l = named("gemini-flash-latest") + newest(false).take(2) + named("gemini-flash-lite-latest") + newest(true).take(1)
        return l.distinctBy { it.id }.ifEmpty { models.filter { "flash" in it.id }.take(2) }.ifEmpty { models.take(1) }
    }

    override fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String =
        generate(key, model, instructions, JSONArray()
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/aac")
                .put("data", Base64.encodeToString(audio, Base64.NO_WRAP))))
            // sans demande explicite à côté de l'audio, certains modèles répondent « silence » à tort
            .put(JSONObject().put("text", "Transcribe this recording, in the language spoken.")))

    override fun write(key: String, model: AiModel, instructions: String, text: String): String =
        generate(key, model, instructions, JSONArray().put(JSONObject().put("text", text)))

    /** Réponse lue au fil de l'eau : la connexion ne reste jamais muette pendant une longue rédaction. */
    private fun generate(key: String, model: AiModel, system: String, parts: JSONArray): String {
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("maxOutputTokens", model.maxOutput.coerceIn(1024, 65_536)))
        val out = StringBuilder()
        var finish: String? = null
        guarded {
            Http.call("POST", "${Endpoints.gemini}/v1beta/models/${model.id}:streamGenerateContent?alt=sse", headers(key),
                Http.json(body), readTimeoutMs = 300_000) { inp ->
                Http.events(inp) { o ->
                    o.optJSONObject("error")?.let { throw HttpError(it.optInt("code", 500), o.toString(), null) }
                    o.optJSONObject("promptFeedback")?.str("blockReason")?.let {
                        throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, it)
                    }
                    val c = o.optJSONArray("candidates")?.optJSONObject(0) ?: return@events
                    c.optJSONObject("content")?.optJSONArray("parts")?.objects()?.forEach { p ->
                        if (!p.optBoolean("thought")) out.append(p.optString("text"))
                    }
                    c.str("finishReason")?.let { finish = it }
                }
            }
        }
        when (finish) {
            "STOP" -> return out.toString()
            null -> throw IOException("réponse interrompue")
            "MAX_TOKENS" -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_too_long)
            else -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, finish!!)
        }
    }

    private fun <T> guarded(f: () -> T): T = try { f() } catch (e: HttpError) { throw translate(e) }

    private fun translate(e: HttpError): Exception {
        val err = e.json?.optJSONObject("error")
        val raw = e.body
        return when {
            e.code == 401 || "API_KEY_INVALID" in raw || "API key not valid" in raw || "API key expired" in raw ->
                AiError(AiError.Kind.KEY, R.string.err_ai_key)
            e.code == 402 -> AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
            e.code == 403 -> AiError(AiError.Kind.KEY, R.string.err_ai_forbidden)
            e.code == 404 -> AiError(AiError.Kind.MODEL, R.string.err_ai_model)
            e.code == 429 -> {
                val day = "PerDay" in raw || "quota_exceeded" in raw
                val delay = Regex("\"retryDelay\"\\s*:\\s*\"([0-9.]+)s\"").find(raw)?.groupValues?.get(1)?.toDoubleOrNull()
                    ?: e.retryAfterSec
                val at = if (day) nextPacificMidnight() else System.currentTimeMillis() + (((delay ?: 60.0) + 2) * 1000).toLong()
                AiError(AiError.Kind.QUOTA, if (day) R.string.err_ai_quota_day else R.string.err_ai_quota, resumeAt = at)
            }
            e.code == 400 && "FAILED_PRECONDITION" in raw -> AiError(AiError.Kind.OTHER, R.string.err_ai_region)
            e.code == 400 || e.code == 413 -> AiError(AiError.Kind.OTHER, R.string.err_ai_refused, (err?.str("message") ?: "").take(200))
            else -> e       // 5xx et autres : réessai automatique
        }
    }

    /** Les quotas journaliers repartent à minuit, heure du Pacifique. */
    fun nextPacificMidnight(now: ZonedDateTime = ZonedDateTime.now(ZoneId.of("America/Los_Angeles"))): Long =
        now.withZoneSameInstant(ZoneId.of("America/Los_Angeles")).toLocalDate().plusDays(1)
            .atStartOfDay(ZoneId.of("America/Los_Angeles")).plusMinutes(5).toInstant().toEpochMilli()
}
