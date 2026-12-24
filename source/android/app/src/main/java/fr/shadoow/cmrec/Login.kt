package fr.shadoow.cmrec

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom

/** Service auquel on se relie avec son compte, dans le navigateur, sans clé à copier. */
interface AccountProvider : AiProvider {
    /** page où suivre son utilisation ou ajouter du crédit */
    val accountUrl: String
    val intro: Int
    val accountLabel: Int
    /** page à ouvrir. back : adresse de retour sur ce téléphone. */
    fun authorizeUrl(ctx: Context, back: String, t: Login.Try): String
    /** Échange le code reçu contre un accès, et l'enregistre chiffré. */
    fun finish(ctx: Context, back: String, t: Login.Try, q: Map<String, String>)
    /** nom du compte relié, s'il est connu */
    fun who(ctx: Context): String?
    /** Retire l'accès. Renvoie faux si le service n'a pas pu le confirmer. */
    fun leave(ctx: Context): Boolean
}

/**
 * Connexion par le navigateur (OAuth avec PKCE). Aucun secret dans l'appli : le navigateur revient sur une
 * adresse du téléphone lui-même (127.0.0.1), et le code reçu ne sert à rien sans la preuve gardée ici.
 */
object Login {
    class Try {
        val state = random(); val nonce = random(); val verifier = random()
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
    enum class Phase { NONE, WAIT, DONE, FAILED }
    data class State(val id: String = "", val phase: Phase = Phase.NONE, val error: Throwable? = null)

    val state = MutableStateFlow(State())
    private const val PATH = "/auth/callback"
    private const val PORT = 1455
    private const val LIMIT_MS = 10 * 60_000L

    private class Pending(val p: AccountProvider, val t: Try, val door: ServerSocket) { val back = "http://127.0.0.1:${door.localPort}$PATH" }
    @Volatile private var pending: Pending? = null

    fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun random() = b64(ByteArray(32).also { SecureRandom().nextBytes(it) })

    /** Ouvre l'adresse de retour, puis donne la page à montrer dans le navigateur. */
    @Synchronized fun begin(ctx: Context, p: AccountProvider): String {
        cancel()
        val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val door = try { ServerSocket(PORT, 5, here) } catch (e: IOException) { ServerSocket(0, 5, here) }
        val n = Pending(p, Try(), door); pending = n
        state.value = State(p.id, Phase.WAIT)
        return p.authorizeUrl(ctx, n.back, n.t)
    }

    @Synchronized fun cancel() { pending?.let { runCatching { it.door.close() } }; pending = null; state.value = State() }
    fun clear() { if (state.value.phase != Phase.WAIT) state.value = State() }

    /** Attend le retour du navigateur. Bloquant. */
    fun await(ctx: Context) {
        val n = pending ?: return; val end = System.currentTimeMillis() + LIMIT_MS
        var error: Throwable? = UserError(R.string.err_login)
        try {
            n.door.soTimeout = 2000
            while (System.currentTimeMillis() < end && pending === n) {
                val s = try { n.door.accept() } catch (e: SocketTimeoutException) { continue }
                val over = s.use { answer(ctx, n, it) } ?: continue
                error = over.exceptionOrNull(); break
            }
        } catch (e: IOException) { }        // adresse fermée : annulé
        finally { runCatching { n.door.close() } }
        synchronized(this) {
            if (pending !== n) return
            pending = null
            state.value = State(n.p.id, if (error == null) Phase.DONE else Phase.FAILED, error)
        }
    }

    /** null : requête étrangère à cette connexion, on continue d'attendre. */
    private fun answer(ctx: Context, n: Pending, s: Socket): Result<Unit>? {
        try {
            s.soTimeout = 5000
            val line = firstLine(s).split(' ')
            val target = line.getOrNull(1) ?: ""
            if (line[0] != "GET" || target.substringBefore('?') != PATH) { reply(s, "404 Not Found", ""); return null }
            val q = target.substringAfter('?', "").split('&').filter { '=' in it }
                .associate { runCatching { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("" to "") }
            // une autre appli du téléphone pourrait appeler cette adresse : sans le bon état, rien ne change
            if (q["state"] != n.t.state) { reply(s, "400 Bad Request", page(ctx, R.string.err_login)); return null }
            val r = runCatching {
                if (q["error"] != null || q["code"].isNullOrBlank()) throw UserError(R.string.err_login)
                n.p.finish(ctx, n.back, n.t, q)
                Providers.choose(ctx, Role.WRITE, n.p); Providers.assign(ctx); Providers.clearAside()
                Processing.resync(ctx, RecState.live.value?.sid)
            }
            runCatching { reply(s, "200 OK", page(ctx, if (r.isSuccess) R.string.login_page_ok else R.string.err_login)) }
            return r
        } catch (e: IOException) { return null }
    }

    private fun firstLine(s: Socket): String {
        val b = StringBuilder(); val i = s.getInputStream().buffered()
        while (b.length < 16_384) { val c = i.read(); if (c < 0 || c == '\n'.code) break; b.append(c.toChar()) }
        // le reste des en-têtes est lu avant de répondre, sinon le navigateur voit une coupure
        var last = 0; var left = 65_536
        while (left-- > 0) { val c = i.read(); if (c < 0) break; if (c == '\n'.code) { if (last == 0) break; last = 0 } else if (c != '\r'.code) last++ }
        return b.toString().trim()
    }

    private fun reply(s: Socket, code: String, html: String) {
        val b = html.toByteArray()
        s.getOutputStream().run {
            write(("HTTP/1.1 $code\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nCache-Control: no-store\r\n" +
                "Referrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray()); write(b); flush()
        }
    }

    private fun page(ctx: Context, text: Int): String {
        val lang = Lang.shown(ctx)
        fun t(id: Int) = android.text.TextUtils.htmlEncode(ctx.tr(id))
        return """<!doctype html><html lang="$lang" dir="${if (lang == "ar") "rtl" else "ltr"}"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CM recorder</title><body style="margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:28px;background:#1F3A5F;color:#fff;font:20px/1.5 sans-serif;text-align:center">
<div style="padding:0 24px">${t(text)}</div><a href="${ctx.packageName}://retour" style="background:#fff;color:#1F3A5F;padding:14px 28px;border-radius:28px;text-decoration:none;font-weight:bold">${t(R.string.login_back)}</a></body></html>"""
    }
}

/** Garde l'appli éveillée pendant que l'utilisateur est dans son navigateur. */
class LoginService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startForeground(Notifs.ID_LOGIN, Notifs.login(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        Thread { try { Login.await(applicationContext) } finally { stopSelf(id) } }.start()
        return START_NOT_STICKY
    }
}

/**
 * ChatGPT avec le compte de l'utilisateur (« Sign in with ChatGPT », parcours des applis ouvertes ou personnelles :
 * developers.openai.com/siwc/token-sharing-open-source). L'usage est pris sur son abonnement.
 * Ce parcours n'accepte ni audio ni transcription : ChatGPT y rédige seulement.
 */
object ChatGpt : AccountProvider {
    override val id = "chatgpt"
    override val name = "ChatGPT (OpenAI)"
    override val brand = "ChatGPT"
    override val keyUrl = ""
    override val steps = 0
    override val roles = setOf(Role.WRITE)
    override val data = R.string.data_chatgpt
    override val accountUrl = "https://chatgpt.com/settings/usage"
    override val accountLabel = R.string.login_usage
    override val intro = R.string.login_chatgpt

    private const val ISSUER = "https://auth.openai.com"
    private const val RESOURCE = "https://api.openai.com/v1"
    private const val PLAN = "chatgpt.tokens.use.direct"
    private const val NEW = "dynamic_agent_client"
    private val slot = Secrets.ai(id)
    private fun url(p: String) = Endpoints.openaiAuth + p

    override fun authorizeUrl(ctx: Context, back: String, t: Login.Try): String {
        val prefs = Prefs(ctx); val known = prefs.chatgptClient
        val q = mutableListOf("client_id" to known.ifEmpty { NEW })
        if (known.isEmpty()) q += "agent_name_hint" to "CM recorder"
        q += listOf("ext_agent_host_id" to prefs.hostId, "response_type" to "code", "redirect_uri" to back,
            "scope" to "openid profile email offline_access resource.invoke $PLAN", "resource" to RESOURCE,
            "state" to t.state, "nonce" to t.nonce, "code_challenge" to t.challenge, "code_challenge_method" to "S256")
        return url("/authorize?") + q.joinToString("&") { "${it.first}=${Http.enc(it.second)}" }
    }

    override fun finish(ctx: Context, back: String, t: Login.Try, q: Map<String, String>) {
        val prefs = Prefs(ctx); val known = prefs.chatgptClient; val got = q["client_id"].orEmpty()
        val client = known.ifEmpty { got }
        if (client.isEmpty() || (known.isNotEmpty() && got.isNotEmpty() && got != known) || (q["iss"] ?: ISSUER) != ISSUER) throw UserError(R.string.err_login)
        val o = try {
            Http.obj("POST", url("/oauth/token"), body = Http.form("grant_type" to "authorization_code", "client_id" to client, "code" to q.getValue("code"),
                "code_verifier" to t.verifier, "redirect_uri" to back, "resource" to RESOURCE))
        } catch (e: HttpError) {
            if (e.code >= 500) throw e
            if ("invalid_client" in e.body) prefs.chatgptClient = ""       // inscription perdue chez OpenAI : la prochaine en crée une autre
            throw UserError(R.string.err_login)
        }
        // jeton reçu directement d'OpenAI en HTTPS : on vérifie qu'il répond bien à cette demande
        val c = claims(o.optString("id_token")) ?: throw UserError(R.string.err_login)
        val aud = c.opt("aud").let { a -> if (a is org.json.JSONArray) (0 until a.length()).map { a.optString(it) } else listOf(a.toString()) }
        if (c.optString("iss") != ISSUER || client !in aud || c.optString("nonce") != t.nonce || c.optLong("exp") * 1000 < System.currentTimeMillis() - 300_000)
            throw UserError(R.string.err_login)
        prefs.chatgptClient = client
        if (PLAN !in (o.str("scope") ?: q["scope"].orEmpty()).split(' ')) throw UserError(R.string.err_login_plan)
        save(ctx, JSONObject().put("client", client).put("mail", c.optString("email")), o)
    }

    private fun claims(jwt: String): JSONObject? = runCatching {
        JSONObject(Base64.decode(jwt.split('.')[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).decodeToString()) }.getOrNull()

    private fun save(ctx: Context, old: JSONObject, o: JSONObject) {
        if (o.str("access_token").isNullOrBlank()) throw UserError(R.string.err_answer)
        Secrets.set(ctx, slot, old.put("access", o.getString("access_token")).put("refresh", o.str("refresh_token") ?: old.optString("refresh"))
            .put("until", System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000).toString())
    }

    private fun load(ctx: Context) = Secrets.get(ctx, slot)?.let { runCatching { JSONObject(it) }.getOrNull() }
    override fun who(ctx: Context) = load(ctx)?.optString("mail")?.ifBlank { null }

    /** Accès valable une heure, renouvelé un peu avant. Un seul renouvellement à la fois : l'ancien jeton ne resservira pas. */
    @Synchronized private fun token(): String {
        val ctx = App.ctx; val o = load(ctx) ?: throw AiError(AiError.Kind.KEY, R.string.err_login_again)
        if (System.currentTimeMillis() < o.optLong("until") - 300_000) return o.getString("access")
        val n = try {
            Http.obj("POST", url("/oauth/token"), body = Http.form("grant_type" to "refresh_token", "client_id" to o.getString("client"),
                "refresh_token" to o.getString("refresh"), "resource" to RESOURCE))
        } catch (e: HttpError) {
            if (e.code == 429) throw Providers.quota(e)
            if (e.code >= 500) throw e
            Secrets.set(ctx, slot, null)            // accès retiré ou trop ancien : il faut se reconnecter
            throw AiError(AiError.Kind.KEY, R.string.err_login_again)
        }
        save(ctx, o, n); return n.getString("access_token")
    }

    @Synchronized override fun leave(ctx: Context): Boolean {
        val o = load(ctx)
        val ok = o != null && runCatching { Http.text("POST", url("/oauth/revoke"), body = Http.form("token" to o.getString("refresh"),
            "token_type_hint" to "refresh_token", "client_id" to o.getString("client"))) }.isSuccess
        Secrets.set(ctx, slot, null); return ok
    }

    private fun headers() = mapOf("Authorization" to "Bearer ${token()}")

    override fun models(key: String): List<AiModel> {
        val o = guarded { Http.obj("GET", "${Endpoints.openai}/v1/models", headers()) }
        return o.optJSONArray("models")?.objects()?.filter { (it.str("visibility") ?: "list") == "list" }
            ?.map { m -> m.optString("slug").let { AiModel(it, m.optString("display_name").ifBlank { it }, 0) } }?.filter { it.id.isNotBlank() } ?: emptyList()
    }

    override fun ranked(models: List<AiModel>, role: Role) = if (role == Role.LISTEN) emptyList() else OpenAi.ranked(models, role).ifEmpty { models.take(2) }
    override fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String =
        throw AiError(AiError.Kind.OTHER, R.string.err_ai_none)

    override fun write(key: String, model: AiModel, instructions: String, text: String): String = guarded {
        OpenAi.respond(headers(), model, instructions, org.json.JSONArray().put(JSONObject().put("type", "message").put("role", "user")
            .put("content", org.json.JSONArray().put(JSONObject().put("type", "input_text").put("text", text))))) }

    private fun <T> guarded(f: () -> T): T = try { f() } catch (e: HttpError) {
        val err = e.json?.optJSONObject("error"); val code = err?.str("code") ?: ""
        throw when {
            // OpenAI ne dit pas quand la limite se libère : on retente d'heure en heure
            e.code == 429 && "usage_limit" in code -> AiError(AiError.Kind.QUOTA, R.string.err_plan_limit, resumeAt = System.currentTimeMillis() + 3_600_000)
            e.code == 429 -> Providers.quota(e)
            e.code == 401 -> AiError(AiError.Kind.KEY, R.string.err_login_again)
            e.code == 403 -> AiError(AiError.Kind.OTHER, R.string.err_login_plan)
            e.code == 404 -> AiError(AiError.Kind.MODEL, R.string.err_ai_model)
            e.code == 400 || e.code == 413 -> AiError(AiError.Kind.OTHER, R.string.err_ai_refused, (err?.str("message") ?: "").take(200))
            else -> e
        }
    }
}

/**
 * OpenRouter : intermédiaire qui donne accès aux modèles de Google, OpenAI et Anthropic avec un seul compte.
 * Les fournisseurs qui réutilisent les données sont refusés à chaque demande (data_collection : deny).
 */
object OpenRouter : AccountProvider {
    override val id = "openrouter"
    override val name = "OpenRouter"
    override val brand = "OpenRouter"
    override val keyUrl = ""
    override val steps = 0
    override val roles = setOf(Role.LISTEN, Role.WRITE)
    override val data = R.string.data_openrouter
    override val accountUrl = "https://openrouter.ai/settings/credits"
    override val accountLabel = R.string.login_credit
    override val intro = R.string.login_openrouter

    private val slot = Secrets.ai(id)
    private const val MAX_OUT = 32_000          // OpenRouter réserve le crédit correspondant : inutile de demander plus
    private val HEARS = listOf("openai/gpt-transcribe", "google/gemini-3.5-transcribe", "openai/whisper-large-v3-turbo")
    /** familles proposées, dans l'ordre d'essai */
    private val FAMILY = Regex("(google/gemini-V-flash|anthropic/claude-sonnet-V|openai/gpt-V-sol|google/gemini-V-flash-lite|anthropic/claude-(?:opus|haiku)-V|openai/gpt-V-(?:terra|luna|astra))"
        .replace("V", "\\d+(?:\\.\\d+)?"))
    private val ORDER = listOf("google/gemini-#-flash", "anthropic/claude-sonnet-#", "openai/gpt-#-sol")
    private val NUM = Regex("(?<=-)(\\d+)(?:\\.(\\d+))?(?=-|$)")
    private fun family(id: String) = NUM.replace(id, "#")
    private fun version(id: String) = NUM.find(id)?.groupValues?.let { it[1].toInt() * 100 + (it[2].toIntOrNull() ?: 0) } ?: 0

    override fun authorizeUrl(ctx: Context, back: String, t: Login.Try) = "${Endpoints.openrouter}/auth?callback_url=${Http.enc(back)}" +
        "&code_challenge=${t.challenge}&code_challenge_method=S256&key_label=${Http.enc("CM recorder")}&state=${t.state}"

    override fun finish(ctx: Context, back: String, t: Login.Try, q: Map<String, String>) {
        val o = try { Http.obj("POST", "${Endpoints.openrouter}/api/v1/auth/keys", body = Http.json(JSONObject().put("code", q.getValue("code"))
            .put("code_verifier", t.verifier).put("code_challenge_method", "S256"))) }
        catch (e: HttpError) { throw if (e.code >= 500) e else UserError(R.string.err_login) }
        Secrets.set(ctx, slot, o.str("key")?.ifBlank { null } ?: throw UserError(R.string.err_answer))
    }

    override fun who(ctx: Context): String? = null
    override fun leave(ctx: Context): Boolean { Secrets.set(ctx, slot, null); return false }

    private fun headers(key: String) = mapOf("Authorization" to "Bearer $key", "X-Title" to "CM recorder")
    private fun deny() = JSONObject().put("data_collection", "deny")

    override fun models(key: String): List<AiModel> {
        fun list(p: String) = guarded { Http.obj("GET", "${Endpoints.openrouter}/api/v1/$p", headers(key)) }.optJSONArray("data")?.objects() ?: emptyList()
        fun m(o: JSONObject, listen: Boolean) = AiModel(o.optString("id"), o.optString("name").substringAfter(": "),
            o.optJSONObject("top_provider")?.optInt("max_completion_tokens") ?: 0, listen)
        val write = list("models").filter { FAMILY.matches(it.optString("id")) }.groupBy { family(it.optString("id")) }
            .map { (_, l) -> l.maxBy { version(it.optString("id")) } }.map { m(it, false) }.sortedBy { it.id }
        return write + list("audio/transcriptions/models").map { m(it, true) }
    }

    override fun usable(models: List<AiModel>, role: Role) = models.filter { it.listen == (role == Role.LISTEN) }
    override fun ranked(models: List<AiModel>, role: Role): List<AiModel> {
        val l = usable(models, role)
        val best = if (role == Role.LISTEN) HEARS.mapNotNull { h -> l.firstOrNull { it.id == h } } else ORDER.mapNotNull { f -> l.firstOrNull { family(it.id) == f } }
        return best.ifEmpty { l.take(2) }
    }

    override fun transcribe(key: String, model: AiModel, audio: ByteArray, instructions: String, context: String): String {
        val m4a = try { Adts.toM4a(audio) } catch (e: IllegalArgumentException) { throw AiError(AiError.Kind.BLOCKED, R.string.err_audio) }
        val body = JSONObject().put("model", model.id).put("provider", deny())
            .put("input_audio", JSONObject().put("format", "m4a").put("data", Base64.encodeToString(m4a, Base64.NO_WRAP)))
        if (context.isNotBlank()) body.put("prompt", context)
        return guarded { Http.call("POST", "${Endpoints.openrouter}/api/v1/audio/transcriptions", headers(key), Http.json(body), readTimeoutMs = 300_000) { it.readBytes().decodeToString() } }
            .let { t -> runCatching { JSONObject(t).getString("text") }.getOrElse { throw IOException("réponse illisible") } }.trim()
    }

    override fun write(key: String, model: AiModel, instructions: String, text: String): String {
        fun msg(role: String, t: String) = JSONObject().put("role", role).put("content", t)
        val body = JSONObject().put("model", model.id).put("stream", true).put("provider", deny())
            .put("max_tokens", if (model.maxOutput > 0) minOf(model.maxOutput, MAX_OUT) else MAX_OUT)
            .put("messages", org.json.JSONArray().put(msg("system", instructions)).put(msg("user", text)))
        val out = StringBuilder(); var end: String? = null
        guarded {
            Http.call("POST", "${Endpoints.openrouter}/api/v1/chat/completions", headers(key), Http.json(body), readTimeoutMs = 300_000) { inp ->
                Http.events(inp) { o ->
                    o.optJSONObject("error")?.let { throw HttpError(it.optInt("code", 500), o.toString(), null) }
                    val c = o.optJSONArray("choices")?.optJSONObject(0) ?: return@events
                    c.optJSONObject("delta")?.str("content")?.let { out.append(it) }
                    c.str("finish_reason")?.let { end = it }
                }
            }
        }
        return when (end) {
            "stop" -> out.toString()
            null, "error" -> throw IOException("réponse interrompue")
            "length" -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_too_long)
            else -> throw AiError(AiError.Kind.BLOCKED, R.string.err_ai_blocked, end!!)
        }
    }

    private fun <T> guarded(f: () -> T): T = try { f() } catch (e: HttpError) {
        throw when (e.code) {
            401 -> AiError(AiError.Kind.KEY, R.string.err_login_again)
            402 -> AiError(AiError.Kind.OTHER, R.string.err_ai_credit)
            404 -> AiError(AiError.Kind.MODEL, R.string.err_ai_model)      // aussi : aucun fournisseur respectueux des données
            408 -> HttpError(504, e.body, null)                            // trop long pour ce fournisseur : nouvel essai, puis autre modèle
            429 -> Providers.quota(e)
            400, 403, 413 -> AiError(AiError.Kind.OTHER, R.string.err_ai_refused, (e.json?.optJSONObject("error")?.str("message") ?: "").take(200))
            else -> e
        }
    }
}
