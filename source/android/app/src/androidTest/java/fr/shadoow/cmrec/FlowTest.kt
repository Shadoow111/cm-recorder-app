package fr.shadoow.cmrec

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Parcours complets, avec de faux services Gemini, Notion et Discord et le vrai serveur de stockage. */
@RunWith(AndroidJUnit4::class)
class FlowTest {
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val args = InstrumentationRegistry.getArguments()
    private val course = InstrumentationRegistry.getInstrumentation().context.assets.open("cours_exemple.md").use { it.readBytes().decodeToString() }
    private lateinit var ai: FakeGemini
    private lateinit var openai: FakeOpenAi
    private lateinit var claude: FakeClaude
    private lateinit var auth: FakeOpenAiAuth
    private lateinit var router: FakeOpenRouter
    private lateinit var notion: FakeNotion
    private lateinit var discord: FakeDiscord

    private fun wipe() {
        WorkManager.getInstance(ctx).cancelAllWork().result.get(); Thread.sleep(300)
        listOf("sessions", "courses", "pdfs", "transcripts", "prompt", "subjects.json").forEach { File(ctx.filesDir, it).deleteRecursively() }
        listOf("cmrec", "secrets").forEach { ctx.getSharedPreferences(it, 0).edit().clear().commit() }
        ctx.cacheDir.deleteRecursively(); ctx.cacheDir.mkdirs()
        Subjects.refresh(ctx); Courses.refresh(ctx); Sessions.refresh(ctx); speak(ctx)
    }

    @Before fun setUp() {
        Endpoints.update = "http://127.0.0.1:9"
        wipe(); Providers.clearAside()
        ai = FakeGemini(course); openai = FakeOpenAi(course); claude = FakeClaude(course); auth = FakeOpenAiAuth(openai); router = FakeOpenRouter(course); notion = FakeNotion(); discord = FakeDiscord()
        Endpoints.gemini = ai.web.url("/").toString().trimEnd('/')
        Endpoints.openai = openai.web.url("/").toString().trimEnd('/')
        Endpoints.openaiAuth = auth.web.url("/").toString().trimEnd('/')
        Endpoints.openrouter = router.web.url("/").toString().trimEnd('/')
        Endpoints.claude = claude.web.url("/").toString().trimEnd('/')
        Endpoints.notion = notion.web.url("/").toString().trimEnd('/')
        Endpoints.discord = discord.web.url("/").toString().trimEnd('/')
        Secrets.set(ctx, Secrets.ai("gemini"), "cle-de-test")
    }

    @After fun tearDown() { Login.cancel(); wipe(); listOf(ai, openai, claude, auth, router, notion, discord).forEach { it.web.shutdown() } }

    private fun wait(what: String, sec: Int = 90, f: () -> Boolean) {
        val end = System.currentTimeMillis() + sec * 1000
        while (!f()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what\nsessions=${Sessions.all.value}\ncours=${Courses.all.value}\n${ai.log}\n${notion.log}\n${discord.log}")
            Thread.sleep(100)
        }
    }

    private fun session(s: Subject, chunks: Int = 2, date: String = "2026-12-15"): String {
        val ses = Sessions.create(ctx, s.id)
        repeat(chunks) { i ->
            Sessions.chunkFile(ctx, ses.sid, i).writeBytes(ByteArray(if (chunks > 4) 1_200_000 else 4000) { 1 })
            Sessions.startFile(Sessions.chunkFile(ctx, ses.sid, i)).writeText((1_797_000_000_000L + i * 300_000L).toString())
        }
        Sessions.update(ctx, ses.sid) { it.copy(state = "stopped", date = date, chunks = (0 until chunks).toList(), nextSeq = chunks) }
        return ses.sid
    }
    private fun go(s: Subject, chunks: Int = 2): String = session(s, chunks).also { Processing.enqueue(ctx, it) }
    private fun gone(sid: String) = Sessions.load(ctx, sid) == null
    private fun c(id: String) = Courses.get(ctx, id)!!

    // 1 ------------------------------------------------------------------------------------------
    @Test fun installationNeuve() {
        Migration.run(ctx)
        assertTrue(Subjects.all.value.isEmpty()); assertTrue(Courses.all.value.isEmpty())
        val p = Prefs(ctx)
        assertEquals("", p.server); assertEquals(Storage.PHONE, p.storage); assertEquals(0, p.keepDays); assertFalse(p.onboarded)
    }

    @Test fun coursUneHeureTrenteSansAucunCompte() {
        val s = Subjects.create(ctx, "Bases de données", "R1")
        val sid = go(s, 18)
        wait("PDF") { Courses.get(ctx, sid) != null && gone(sid) }
        val f = Courses.local(ctx, c(sid))
        assertEquals("R1_2026-12-15.pdf", f.name)
        assertTrue(PdfTools.isValid(f)); assertEquals(emptyList<String>(), PdfTools.leftovers(f.readBytes()))
        assertEquals(9, ai.audioParts); assertEquals(1, ai.writes.size)
        assertTrue("requête sous 20 Mo", ai.maxAudio < 20_000_000)
        val sent = ai.writes[0].getJSONArray("contents").toString()
        (1..9).forEach { assertTrue("Partie $it :" in sent) }
        assertEquals("Bases de données : clés, « jointures » et normalisation", c(sid).title)
        assertFalse("transcription non conservée par défaut", Courses.transcript(ctx, sid).exists())
        assertTrue(ai.log.any { "gemini-9.10-flash:stream" in it })        // 9.10 est plus récent que 9.1
        assertEquals(0, notion.log.size + discord.log.size)
        f.copyTo(File(ctx.getExternalFilesDir(null), "exemple.pdf"), overwrite = true)
    }

    // 6 ------------------------------------------------------------------------------------------
    @Test fun quotaMinutePuisReprise() {
        var n = 0
        ai.forced += Regex("stream") to { ai.answerPart() }
        ai.forced += Regex("stream") to { n++; json("""{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[{"@type":"x/RetryInfo","retryDelay":"1s"}]}}""", 429) }
        val sid = go(Subjects.create(ctx, "Maths"), 6)
        wait("fin") { gone(sid) && Courses.get(ctx, sid) != null }
        assertEquals(1, n); assertEquals(5, ai.count("stream"))   // 3 parties + 1 refus + 1 rédaction
    }

    @Test fun quotaJournalierGardeLeTravailFait() {
        ai.forced += Regex("stream") to { ai.answerPart() }
        // les deux modèles automatiques sont au bout de leur quota
        repeat(2) { ai.forced += Regex("stream") to { json("""{"error":{"code":429,"details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]}}""", 429) } }
        val sid = go(Subjects.create(ctx, "Maths"), 6)
        wait("attente") { Sessions.load(ctx, sid)?.state == "waiting" }
        val s = Sessions.load(ctx, sid)!!
        assertTrue(s.resumeAt > System.currentTimeMillis()); assertTrue(File(Sessions.dir(ctx, sid), "t000.txt").exists())
        assertTrue(Sessions.chunkFile(ctx, sid, 5).exists())
        val before = ai.count("stream")
        Processing.retry(ctx, sid)
        wait("reprise") { gone(sid) && Courses.get(ctx, sid) != null }
        assertEquals("2 parties restantes et la rédaction", 3, ai.count("stream") - before)
    }

    @Test fun fauxSilenceVerifie() {
        ai.forced += Regex("stream") to { ai.sse("[SILENCE]") }
        val sid = go(Subjects.create(ctx, "Maths"))
        wait("fin") { gone(sid) && Courses.get(ctx, sid) != null }
        assertEquals(1, ai.audioParts); assertTrue("Partie 1" in ai.writes[0].toString())
    }

    @Test fun toutSilencieuxGardeLAudio() {
        repeat(2) { ai.forced += Regex("stream") to { ai.sse("[SILENCE]") } }
        val sid = go(Subjects.create(ctx, "Maths"))
        wait("échec") { Sessions.load(ctx, sid)?.state == "failed" }
        assertEquals(ctx.tr(R.string.err_no_speech), Sessions.load(ctx, sid)!!.error)
        assertTrue(Sessions.chunkFile(ctx, sid, 0).exists()); assertEquals(0, ai.writes.size)
    }

    @Test fun modeleSatureRemplace() {
        repeat(3) { ai.forced += Regex("9.10-flash:stream") to { json("""{"error":{"code":503,"status":"UNAVAILABLE"}}""", 503) } }
        val sid = go(Subjects.create(ctx, "Maths"), 4)
        wait("fin") { gone(sid) && Courses.get(ctx, sid) != null }
        assertEquals(3, ai.count("9.10-flash:stream")); assertEquals(3, ai.count("9.1-flash:stream"))
    }

    @Test fun coupurePendantLeTraitement() {
        ai.forced += Regex("stream") to { ai.answerPart() }
        ai.forced += Regex("stream") to { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY).setBody("data: {}\n".repeat(50)) }
        val sid = go(Subjects.create(ctx, "Maths"), 4)
        wait("attente") { Sessions.load(ctx, sid)?.state == "waiting" }
        assertTrue(File(Sessions.dir(ctx, sid), "t000.txt").exists())
        wait("reprise automatique", 120) { gone(sid) && Courses.get(ctx, sid) != null }
        assertEquals(4, ai.count("stream"))
    }

    @Test fun cleAbsentePuisAjoutee() {
        Secrets.set(ctx, Secrets.ai("gemini"), null)
        val sid = go(Subjects.create(ctx, "Maths"))
        wait("clé demandée") { Sessions.load(ctx, sid)?.state == "needs_key" }
        Secrets.set(ctx, Secrets.ai("gemini"), "mauvaise"); Processing.resync(ctx, null)
        wait("clé refusée") { Sessions.load(ctx, sid)?.error != null }
        assertEquals("Gemini : " + ctx.tr(R.string.err_ai_key), Sessions.load(ctx, sid)!!.error)
        assertTrue(Sessions.chunkFile(ctx, sid, 0).exists())
        Secrets.set(ctx, Secrets.ai("gemini"), "cle-de-test"); Processing.resync(ctx, null)
        wait("PDF") { gone(sid) && Courses.get(ctx, sid) != null }
    }

    @Test fun passageRefuseSignale() {
        repeat(1) { ai.forced += Regex("stream") to { ai.sse("", "SAFETY") } }
        val sid = go(Subjects.create(ctx, "Maths"), 4)
        wait("échec") { Sessions.load(ctx, sid)?.state == "failed" }
        Processing.retry(ctx, sid)
        wait("PDF") { gone(sid) && Courses.get(ctx, sid) != null }
        assertTrue("passage manquant" in ai.writes[0].toString())
    }

    // 3 et 6 : vrai serveur de stockage ------------------------------------------------------------
    private fun realServer(): Boolean {
        val u = args.getString("stockage") ?: return false
        Prefs(ctx).server = u; Secrets.set(ctx, Secrets.SERVER, "jeton-de-test-0123456789"); Prefs(ctx).storage = "phone,server"
        return true
    }

    @Test fun rangementServeur() {
        org.junit.Assume.assumeTrue(realServer())
        ServerApi(ctx).check()
        ServerApi(ctx).list().forEach { ServerApi(ctx).delete(it.path) }
        val s = Subjects.create(ctx, "Réseaux & système", "R 2")
        val sid = go(s)
        wait("envoi") { Courses.get(ctx, sid)?.server?.sent == true && gone(sid) }
        assertEquals(listOf("R-2/R-2_2026-12-15.pdf"), ServerApi(ctx).list().map { it.path })
        val f = Courses.local(ctx, c(sid)); val bytes = f.readBytes(); f.delete()
        assertTrue(bytes.contentEquals(Courses.fetch(ctx, c(sid)).readBytes()))
        // réinstallation : même nom déjà pris sur le serveur, puis import
        Courses.forget(ctx, sid)
        val sid2 = go(s)
        wait("second envoi") { Courses.get(ctx, sid2)?.server?.sent == true }
        assertEquals(2, ServerApi(ctx).list().size)
        assertEquals(1, Sends.importServer(ctx)); assertFalse(Subjects.all.value.any { it.archived }); assertEquals(0, Sends.importServer(ctx))
        Sends.delete(ctx, sid2, Dest.SERVER)
        assertEquals(1, ServerApi(ctx).list().size)
        // jeton refusé : le PDF et l'audio restent
        Secrets.set(ctx, Secrets.SERVER, "un-autre-jeton-0123456789")
        val sid3 = go(s)
        wait("échec") { Courses.get(ctx, sid3)?.server?.state == Send.FAILED }
        assertEquals(ctx.tr(R.string.err_server_token), c(sid3).server.error)
        assertTrue(Courses.local(ctx, c(sid3)).exists())
        realServer(); Sends.ask(ctx, sid3, Dest.SERVER)
        wait("réessai") { c(sid3).server.sent && gone(sid3) }
        ServerApi(ctx).list().forEach { ServerApi(ctx).delete(it.path) }
    }

    @Test fun serveurInjoignablePuisRetabli() {
        val web = okhttp3.mockwebserver.MockWebServer(); web.enqueue(MockResponse().setResponseCode(503)); val url = web.url("/").toString()
        Prefs(ctx).server = url; Secrets.set(ctx, Secrets.SERVER, "x".repeat(20)); Prefs(ctx).storage = Storage.SERVER
        val sid = go(Subjects.create(ctx, "Droit"))
        wait("en attente") { Courses.get(ctx, sid)?.server?.let { it.state == Send.WAITING && it.error != null } == true }
        assertTrue(Courses.local(ctx, c(sid)).exists()); assertNotNull("audio gardé", Sessions.load(ctx, sid))
        web.shutdown()
        if (realServer()) wait("départ automatique", 150) { c(sid).server.sent && gone(sid) }
    }

    // 3 et 4 : Notion ----------------------------------------------------------------------------------
    private fun withNotion(only: Boolean = true): Subject {
        Secrets.set(ctx, Secrets.NOTION, " ntn_test\n")
        val s = Subjects.create(ctx, "Bases de données")
        val p = Notion(ctx).page(Notion.parseId("https://app.notion.com/p/Bases-11111111222233334444555555555555?v=1")!!)
        assertEquals("Bases de données", p.title)
        return s.copy(notionPage = p.id, notionTitle = p.title, storage = if (only) Storage.NOTION else "phone,notion").also { Subjects.save(ctx, it) }
    }

    @Test fun notionUniquement() {
        Prefs(ctx).keepDays = 7
        val s = withNotion(); val avant = notion.live(notion.page).map { it.id }
        val a = go(s); wait("premier") { Courses.get(ctx, a)?.notion?.sent == true && gone(a) }
        val b = go(s); wait("second") { Courses.get(ctx, b)?.notion?.sent == true && gone(b) }
        assertEquals(1, notion.toggles().size); assertEquals(2, notion.pdfs().size)
        assertEquals("reste de la page intact", avant, notion.live(notion.page).map { it.id }.take(2))
        assertEquals(listOf("paragraph", "pdf", "paragraph", "pdf"), notion.live(notion.toggles()[0].id).map { it.o.getString("type") })
        assertFalse("copie locale retirée", Courses.local(ctx, c(a)).exists())
        val back = Courses.fetch(ctx, c(a)); assertTrue(PdfTools.isValid(back)); assertFalse(Courses.local(ctx, c(a)).exists())
        // régénérer : seul le bloc de ce cours change
        val other = notion.pdfs()[1]; val otherBytes = notion.content(other); val old = notion.content(notion.pdfs()[0])
        ai.forced += Regex("stream") to { ai.sse(course.replace("# Introduction", "# Introduction revue")) }
        Processing.askRedo(ctx, a)
        wait("régénéré") { c(a).redo.isEmpty() && c(a).notion.sent && !Courses.local(ctx, c(a)).exists() }
        assertEquals(2, notion.pdfs().size); assertFalse(old.contentEquals(notion.content(notion.pdfs()[0])))
        assertTrue(otherBytes.contentEquals(notion.content(notion.pdfs()[1])))
        // suppression : uniquement ses deux blocs
        Sends.delete(ctx, a, Dest.NOTION)
        assertEquals(1, notion.pdfs().size); assertEquals(avant, notion.live(notion.page).map { it.id }.take(2))
    }

    @Test fun notionReponsePerdueSansDoublon() {
        notion.forced += Regex("PATCH /v1/blocks/.*children") to { null }   // création du titre : appliquée, réponse perdue
        val s = withNotion(false)
        val a = go(s)
        wait("attente") { Courses.get(ctx, a)?.notion?.let { it.state == Send.WAITING && it.tries > 0 } == true }
        assertTrue("PDF déjà rangé sur le téléphone", gone(a))
        notion.forced += Regex("PATCH /v1/blocks/.*children") to { null }   // ajout du PDF : idem
        wait("envoyé", 180) { c(a).notion.sent }
        assertEquals(1, notion.toggles().size); assertEquals(1, notion.pdfs().size)
        assertTrue(Courses.local(ctx, c(a)).exists())
    }

    @Test fun notionPageNonPartageeOuTropLourd() {
        val s = withNotion()
        Subjects.save(ctx, s.copy(notionPage = "99999999-2222-3333-4444-555555555555"))
        val a = go(s); wait("échec") { Courses.get(ctx, a)?.notion?.state == Send.FAILED }
        assertEquals(ctx.tr(R.string.err_notion_access), c(a).notion.error)
        assertTrue(Courses.local(ctx, c(a)).exists())
        Subjects.save(ctx, s); notion.limit = 2_000
        Sends.ask(ctx, a, Dest.NOTION)
        wait("trop lourd") { c(a).notion.state == Send.FAILED && c(a).kept }
        assertTrue(Courses.local(ctx, c(a)).exists()); assertEquals(0, notion.pdfs().size)
    }

    // 5 : Discord ----------------------------------------------------------------------------------------
    @Test fun discordAutomatiquePuisManuel() {
        Secrets.set(ctx, Secrets.DISCORD, "jeton-bot"); Prefs(ctx).discordUser = discord.me
        val b = Discord(ctx).bot(); assertEquals(Discord.Bot("mon-bot", "888", discord.me, "Alice (@alice)", true), b)
        Discord(ctx).dress("Mes cours"); assertEquals(listOf("/applications/@me", "/users/@me"), discord.dressed.map { it.first })
        assertTrue(discord.dressed.all { (_, o) -> (o.optString("icon") + o.optString("avatar")).startsWith("data:image/png;base64,") }); assertEquals("Alice (@alice)", Discord(ctx).user(discord.me))
        val s = Subjects.create(ctx, "Droit").copy(storage = Storage.DISCORD).also { Subjects.save(ctx, it) }
        discord.forced += Regex("POST /channels") to { null }        // message reçu, réponse perdue
        val a = go(s)
        wait("envoyé", 120) { Courses.get(ctx, a)?.discord?.sent == true }
        assertEquals("pas de doublon", 1, discord.messages.size)
        val m = discord.messages[0]
        assertTrue("Droit" in m.getString("content") && "15/12/2026" in m.getString("content"))
        assertEquals("Droit_2026-12-15.pdf", m.getJSONArray("attachments").getJSONObject(0).getString("filename"))
        assertTrue("Discord n'est pas un stockage", Courses.isLastCopy(ctx, c(a), null)); assertTrue("PDF gardé", Courses.local(ctx, c(a)).exists())
        Thread.sleep(1100); Sends.ask(ctx, a, Dest.DISCORD)
        wait("second message") { discord.messages.size == 2 && c(a).discord.sent }
        // erreurs lisibles, sans effet sur le reste
        fun fails(res: Int, r: () -> MockResponse) {
            discord.forced += Regex("POST /channels|POST /users") to r
            Sends.ask(ctx, a, Dest.DISCORD); wait("échec $res") { c(a).discord.state == Send.FAILED && c(a).discord.error == ctx.tr(res) }
        }
        fails(R.string.err_discord_blocked) { json("""{"message":"Cannot send messages to this user","code":50007}""", 403) }
        fails(R.string.err_discord_no_server) { json("""{"message":"x","code":50278}""", 403) }
        Secrets.set(ctx, Secrets.DISCORD, "faux"); Sends.ask(ctx, a, Dest.DISCORD)
        wait("jeton") { c(a).discord.error == ctx.tr(R.string.err_discord_token) }
        assertTrue(Courses.local(ctx, c(a)).exists())
        Secrets.set(ctx, Secrets.DISCORD, "jeton-bot")
        assertEquals(R.string.err_discord_user, runCatching { Discord(ctx).user("123456789012345000") }.exceptionOrNull().let { (it as UserError).res })
    }

    // 7 : prompt -------------------------------------------------------------------------------------------
    @Test fun promptModifie() {
        val o = Prompts.original(ctx)
        listOf("BUT", "—", "–").forEach { assertFalse(it, it in o) }
        Prompts.save(ctx, "$o\n\nCONSIGNE-TEST")
        val s = Subjects.create(ctx, "Maths").copy(extra = "CONSIGNE-MATIERE").also { Subjects.save(ctx, it) }
        val a = go(s); wait("PDF") { gone(a) && Courses.get(ctx, a) != null }
        val sys = ai.writes[0].getJSONObject("systemInstruction").toString()
        assertTrue("CONSIGNE-TEST" in sys && "CONSIGNE-MATIERE" in sys)
        repeat(14) { Prompts.save(ctx, "version $it") }
        assertEquals(10, Prompts.history(ctx).size); assertEquals("version 12", Prompts.history(ctx)[0].second)
        Prompts.save(ctx, o); assertTrue(Prompts.isOriginal(ctx)); assertEquals("version 13", Prompts.history(ctx)[0].second)
    }

    // 2 : migration ------------------------------------------------------------------------------------------
    @Test fun miseAJourDepuisLaVersion1() {
        ctx.getSharedPreferences("cmrec", 0).edit().putString("server", "http://10.0.2.2:1").putString("token", "jeton-secret-v1")
            .putBoolean("onboarded", true).putString("title_R1.02", "Développement web").putString("title_R1.06", "Analyse")
            .putString("title_R1.08", "").commit()
        val src = File(ctx.cacheDir, "v1.pdf")
        kotlinx.coroutines.runBlocking { PdfTools.make(ctx, Doc("Ancien", "", "texte"), src) }
        listOf("R1.01/R101_2026-12-15.pdf", "R1.01/R101_2026-12-15_2.pdf", "R1.04/R104_2026-12-15.pdf").forEach { src.copyTo(File(ctx.filesDir, "pdfs/$it")) }
        File(ctx.filesDir, "pdfs/R1.03").mkdirs()        // vide : ouverte une fois, jamais utilisée
        Migration.run(ctx)
        assertEquals(listOf("R1.01", "R1.02", "R1.04", "R1.06"), Subjects.all.value.map { it.id }.sorted())
        assertEquals("accueil : seulement les matières renommées", listOf("R1.02", "R1.06"), Subjects.all.value.filter { !it.archived }.map { it.id }.sorted())
        assertEquals("Développement web", Subjects.get("R1.02")!!.name)
        assertEquals(3, Courses.all.value.size)
        Courses.all.value.forEach { assertTrue(it.name, PdfTools.isValid(Courses.fetch(ctx, it))) }
        assertEquals("jeton-secret-v1", Secrets.get(ctx, Secrets.SERVER)); assertFalse(Prefs(ctx).sp.contains("token"))
        assertEquals("server,phone", Prefs(ctx).storage); assertTrue(Prefs(ctx).onboarded)
        Migration.run(ctx); assertEquals(3, Courses.all.value.size)
        assertEquals("R101_2026-12-15_3.pdf", Courses.freeName(ctx, Subjects.get("R1.01")!!, "2026-12-15"))
    }

    @Test fun miseAJourDepuisLa2_0_11() {
        ctx.getSharedPreferences("cmrec", 0).edit().putInt("schema", 2).putBoolean("onboarded", true).putString("storage", "server").putString("model", "gemini-9.9-pro").commit()
        fun o(id: String, name: String, more: String = "") = """{"id":"$id","name":"$name","code":"$id","color":0,"folder":"$id","archived":false$more}"""
        File(ctx.filesDir, "subjects.json").writeText("[" + listOf(o("R1.01", "R1.01"), o("R1.03", "R1.03"), o("R1.05", "Bases de données"), o("R1.06", "Analyse"),
            o("R1.07", "R1.07", ",\"color\":5"), o("0a1b2c3d-0a1b", "R9", ",\"storage\":\"notion\",\"autoDiscord\":true"), o("0a1b2c3d-0a1c", "R8", ",\"autoNotion\":true")).joinToString(",") + "]")
        File(ctx.filesDir, "pdfs/R1.01").mkdirs(); File(ctx.filesDir, "pdfs/R1.01/a.pdf").writeText("x"); File(ctx.filesDir, "courses").mkdirs()
        File(ctx.filesDir, "courses/v1-a.json").writeText("""{"id":"v1-a","subject":"R1.01","date":"2026-12-15","title":"","name":"a.pdf","storage":"server"}""")
        Subjects.refresh(ctx); Courses.refresh(ctx)
        repeat(2) { Migration.run(ctx) }
        assertEquals(listOf("0a1b2c3d-0a1b", "0a1b2c3d-0a1c", "R1.01", "R1.06", "R1.07"), Subjects.all.value.map { it.id }.sorted())
        assertTrue("PDF gardés, matière aux archives", Subjects.get("R1.01")!!.archived && File(ctx.filesDir, "pdfs/R1.01/a.pdf").exists())
        assertEquals("server,phone", Prefs(ctx).storage); assertEquals("server,phone", c("v1-a").storage)
        assertEquals("notion,discord", Subjects.get("0a1b2c3d-0a1b")!!.storage); assertEquals("server,phone,notion", Subjects.get("0a1b2c3d-0a1c")!!.storage)
        assertEquals("", Subjects.get("R1.06")!!.storage); assertEquals("gemini-9.9-pro", Prefs(ctx).model("gemini"))
    }

    // Claude et ChatGPT ------------------------------------------------------------------------------------------
    /** Vraie voix absente de l'émulateur : flux AAC valide, une trame de silence répétée. */
    private fun realAudio(s: Subject): String {
        val frame = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x60, 0x40, 0x01, 0x7F, 0xFC.toByte(), 0x01, 0x18, 0x20, 0x07)
        val b = java.io.ByteArrayOutputStream(); repeat(400) { b.write(frame) }
        val sid = session(s); (0..1).forEach { Sessions.chunkFile(ctx, sid, it).writeBytes(b.toByteArray()) }
        Processing.enqueue(ctx, sid); return sid
    }

    @Test fun chatGptSeul() {
        Secrets.set(ctx, Secrets.ai("gemini"), null); Secrets.set(ctx, Secrets.ai("openai"), "sk-de-test"); Providers.assign(ctx)
        assertTrue(Providers.ready(ctx)); assertEquals("gpt-6.2-sol", kotlinx.coroutines.runBlocking { Providers.test(ctx, OpenAi, "sk-de-test") }.id); openai.writes.clear()
        openai.forced += Regex("transcriptions") to { openai.quota("rate_limit_exceeded", "requests") .setHeader("Retry-After", "1") }
        val a = realAudio(Subjects.create(ctx, "Bases de données"))
        wait("PDF") { Courses.get(ctx, a) != null && gone(a) }
        assertEquals(0, ai.log.size); assertEquals(1, openai.audio.size); assertEquals(1, openai.writes.size)
        assertEquals("fichier MP4", "ftyp", openai.audio[0].copyOfRange(4, 8).decodeToString())
        assertTrue("gpt-transcribe" in openai.fields[0] && "Bases de données" in openai.fields[0])
        val w = openai.writes[0]; assertFalse(w.getBoolean("store")); assertTrue("clé étrangère" in w.getString("input")); assertTrue("::: retenir" in w.getString("instructions"))
        // crédit épuisé : pas d'attente inutile, message clair, audio gardé
        openai.forced += Regex("transcriptions") to { openai.quota("credit_balance_exhausted", "insufficient_quota") }
        val b = realAudio(Subjects.create(ctx, "Droit"))
        wait("échec") { Sessions.load(ctx, b)?.state == "failed" }
        assertEquals("ChatGPT : " + ctx.tr(R.string.err_ai_credit), Sessions.load(ctx, b)!!.error); assertTrue(Sessions.chunkFile(ctx, b, 0).exists())
    }

    /** Joue le rôle du navigateur : la page de connexion, puis le retour vers le téléphone. */
    private fun visit(u: String): Pair<Int, String> = (java.net.URL(u).openConnection() as java.net.HttpURLConnection).run {
        val c = responseCode; c to ((if (c < 400) inputStream else errorStream)?.use { it.readBytes().decodeToString() } ?: "") }
    private fun params(u: String) = android.net.Uri.parse(u).let { x -> x.queryParameterNames.associateWith { x.getQueryParameter(it)!! } }

    @Test fun compteChatGptRedige() {
        val p = params(Login.begin(ctx, ChatGpt)); val t = Thread { Login.await(ctx) }.apply { start() }
        assertEquals("dynamic_agent_client", p["client_id"]); assertEquals("S256", p["code_challenge_method"]); assertTrue(p["ext_agent_host_id"]!!.startsWith("urn:uuid:"))
        val back = p["redirect_uri"]!!; assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback").matches(back)); auth.nonce = p["nonce"]!!; auth.challenge = p["code_challenge"]!!
        // une autre appli du téléphone ne peut ni relier un compte, ni interrompre la connexion
        assertEquals(400, visit("$back?code=code-bon&state=faux&client_id=oaiapp_autre").first); assertEquals(404, visit(back.replace("/auth/callback", "/")).first)
        assertEquals(0, auth.log.size); assertEquals(Login.Phase.WAIT, Login.state.value.phase)
        val (code, page) = visit("$back?code=code-bon&state=${p["state"]}&client_id=oaiapp_essai&scope=openid"); t.join(10_000)
        assertEquals(200, code); assertTrue(page, "C’est fait" in page && "fr.shadoow.cmrec://retour" in page && "code-bon" !in page)
        assertEquals(Login.Phase.DONE, Login.state.value.phase); assertEquals("alice@example.org", ChatGpt.who(ctx))
        assertEquals(ChatGpt, Providers.of(ctx, Role.WRITE)); assertEquals("ChatGPT n'écoute pas", Gemini, Providers.of(ctx, Role.LISTEN))
        val raw = ctx.getSharedPreferences("secrets", 0).all.values.joinToString() + ctx.getSharedPreferences("cmrec", 0).all.values.joinToString()
        assertFalse("jetons chiffrés", "acces-" in raw || "renouvellement" in raw || "alice" in raw)

        // accès bientôt périmé : renouvelé une seule fois, avec le nouveau jeton gardé
        fun age() = Secrets.set(ctx, Secrets.ai("chatgpt"), JSONObject(Secrets.get(ctx, Secrets.ai("chatgpt"))!!).put("until", 0).toString())
        age()
        val a = go(Subjects.create(ctx, "Maths")); wait("PDF") { Courses.get(ctx, a) != null && gone(a) }
        assertEquals(1, auth.asked.count { it["grant_type"] == "refresh_token" }); assertEquals(1, openai.writes.size); assertEquals(0, openai.audio.size); assertEquals(0, ai.writes.size)
        val w = openai.writes[0]; assertFalse(w.getBoolean("store")); assertTrue(w.getBoolean("stream")); assertEquals("gpt-6.2-sol", w.getString("model"))
        assertEquals(setOf("model", "instructions", "input", "stream", "store"), w.keys().asSequence().toSet()); assertTrue("Partie 1" in w.getJSONArray("input").toString())

        // limite de l'abonnement, annoncée en plein flux : on attend sans rien perdre
        val limit = "event: response.failed\ndata: " + """{"type":"response.failed","response":{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"x"}}}""" + "\n\n"
        openai.forced += Regex("responses") to { MockResponse().setHeader("Content-Type", "text/event-stream").setBody(limit) }
        val b = go(Subjects.create(ctx, "Droit")); wait("attente") { Sessions.load(ctx, b)?.state == "waiting" }
        Sessions.load(ctx, b)!!.let { assertEquals("ChatGPT : " + ctx.tr(R.string.err_plan_limit), it.error); assertTrue(it.resumeAt > System.currentTimeMillis() + 3_000_000) }

        // accès retiré depuis ChatGPT : on demande de se reconnecter, et l'enregistrement attend
        age(); auth.forced += Regex("token") to { json("""{"error":"invalid_grant"}""", 400) }
        Processing.retry(ctx, b); wait("reconnexion") { Sessions.load(ctx, b)?.state == "needs_key" }
        assertEquals("ChatGPT : " + ctx.tr(R.string.err_login_again), Sessions.load(ctx, b)!!.error); assertFalse(Providers.ready(ctx)); assertTrue(File(Sessions.dir(ctx, b), "t000.txt").exists())

        // deuxième connexion : l'inscription est réutilisée, le cours en attente se termine, puis on se déconnecte
        val q = params(Login.begin(ctx, ChatGpt)); val t2 = Thread { Login.await(ctx) }.apply { start() }
        assertEquals("oaiapp_essai", q["client_id"]); assertFalse("agent_name_hint" in q); assertEquals(p["ext_agent_host_id"], q["ext_agent_host_id"]); assertTrue(q["state"] != p["state"])
        auth.nonce = q["nonce"]!!; auth.challenge = q["code_challenge"]!!; visit("${q["redirect_uri"]}?code=code-bon&state=${q["state"]}"); t2.join(10_000)
        wait("PDF en attente") { Courses.get(ctx, b) != null && gone(b) }
        assertTrue(ChatGpt.leave(ctx)); assertEquals(1, auth.count("revoke")); assertFalse(Providers.hasKey(ctx, ChatGpt))
    }

    @Test fun connexionRefusee() {
        fun attempt(p: AccountProvider, before: (Map<String, String>) -> Unit = {}, back: (Map<String, String>) -> String): Login.State {
            val q = params(Login.begin(ctx, p)); before(q); val t = Thread { Login.await(ctx) }.apply { start() }
            visit((q["redirect_uri"] ?: q["callback_url"])!! + "?" + back(q)); t.join(10_000); return Login.state.value
        }
        fun refused(s: Login.State, res: Int) { assertEquals(Login.Phase.FAILED, s.phase); assertEquals(res, (s.error as UserError).res) }
        refused(attempt(ChatGpt) { "error=access_denied&state=${it["state"]}" }, R.string.err_login); assertEquals(0, auth.log.size)
        // réponse destinée à une autre demande, puis abonnement non accordé
        refused(attempt(ChatGpt, { auth.nonce = "autre"; auth.challenge = it["code_challenge"]!! }) { "code=code-bon&client_id=oaiapp_essai&state=${it["state"]}" }, R.string.err_login)
        auth.scope = "openid email"
        refused(attempt(ChatGpt, { auth.nonce = it["nonce"]!!; auth.challenge = it["code_challenge"]!! }) { "code=code-bon&client_id=oaiapp_essai&state=${it["state"]}" }, R.string.err_login_plan)
        refused(attempt(OpenRouter) { "code=mauvais&state=${it["state"]}" }, R.string.err_login)
        assertFalse(Providers.hasKey(ctx, ChatGpt) || Providers.hasKey(ctx, OpenRouter)); assertEquals(Gemini, Providers.of(ctx, Role.WRITE))
        // annulation : l'adresse du téléphone est refermée
        val u = params(Login.begin(ctx, OpenRouter))["callback_url"]!!; val t = Thread { Login.await(ctx) }.apply { start() }; Thread.sleep(300); Login.cancel(); t.join(5000)
        assertFalse(t.isAlive); assertTrue(runCatching { visit(u) }.isFailure); assertEquals(Login.Phase.NONE, Login.state.value.phase)
    }

    @Test fun compteOpenRouterSeul() {
        Secrets.set(ctx, Secrets.ai("gemini"), null)
        val p = params(Login.begin(ctx, OpenRouter)); val t = Thread { Login.await(ctx) }.apply { start() }; router.challenge = p["code_challenge"]!!
        assertEquals(200, visit("${p["callback_url"]}?code=code-bon&state=${p["state"]}").first); t.join(10_000)
        assertTrue(Providers.ready(ctx)); assertEquals(OpenRouter, Providers.of(ctx, Role.LISTEN)); assertEquals(OpenRouter, Providers.of(ctx, Role.WRITE))
        val l = OpenRouter.models("sk-or-essai"); assertEquals(listOf("google/gemini-3.10-flash", "anthropic/claude-sonnet-5.6", "openai/gpt-6.2-sol"), OpenRouter.ranked(l, Role.WRITE).map { it.id })
        assertEquals(3, OpenRouter.usable(l, Role.WRITE).size); assertEquals(listOf("openai/gpt-transcribe", "openai/whisper-large-v3-turbo"), OpenRouter.ranked(l, Role.LISTEN).map { it.id })
        // premier modèle trop lent : le suivant prend le relais
        repeat(3) { router.forced += Regex("POST .*transcriptions") to { json("""{"error":{"code":408,"message":"timeout"}}""", 408) } }
        val a = realAudio(Subjects.create(ctx, "Bases de données")); wait("PDF") { Courses.get(ctx, a) != null && gone(a) }
        assertEquals(0, ai.log.size); assertEquals(1, router.writes.size); assertEquals(1, router.audio.size)
        router.audio[0].let { assertEquals("openai/whisper-large-v3-turbo", it.getString("model")); assertEquals("m4a", it.getJSONObject("input_audio").getString("format"))
            assertEquals("ftyp", android.util.Base64.decode(it.getJSONObject("input_audio").getString("data"), 0).copyOfRange(4, 8).decodeToString()) }
        (router.audio + router.writes).forEach { assertEquals("deny", it.getJSONObject("provider").getString("data_collection")) }
        // plus de crédit : message clair, audio gardé
        router.forced += Regex("POST .*transcriptions") to { json("""{"error":{"code":402,"message":"x"}}""", 402) }
        val b = realAudio(Subjects.create(ctx, "Droit")); wait("échec") { Sessions.load(ctx, b)?.state == "failed" }
        assertEquals("OpenRouter : " + ctx.tr(R.string.err_ai_credit), Sessions.load(ctx, b)!!.error); assertTrue(Sessions.chunkFile(ctx, b, 0).exists())
    }

    @Test fun claudeRedigeGeminiEcoute() {
        Secrets.set(ctx, Secrets.ai("claude"), "sk-ant-de-test"); Providers.choose(ctx, Role.WRITE, Claude); Providers.assign(ctx)
        assertEquals(Gemini, Providers.of(ctx, Role.LISTEN)); assertEquals(Claude, Providers.of(ctx, Role.WRITE))
        claude.forced += Regex("messages") to { claude.sse("début", error = "overloaded_error") }     // erreur en plein flux : réessai
        val a = go(Subjects.create(ctx, "Maths"))
        wait("PDF") { Courses.get(ctx, a) != null && gone(a) }
        assertEquals(1, ai.audioParts); assertEquals("Gemini ne rédige pas", 0, ai.writes.size); assertEquals(1, claude.writes.size)
        val w = claude.writes[0]; assertEquals("claude-opus-5-6", w.getString("model")); assertEquals("default", w.getString("fallbacks"))
        assertEquals("server-side-fallback-2026-07-01", claude.betas[0]); assertFalse(w.has("temperature")); assertTrue("Partie 1" in w.getJSONArray("messages").toString())
        // refus : jamais pris pour un cours
        claude.forced += Regex("messages") to { claude.sse("morceau", "refusal") }
        val b = go(Subjects.create(ctx, "Droit")); wait("échec") { Sessions.load(ctx, b)?.state == "failed" }
        assertNull(Courses.get(ctx, b)); assertTrue(File(Sessions.dir(ctx, b), "t000.txt").exists())
    }

    @Test fun claudeSeulDemandeQuiEcoute() {
        Secrets.set(ctx, Secrets.ai("gemini"), null); Secrets.set(ctx, Secrets.ai("claude"), "sk-ant-de-test"); Providers.choose(ctx, Role.WRITE, Claude); Providers.assign(ctx)
        assertFalse(Providers.ready(ctx))
        val a = go(Subjects.create(ctx, "Maths")); wait("clé demandée") { Sessions.load(ctx, a)?.state == "needs_key" }
        Secrets.set(ctx, Secrets.ai("gemini"), "cle-de-test"); Providers.assign(ctx); Processing.resync(ctx, null)
        wait("PDF") { Courses.get(ctx, a) != null && gone(a) }; assertEquals(1, claude.writes.size)
    }

    /** Notion et Discord cochés, téléphone non : le PDF ne part du téléphone qu'une fois les deux envois confirmés. */
    @Test fun plusieursDestinations() {
        Secrets.set(ctx, Secrets.DISCORD, "jeton-bot"); Prefs(ctx).discordUser = discord.me
        val s = withNotion().copy(storage = "notion,discord").also { Subjects.save(ctx, it) }
        discord.forced += Regex("POST /channels") to { json("""{"message":"x","code":50007}""", 403) }
        val a = go(s); wait("Notion") { Courses.get(ctx, a)?.let { it.notion.sent && it.discord.state == Send.FAILED } == true }
        wait("audio supprimé") { gone(a) }; assertTrue("Discord a échoué", Courses.local(ctx, c(a)).exists())
        Sends.ask(ctx, a, Dest.DISCORD); wait("retiré du téléphone") { c(a).discord.sent && !Courses.local(ctx, c(a)).exists() }
        assertEquals(1, notion.pdfs().size); assertEquals(1, discord.messages.size)
    }

    /** L'appli en anglais : consignes, dates et titre Notion suivent, et l'ancien titre français est reconnu. */
    @Test fun enAnglais() {
        val s = withNotion(); val a = go(s); wait("premier") { Courses.get(ctx, a)?.notion?.sent == true && gone(a) }
        speak(ctx, "en"); Prefs(ctx).sp.edit().apply { Prefs(ctx).sp.all.keys.filter { "container" in it.lowercase() || notion.page in it }.forEach { remove(it) } }.commit()
        val b = go(s); wait("second") { Courses.get(ctx, b)?.notion?.sent == true && gone(b) }
        assertEquals("un seul titre", 1, notion.toggles().size); assertEquals(2, notion.pdfs().size)
        val sys = ai.writes.last().getJSONObject("systemInstruction").toString()
        assertTrue("Instructions for writing" in sys && "Subject: Bases de données" in sys && "December 15, 2026" in sys)
    }

    // 8 : secrets ----------------------------------------------------------------------------------------------
    @Test fun secretsChiffres() {
        Secrets.set(ctx, Secrets.NOTION, "ntn_tres_secret")
        val prefs = File(ctx.dataDir, "shared_prefs").walk().filter { it.isFile }.joinToString { it.readText() }
        assertFalse("ntn_tres_secret" in prefs || "cle-de-test" in prefs)
        assertEquals("ntn_tres_secret", Secrets.get(ctx, Secrets.NOTION))
        Secrets.set(ctx, Secrets.NOTION, null); assertNull(Secrets.get(ctx, Secrets.NOTION))
    }

    private fun FakeGemini.answerPart(): MockResponse { audioParts++; return sse("Partie $audioParts : une clé primaire est unique. " + "Suite du cours. ".repeat(50)) }
}
