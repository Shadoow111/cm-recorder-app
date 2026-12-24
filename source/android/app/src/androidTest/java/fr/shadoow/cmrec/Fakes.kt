package fr.shadoow.cmrec

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

fun json(o: Any, code: Int = 200) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(o.toString())
/** Le service a tout traité, mais la réponse se perd en route. */
fun lost() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

/** Les tests lisent les textes français, quelle que soit la langue de l'émulateur. */
fun speak(ctx: android.content.Context, tag: String = "fr") {
    if (Lang.shown(ctx) == tag) return
    Lang.set(ctx, tag); val end = System.currentTimeMillis() + 20_000; var shown = false
    while (Lang.shown(ctx) != tag) { check(System.currentTimeMillis() < end) { "langue $tag non appliquée : ${Lang.shown(ctx)}" }; Thread.sleep(50)
        // sans écran ouvert, Android peut attendre l'écran suivant pour appliquer la langue
        if (!shown && end - System.currentTimeMillis() < 17_000) { shown = true
            ctx.startActivity(android.content.Intent(ctx, fr.shadoow.cmrec.ui.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

abstract class Fake : Dispatcher() {
    val web = MockWebServer().also { it.dispatcher = this }
    val log = CopyOnWriteArrayList<String>()
    /** réponses imposées, consommées dans l'ordre par les requêtes qui correspondent */
    val forced = CopyOnWriteArrayList<Pair<Regex, () -> MockResponse?>>()
    abstract fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse
    override fun dispatch(request: RecordedRequest): MockResponse {
        val b = request.body.readByteArray(); val line = "${request.method} ${request.path}"
        log += line
        val f = forced.firstOrNull { it.first.containsMatchIn(line) }
        if (f != null) { forced.remove(f); f.second()?.let { return it } ?: run { answer(request.method!!, request.path!!, request, b); return lost() } }
        return answer(request.method!!, request.path!!, request, b)
    }
    fun count(r: String) = log.count { Regex(r).containsMatchIn(it) }
}

class FakeGemini(private val course: String) : Fake() {
    val writes = CopyOnWriteArrayList<JSONObject>()
    @Volatile var audioParts = 0
    @Volatile var maxAudio = 0
    @Volatile var goodKey = "cle-de-test"

    fun sse(text: String, finish: String? = "STOP"): MockResponse {
        fun ev(t: String, f: String?) = "data: " + JSONObject().put("candidates", JSONArray().put(JSONObject()
            .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))).put("finishReason", f ?: JSONObject.NULL))) + "\r\n\r\n"
        val h = text.length / 2
        return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ev(text.take(h), null) + ev(text.substring(h), finish))
    }

    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        if (r.getHeader("x-goog-api-key") != goodKey)
            return json("""{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}""", 400)
        if (p.startsWith("/v1beta/models?")) return json(JSONObject().put("models", JSONArray(listOf(
            "gemini-9.1-flash", "gemini-9.10-flash", "gemini-9.9-pro", "gemini-9.10-flash-tts").map {
            JSONObject().put("name", "models/$it").put("displayName", it).put("outputTokenLimit", 65536).put("supportedGenerationMethods", JSONArray(listOf("generateContent"))) })))
        val s = body.decodeToString()
        if ("\"inlineData\"" in s) { audioParts++; maxAudio = maxOf(maxAudio, body.size); return sse("Partie $audioParts : une clé primaire est unique. " + "Suite du cours. ".repeat(50)) }
        writes += JSONObject(s)
        return sse(course)
    }
}

/** OpenAI : transcription d'un vrai fichier M4A, rédaction au fil de l'eau. */
class FakeOpenAi(private val course: String) : Fake() {
    val writes = CopyOnWriteArrayList<JSONObject>()
    val audio = CopyOnWriteArrayList<ByteArray>()
    val fields = CopyOnWriteArrayList<String>()
    /** accès par compte, à la place d'une clé */
    @Volatile var account = "aucun"
    fun quota(code: String, type: String) = json("""{"error":{"message":"x","type":"$type","code":"$code"}}""", 429)
    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        if (r.getHeader("Authorization") == "Bearer $account" && p == "/v1/models") return json("""{"models":[{"slug":"gpt-6.2-sol","display_name":"GPT-6.2 Sol","visibility":"list"},{"slug":"cache","visibility":"hide"}]}""")
        val plan = r.getHeader("Authorization") == "Bearer $account"
        if (plan && p != "/v1/responses") return json("""{"error":{"message":"x","code":"subscription_sharing_route_not_supported"}}""", 403)
        if (!plan && r.getHeader("Authorization") != "Bearer sk-de-test") return json("""{"error":{"message":"Incorrect API key","code":"invalid_api_key"}}""", 401)
        return when (p) {
            "/v1/models" -> json(JSONObject().put("data", JSONArray(listOf("gpt-6-luna", "gpt-6.2-sol", "gpt-5.9-sol", "gpt-6.1-terra", "gpt-transcribe", "gpt-live-transcribe",
                "gpt-image-3", "text-embedding-4").map { JSONObject().put("id", it) })))
            "/v1/audio/transcriptions" -> {
                val s = String(body, Charsets.ISO_8859_1); val at = s.indexOf("\r\n\r\n", s.indexOf("name=\"file\"")) + 4
                audio += body.copyOfRange(at, s.lastIndexOf("\r\n--")); fields += body.decodeToString().take(600)
                json(JSONObject().put("text", "Partie ${audio.size} : une clé étrangère relie deux tables. " + "Suite du cours. ".repeat(50)))
            }
            else -> {
                writes += JSONObject(body.decodeToString()); val h = course.length / 2
                fun ev(o: JSONObject) = "event: ${o.getString("type")}\ndata: $o\n\n"
                fun d(t: String) = ev(JSONObject().put("type", "response.output_text.delta").put("delta", t))
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(d(course.take(h)) + d(course.substring(h)) +
                    ev(JSONObject().put("type", "response.completed").put("response", JSONObject().put("status", "completed"))))
            }
        }
    }
}

/** API Claude : modèles et Messages au fil de l'eau. */
class FakeClaude(private val course: String) : Fake() {
    val writes = CopyOnWriteArrayList<JSONObject>()
    val betas = CopyOnWriteArrayList<String>()
    fun sse(text: String, stop: String? = "end_turn", error: String? = null): MockResponse {
        fun ev(o: String) = "event: ${JSONObject(o).getString("type")}\ndata: $o\n\n"
        fun d(t: String) = ev(JSONObject().put("type", "content_block_delta").put("index", 1).put("delta", JSONObject().put("type", "text_delta").put("text", t)).toString())
        val h = text.length / 2
        return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(ev("""{"type":"message_start","message":{"model":"x"}}""") +
            ev("""{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"abc"}}""") + d(text.take(h)) + ev("""{"type":"ping"}""") + d(text.substring(h)) +
            (error?.let { ev("""{"type":"error","error":{"type":"$it","message":"x"}}""") }
                ?: (ev("""{"type":"message_delta","delta":{"stop_reason":"$stop"}}""") + ev("""{"type":"message_stop"}"""))))
    }
    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        check(r.getHeader("anthropic-version") == "2026-10-21")
        if (r.getHeader("x-api-key") != "sk-ant-de-test") return json("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""", 401)
        if (p.startsWith("/v1/models")) return json(JSONObject().put("has_more", false).put("data", JSONArray(listOf("claude-haiku-5-5", "claude-opus-5-5", "claude-sonnet-5-6", "claude-opus-5-6")
            .map { JSONObject().put("id", it).put("display_name", it).put("max_tokens", 128000) })))
        writes += JSONObject(body.decodeToString()); betas += r.getHeader("anthropic-beta") ?: ""
        return sse(course)
    }
}

/** Notion en mémoire : une page « p » qui contient déjà des blocs de l'utilisateur. */
class FakeNotion : Fake() {
    class B(val id: String, var o: JSONObject, var trash: Boolean = false, val kids: MutableList<String> = mutableListOf())
    val page = "11111111-2222-3333-4444-555555555555"
    val blocks = LinkedHashMap<String, B>()
    val uploads = HashMap<String, ByteArray>()
    var limit = 5_242_880L
    private var n = 0
    private fun id() = "aaaaaaaa-0000-0000-0000-%012d".format(++n)

    init {
        blocks[page] = B(page, JSONObject())
        listOf("Mes notes", "Ne pas toucher").forEach { add(page, para(it)) }
    }

    private fun para(t: String) = JSONObject().put("type", "paragraph").put("paragraph", JSONObject().put("rich_text", rich(t)))
    private fun rich(t: String) = JSONArray().put(JSONObject().put("type", "text").put("text", JSONObject().put("content", t)))
    fun add(parent: String, o: JSONObject, at: Int = -1): B {
        val t = o.getString("type"); val body = o.getJSONObject(t)
        body.optJSONArray("rich_text")?.objects()?.forEach { it.put("plain_text", it.getJSONObject("text").getString("content")) }
        val b = B(id(), o); blocks[b.id] = b
        blocks[parent]!!.kids.let { if (at < 0) it.add(b.id) else it.add(at, b.id) }
        return b
    }
    fun live(parent: String) = blocks[parent]!!.kids.map { blocks[it]!! }.filter { !it.trash }
    fun toggles() = live(page).filter { it.o.getString("type") == "heading_2" }
    fun pdfs() = toggles().flatMap { live(it.id) }.filter { it.o.getString("type") == "pdf" }
    fun content(b: B): ByteArray = uploads[b.o.getJSONObject("pdf").getJSONObject("file_upload").getString("id")]!!

    private fun out(b: B): JSONObject {
        val o = JSONObject(b.o.toString()).put("object", "block").put("id", b.id).put("in_trash", b.trash)
        if (o.getString("type") == "pdf") o.put("pdf", JSONObject().put("type", "file").put("file",
            JSONObject().put("url", web.url("/fichier/${b.id}").toString())))
        return o
    }

    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse = synchronized(this) {
        if (p.startsWith("/fichier/")) return MockResponse().setBody(Buffer().write(content(blocks[p.removePrefix("/fichier/")]!!)))
        if (r.getHeader("Authorization") != "Bearer ntn_test") return json("""{"object":"error","status":401,"code":"unauthorized","message":"API token is invalid."}""", 401)
        check(r.getHeader("Notion-Version") == "2026-12-01")
        val missing = json("""{"object":"error","status":404,"code":"object_not_found","message":"x"}""", 404)
        val path = p.substringBefore("?").removePrefix("/v1/"); val seg = path.split("/")
        fun j() = JSONObject(body.decodeToString())
        when {
            path == "users/me" -> json(JSONObject().put("name", "CM").put("bot", JSONObject().put("workspace_name", "Espace")
                .put("workspace_limits", JSONObject().put("max_file_upload_size_in_bytes", limit))))
            path == "search" -> json(JSONObject().put("results", JSONArray().put(pageObj())).put("has_more", false))
            seg[0] == "pages" -> if (seg[1] == page) json(pageObj()) else missing
            path == "file_uploads" -> json(JSONObject().put("id", id().also { uploads[it] = ByteArray(0) }).put("status", "pending"))
            seg[0] == "file_uploads" -> {
                val s = String(body, Charsets.ISO_8859_1); check("name=\"file\"; filename=" in s)
                val a = s.indexOf("\r\n\r\n") + 4; val z = s.lastIndexOf("\r\n--")
                uploads[seg[1]] = body.copyOfRange(a, z); json(JSONObject().put("id", seg[1]).put("status", "uploaded"))
            }
            seg.size == 3 && blocks[seg[1]] == null -> missing
            seg.size == 3 && m == "GET" -> json(JSONObject().put("results", JSONArray(live(seg[1]).map { out(it) })).put("has_more", false).put("next_cursor", JSONObject.NULL))
            seg.size == 3 && m == "PATCH" -> {
                val par = blocks[seg[1]]?.takeIf { !it.trash } ?: return missing
                val o = j(); val after = o.optJSONObject("position")?.optJSONObject("after_block")?.getString("id")
                var at = if (after == null) -1 else par.kids.indexOf(after) + 1
                json(JSONObject().put("results", JSONArray(o.getJSONArray("children").objects().map { out(add(par.id, it, if (at < 0) -1 else at++)) })))
            }
            else -> {
                val b = blocks[seg[1]] ?: return missing
                when (m) {
                    "GET" -> json(out(b))
                    "DELETE" -> { b.trash = true; json(out(b)) }
                    else -> { if (b.trash) return missing
                        val o = j(); val k = o.keys().next(); b.o.put(k, o.getJSONObject(k))
                        b.o.getJSONObject(k).optJSONArray("rich_text")?.objects()?.forEach { it.put("plain_text", it.getJSONObject("text").getString("content")) }
                        json(out(b)) }
                }
            }
        }
    }

    private fun pageObj() = JSONObject().put("object", "page").put("id", page).put("in_trash", false).put("properties",
        JSONObject().put("Nom", JSONObject().put("type", "title").put("title", JSONArray().put(JSONObject().put("plain_text", "Bases de données")))))
}

class FakeDiscord : Fake() {
    val messages = CopyOnWriteArrayList<JSONObject>()
    val me = "123456789012345678"
    val dressed = CopyOnWriteArrayList<Pair<String, JSONObject>>()
    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        check(r.getHeader("User-Agent")!!.startsWith("DiscordBot ("))
        if (r.getHeader("Authorization") != "Bot jeton-bot") return json("""{"message":"401: Unauthorized","code":0}""", 401)
        val path = p.substringBefore("?")
        return when {
            m == "PATCH" -> { dressed += path to JSONObject(body.decodeToString()); json("{}") }
            path == "/users/@me" -> json("""{"id":"999","username":"mon-bot","bot":true,"avatar":null}""")
            path == "/applications/@me" -> json("""{"id":"888","icon":null,"description":"","owner":{"id":"$me","username":"alice","global_name":"Alice"},"team":null}""")
            path == "/users/$me" -> json("""{"id":"$me","username":"alice","global_name":"Alice"}""")
            path.startsWith("/users/") && m == "GET" -> json("""{"message":"Unknown User","code":10013}""", 404)
            path == "/users/@me/channels" -> json("""{"id":"777","type":1}""")
            m == "GET" -> json(JSONArray(messages.reversed()))
            else -> {
                val s = String(body, Charsets.ISO_8859_1); val o: JSONObject
                val id = ((System.currentTimeMillis() - 1_420_070_400_000L) shl 22).toString()
                if (s.startsWith("{")) o = JSONObject(body.decodeToString()) else {
                    val a = s.indexOf("{"); o = JSONObject(String(s.substring(a, s.indexOf("\r\n--", a)).toByteArray(Charsets.ISO_8859_1)))
                    val f = s.indexOf("\r\n\r\n", s.indexOf("name=\"files[0]\"")) + 4
                    o.put("attachments", JSONArray().put(JSONObject().put("filename", Regex("filename=\"([^\"]+)\"").find(s)!!.groupValues[1]).put("size", s.lastIndexOf("\r\n--") - f)))
                }
                check(o.getJSONObject("allowed_mentions").getJSONArray("parse").length() == 0)
                messages += o.put("id", id); json(JSONObject().put("id", id))
            }
        }
    }
}

/** Connexion OpenAI : échange du code, renouvellement, retrait. Chaque jeton de renouvellement ne sert qu'une fois. */
class FakeOpenAiAuth(private val api: FakeOpenAi) : Fake() {
    val asked = CopyOnWriteArrayList<Map<String, String>>()
    var nonce = ""; var challenge = ""; var scope = "openid email offline_access resource.invoke chatgpt.tokens.use.direct"; var life = 3600
    private var n = 0; private var refresh = ""
    private fun tokens(): JSONObject {
        n++; refresh = "renouvellement-$n"; api.account = "acces-$n"
        val c = JSONObject().put("iss", "https://auth.openai.com").put("aud", JSONArray().put("oaiapp_essai")).put("nonce", nonce).put("email", "alice@example.org").put("exp", System.currentTimeMillis() / 1000 + 3600)
        return JSONObject().put("access_token", api.account).put("refresh_token", refresh).put("expires_in", life).put("scope", scope).put("id_token", "e30." + Login.b64(c.toString().toByteArray()) + ".x")
    }
    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        val f = body.decodeToString().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }; asked += f
        check(f["client_id"] == "oaiapp_essai")
        return when {
            p == "/oauth/revoke" -> { check(f["token"] == refresh); MockResponse() }
            f["grant_type"] == "authorization_code" -> {
                val proof = Login.b64(java.security.MessageDigest.getInstance("SHA-256").digest(f.getValue("code_verifier").toByteArray()))
                if (f["code"] == "code-bon" && proof == challenge) json(tokens()) else json("""{"error":"invalid_grant"}""", 400)
            }
            f["refresh_token"] == refresh -> json(tokens())
            else -> json("""{"error":{"code":"refresh_token_reused"}}""", 401)
        }
    }
}

class FakeOpenRouter(private val course: String) : Fake() {
    val writes = CopyOnWriteArrayList<JSONObject>()
    val audio = CopyOnWriteArrayList<JSONObject>()
    var challenge = ""
    override fun answer(m: String, p: String, r: RecordedRequest, body: ByteArray): MockResponse {
        fun list(vararg s: String) = json(JSONObject().put("data", JSONArray(s.map { JSONObject().put("id", it).put("name", "Marque: $it").put("top_provider", JSONObject().put("max_completion_tokens", 65536)) })))
        if (p == "/api/v1/auth/keys") {
            val o = JSONObject(body.decodeToString())
            val ok = o.getString("code") == "code-bon" && Login.b64(java.security.MessageDigest.getInstance("SHA-256").digest(o.getString("code_verifier").toByteArray())) == challenge
            return if (ok) json("""{"key":"sk-or-essai","user_id":"u"}""") else json("""{"error":{"code":403,"message":"Invalid code"}}""", 403)
        }
        if (r.getHeader("Authorization") != "Bearer sk-or-essai") return json("""{"error":{"code":401,"message":"x"}}""", 401)
        return when (p) {
            "/api/v1/models" -> list("google/gemini-3.8-flash", "google/gemini-3.10-flash", "google/gemini-3.8-flash:batch", "google/gemini-nano-banana-3", "anthropic/claude-sonnet-5.6", "openai/gpt-6.2-sol", "openai/gpt-6.2-sol-pro", "z-ai/glm-5.3:free")
            "/api/v1/audio/transcriptions/models" -> list("openai/whisper-1", "openai/whisper-large-v3-turbo", "openai/gpt-transcribe")
            "/api/v1/audio/transcriptions" -> { audio += JSONObject(body.decodeToString()); json(JSONObject().put("text", "Partie ${audio.size} : une clé étrangère relie deux tables. " + "Suite du cours. ".repeat(50))) }
            else -> {
                writes += JSONObject(body.decodeToString()); val h = course.length / 2
                fun ev(t: String, end: String?) = "data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", t)).put("finish_reason", end ?: JSONObject.NULL))) + "\n\n"
                MockResponse().setHeader("Content-Type", "text/event-stream").setBody(": OPENROUTER PROCESSING\n\n" + ev(course.take(h), null) + ev(course.substring(h), "stop") + "data: [DONE]\n\n")
            }
        }
    }
}
