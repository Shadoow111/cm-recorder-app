package fr.shadoow.cmrec

import android.Manifest
import android.content.Context
import android.media.MediaExtractor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class UnitTest {
    @get:Rule val mic: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)
    private val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    @Test fun httpRisque() {
        listOf("http://exemple.fr", "http://8.8.8.8:8790", "http://172.32.0.1", "http://100.128.0.1").forEach { assertTrue(it, Http.isRiskyHttp(it)) }
        listOf("https://exemple.fr", "http://192.168.1.4:8790", "http://10.0.0.2", "http://172.20.1.1", "http://100.84.1.2", "http://nas", "http://nas.local",
            "http://pc.tail1234.ts.net:8790", "http://[fd7a::1]:80", "").forEach { assertFalse(it, Http.isRiskyHttp(it)) }
    }

    @Test fun liensNotion() {
        val id = "b55c9c91-384d-452b-81db-d1ef79372b75"; val h = id.replace("-", "")
        listOf(id, h, "https://www.notion.so/$h", "https://app.notion.com/p/Ma-page-$h", "https://www.notion.so/espace/Titre-$h?pvs=4#0123456789abcdef0123456789abcdef",
            "https://www.notion.so/0123456789abcdef0123456789abcdef?v=1&p=$h&pm=s", " $h\n").forEach { assertEquals(it, id, Notion.parseId(it)) }
        listOf("Bases de données", "", "abc123").forEach { assertNull(Notion.parseId(it)) }
    }

    @Test fun markdownNettoye() {
        val d = Markdown.parse("Voici le cours :\n```markdown\n---\ntitle: \"Algo — bases\"\n---\n\nUn mot — deux\n```", "x", "2026-12-15", "fr")
        assertTrue(d.title, d.title.isNotBlank())
        val e = Markdown.parse("---\ntitle: \"Algo : bases\"\ndate: \"01/01/2000\"\n---\n\n— puce\nmot – mot, pages 10–20\n\n```\na — b\n```\n\n`x–y`", "x", "2026-12-15", "fr")
        assertEquals("Algo : bases", e.title); assertEquals("15/12/2026", e.date)
        assertEquals("- puce\nmot, mot, pages 10-20\n\n```\na — b\n```\n\n`x–y`\n", e.body)
        assertEquals("Maths", Markdown.parse("# Titre\ntexte", "Maths", "2026-12-15", "fr").title)
    }

    @Test fun langueDuCours() {
        val d = Markdown.parse("---\ntitle: \"База\"\nlang: \"ru\"\n---\n\nКлюч — это поле", "x", "2026-12-15", "fr")
        assertEquals("ru", d.lang); assertEquals("Ключ - это поле\n", d.body); assertTrue(d.date, "2026" in d.date && "декабря" in d.date)
        assertEquals("数据库，关系模型\n", Markdown.parse("数据库——关系模型", "x", "2026-12-15", "zh").body)
    }

    /** Chaque langue a tous ses textes, son prompt, et des paramètres qui ne font pas planter l'affichage. */
    @Test fun traductionsCompletes() {
        val names = R.string::class.java.fields.filter { it.type == Int::class.java }.map { it.name to it.getInt(null) }
        assertTrue(names.size > 300); val en = Lang.context(ctx, "en")
        for ((tag, _) in Lang.all) {
            val c = Lang.context(ctx, tag); assertEquals(tag, c.getString(R.string.lang))
            fun args(s: String) = Regex("%(\\d[$])?[sd]").findAll(s).map { it.value }.sorted().toList()
            var same = 0
            for ((n, id) in names) if (ctx.resources.getResourceTypeName(id) == "string") {
                assertEquals("$tag $n", args(en.getString(id)), args(c.getString(id)))
                if (tag != "en" && c.getString(id) == en.getString(id)) same++
            }
            assertTrue("$tag : $same textes identiques à l'anglais", same < 80)
            for (q in listOf(0, 1, 2, 3, 5, 11, 21, 100)) listOf(R.plurals.courses, R.plurals.imported, R.plurals.notion_pages, R.plurals.del_only_copy, R.plurals.del_subject_pdfs)
                .forEach { assertTrue(c.resources.getQuantityString(it, q, q).isNotBlank()) }
            c.getString(R.string.step_transcribe_n, 1, 2); c.getString(R.string.notion_ok, "x", 5)
            assertTrue(Prompts.original(c).length > 700)
        }
    }

    @Test fun tousLesStylesEtEcritures() = runBlocking {
        val out = File(ctx.getExternalFilesDir(null), "styles").apply { mkdirs() }
        val texts = mapOf("fr" to ctx.assets.open("prompt/exemple-fr.md").use { it.readBytes().decodeToString() },
            "ar" to "# مقدمة\n\n**المفتاح الأساسي**: خاصية تحدد كل سطر (${"$"}n \\ge 1${"$"}).\n\n- نقطة أولى\n\n::: retenir\n**للتذكر**\n:::",
            "hi" to "# परिचय\n\n**प्राथमिक कुंजी**: प्रत्येक पंक्ति की पहचान।", "zh" to "# 简介\n\n**主键**：唯一标识每一行。", "bn" to "# ভূমিকা\n\n**প্রাথমিক কী**: প্রতিটি সারি শনাক্ত করে।")
        for (s in Styles.all) for ((l, t) in texts) {
            if (l != "fr" && s.id !in setOf("classique", "fiche")) continue
            val f = File(out, "${s.id}-$l.pdf"); PdfTools.make(ctx, Markdown.parse(t, "Essai", "2026-12-15", l), f, s.id, 0xFFE57373.toInt())
            assertTrue(f.name, PdfTools.isValid(f)); assertEquals(emptyList<String>(), PdfTools.leftovers(f.readBytes()))
        }
    }

    @Test fun modelesChoisisSeuls() {
        fun l(vararg s: String) = s.map { AiModel(it, it, 0) }
        assertEquals(listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-haiku-5-5"), Claude.ranked(l("claude-opus-5", "claude-opus-5-6", "claude-haiku-5-5", "claude-sonnet-5-6", "claude-sonnet-5-5"), Role.WRITE).map { it.id })
        val o = l("gpt-6-luna", "gpt-6.2-sol", "gpt-5.9-sol", "gpt-6.1-terra", "gpt-6.3-astra", "gpt-transcribe", "gpt-4o-transcribe", "gpt-audio-2", "gpt-image-3")
        assertEquals(listOf("gpt-6.2-sol", "gpt-6.1-terra", "gpt-6.3-astra"), OpenAi.ranked(o, Role.WRITE).map { it.id })
        assertEquals("gpt-transcribe", OpenAi.ranked(o, Role.LISTEN).first().id); assertTrue(Claude.ranked(o, Role.LISTEN).isEmpty())
    }

    @Test fun matieres() {
        File(ctx.filesDir, "subjects.json").delete(); Subjects.refresh(ctx)
        val a = Subjects.create(ctx, "Économie", "E1"); val b = Subjects.create(ctx, "C++"); val c = Subjects.create(ctx, "C")
        assertEquals(Subjects.Clash.NAME, Subjects.clash("  economie ", "")); assertEquals(Subjects.Clash.CODE, Subjects.clash("Autre", "e1"))
        assertEquals(Subjects.Clash.NONE, Subjects.clash("Économie", "E1", a.id))
        assertFalse(b.folder == c.folder); assertEquals("Bases-de-donnees", slug("Bases de données")); assertEquals("Cours", slug("!?")); assertTrue(slug("数学"), slug("数学").matches(Regex("[A-Za-z-]{3,}")))
        File(ctx.filesDir, "subjects.json").delete(); Subjects.refresh(ctx)
    }

    @Test fun minuitPacifique() = assertEquals(ZonedDateTime.parse("2026-12-16T08:05:00Z").toInstant().toEpochMilli(),
        Gemini.nextPacificMidnight(ZonedDateTime.parse("2026-12-15T09:00:00Z")))

    @Test fun pdfAllege() = runBlocking {
        val md = InstrumentationRegistry.getInstrumentation().context.assets.open("cours_exemple.md").use { it.readBytes().decodeToString() }
        val f = File(ctx.cacheDir, "u.pdf"); PdfTools.make(ctx, Markdown.parse(md, "x", "2026-12-15", "fr"), f)
        val l = PdfTools.shrink(f, 5_000_000, File(ctx.cacheDir, "l"))!!
        assertTrue(PdfTools.isValid(l)); assertNull(PdfTools.shrink(f, 100, File(ctx.cacheDir, "l2")))
        assertEquals(emptyList<String>(), PdfTools.leftovers(l.readBytes()))
    }

    /** Morceaux mis bout à bout : toutes les trames se suivent et la durée correspond à l'enregistrement. */
    @Test fun decoupageSansTrou() {
        val dir = File(ctx.cacheDir, "rec").apply { deleteRecursively(); mkdirs() }; val closed = mutableListOf<File>()
        val r = Recorder({ File(dir, "%03d.aac".format(it)) }, 0, {}, { _, f, _ -> closed += f }, { throw AssertionError(it) }, chunkMs = 3000)
        val t0 = System.currentTimeMillis()
        assertTrue(r.start()); Thread.sleep(20_000); r.stop()
        val real = (System.currentTimeMillis() - t0) / 1000.0
        assertTrue("${closed.size} morceaux", closed.size in 6..8)
        val all = File(dir, "tout.aac"); all.outputStream().use { o -> closed.sortedBy { it.name }.forEach { f -> f.inputStream().use { it.copyTo(o) } } }
        // chaque en-tête ADTS doit mener exactement au suivant
        val b = all.readBytes(); var i = 0; var frames = 0
        while (i + 7 <= b.size) {
            assertEquals(0xFF, b[i].toInt() and 0xFF)
            i += ((b[i + 3].toInt() and 3) shl 11) or ((b[i + 4].toInt() and 0xFF) shl 3) or ((b[i + 5].toInt() and 0xFF) shr 5); frames++
        }
        assertEquals(b.size, i)
        assertEquals("durée", real, frames * 1024 / 16000.0, 1.5)
        // même contenu une fois remis en M4A pour OpenAI
        val m4a = File(dir, "tout.m4a").apply { writeBytes(Adts.toM4a(b)) }
        val y = MediaExtractor().apply { setDataSource(m4a.path); selectTrack(0) }; var k = 0; val tmp = ByteBuffer.allocate(8192)
        while (y.readSampleData(tmp, 0) >= 0) { k++; y.advance() }
        assertEquals(frames.toDouble(), k.toDouble(), 1.0); assertEquals(real, y.getTrackFormat(0).getLong("durationUs") / 1e6, 1.5)
        val x = MediaExtractor().apply { setDataSource(all.path); selectTrack(0) }; var n = 0; val buf = ByteBuffer.allocate(8192)
        while (x.readSampleData(buf, 0) >= 0) { n++; x.advance() }
        assertEquals(frames.toDouble(), n.toDouble(), 1.0)
    }
}
