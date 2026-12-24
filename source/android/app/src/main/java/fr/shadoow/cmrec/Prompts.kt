package fr.shadoow.cmrec

import android.content.Context
import java.io.File

/** Prompt de rédaction : original dans les ressources de l'appli, version de l'utilisateur et 10 anciennes versions. */
object Prompts {
    private const val KEEP = 10
    private fun dir(ctx: Context) = File(ctx.filesDir, "prompt")
    private fun mine(ctx: Context) = File(dir(ctx), "prompt.md")
    private fun versions(ctx: Context) = File(dir(ctx), "versions")

    private fun asset(ctx: Context, name: String) = ctx.assets.open(name).use { it.readBytes().decodeToString() }

    /** Original dans la langue de l'appli. */
    fun original(ctx: Context) = asset(ctx, "prompt/cours-${Lang.shown(ctx)}.md").trim()
    /** Consignes internes : en français pour un français, en anglais pour toutes les autres langues. */
    private fun inner(ctx: Context, name: String) = asset(ctx, "prompt/$name-${if (Lang.shown(ctx) == "fr") "fr" else "en"}.md").trim()
    fun current(ctx: Context): String = mine(ctx).takeIf { it.exists() }?.readText()?.ifBlank { null } ?: original(ctx)
    fun isOriginal(ctx: Context) = current(ctx) == original(ctx)

    @Synchronized
    fun save(ctx: Context, text: String) {
        val t = text.trim(); val old = current(ctx)
        if (t == old) return
        // la version remplacée devient restaurable, sauf l'original qui l'est toujours
        if (old != original(ctx)) {
            var at = System.currentTimeMillis()
            while (File(versions(ctx), "$at.md").exists()) at++
            File(versions(ctx), "$at.md").writeAtomic(old)
        }
        if (t.isEmpty() || t == original(ctx)) mine(ctx).delete() else mine(ctx).writeAtomic(t)
        history(ctx).drop(KEEP).forEach { File(versions(ctx), "${it.first}.md").delete() }
    }

    /** (date, texte), de la plus récente à la plus ancienne. */
    fun history(ctx: Context): List<Pair<Long, String>> =
        versions(ctx).listFiles { f -> f.name.endsWith(".md") }?.mapNotNull { f ->
            f.nameWithoutExtension.toLongOrNull()?.let { it to f.readText() }
        }?.sortedByDescending { it.first } ?: emptyList()

    fun transcription(ctx: Context, s: Subject?) =
        inner(ctx, "transcription") + (s?.let { "\n\n" + ctx.tr(R.string.p_subject, it.full) } ?: "")

    /** Consignes complètes : prompt de l'utilisateur, consignes de la matière, puis le format attendu par l'appli. */
    fun writing(ctx: Context, s: Subject?, date: String, prompt: String = current(ctx)): String = buildString {
        append(prompt.trim())
        if (s != null && s.extra.isNotBlank()) append("\n\n## " + ctx.tr(R.string.p_extra) + "\n\n").append(s.extra.trim())
        append("\n\n").append(inner(ctx, "format"))
        append("\n\n")
        if (s != null) append(ctx.tr(R.string.p_subject, s.full)).append(" ")
        append(ctx.tr(R.string.p_date, showDate(date, Lang.shown(ctx))))
    }
}

/** Document rédigé, prêt pour la mise en page. */
data class Doc(val title: String, val date: String, val body: String, val lang: String = "fr")

object Markdown {
    /** Lit la réponse du modèle, même si elle est entourée d'un bloc de code ou précédée d'une phrase. */
    fun parse(raw: String, fallbackTitle: String, date: String, appLang: String): Doc {
        var md = raw.replace("\r\n", "\n").trim()
        Regex("^```(?:markdown|md)?[ \\t]*\\n([\\s\\S]*)\\n```$").find(md)?.let { md = it.groupValues[1].trim() }
        if (!md.startsWith("---\n")) {
            Regex("(?m)^---\\n(?=(?:title|titre|date)\\s*:)").find(md)?.let { if (it.range.first < 600) md = md.substring(it.range.first) }
        }
        var title = ""; var lang = appLang
        Regex("^---\\n([\\s\\S]*?)\\n(?:---|\\.\\.\\.)[ \\t]*(?:\\n|$)").find(md)?.let { m ->
            title = Regex("(?m)^(?:title|titre)\\s*:\\s*(.+)$").find(m.groupValues[1])?.groupValues?.get(1)?.trim()
                ?.removeSurrounding("\"")?.removeSurrounding("'")?.replace("\\\"", "\"")?.trim() ?: ""
            Regex("(?m)^lang\\s*:\\s*[\"']?([A-Za-z]{2,3})\\b").find(m.groupValues[1])?.let { lang = it.groupValues[1].lowercase() }
            md = md.substring(m.range.last + 1).trim()
        }
        if (md.isBlank()) throw UserError(R.string.err_empty_course)
        return Doc(dashes(title, lang).ifBlank { fallbackTitle }, showDate(date, lang), clean(md, lang) + "\n", lang)
    }

    /** Tirets longs retirés du texte, jamais du code ni des formules. */
    fun clean(md: String, lang: String): String {
        val keep = Regex("(?m)^(```|~~~)[\\s\\S]*?^\\1[ \\t]*$|`[^`\\n]+`|\\$\\$[\\s\\S]*?\\$\\$")
        val out = StringBuilder(); var i = 0
        for (m in keep.findAll(md)) { out.append(dashes(md.substring(i, m.range.first), lang)).append(m.value); i = m.range.last + 1 }
        return out.append(dashes(md.substring(i), lang)).toString().trim()
    }

    /** Ce qui remplace un tiret long, selon l'usage de la langue (en russe, il tient lieu de verbe être). */
    private fun pause(lang: String) = when (lang) {
        "zh", "ja" -> "，"; "ar", "fa", "ur" -> "، "; "ru", "uk", "be" -> " - "; else -> ", "
    }

    private fun dashes(s: String, lang: String) = s
        .replace(Regex("(?m)^([ \\t]*)[—–][ \\t]+"), "$1- ")          // puce faite avec un tiret long
        .replace(Regex("(\\d)[ \\t]*[–—][ \\t]*(?=\\d)"), "$1-")      // intervalle 10–20
        .replace(Regex("(?<=[|])[ \\t]*[—–][ \\t]*(?=[|])"), " - ")   // case vide d'un tableau
        .replace(Regex("[ \\t]*[—–]+[ \\t]*"), pause(lang))
        .replace(", ,", ",").replace(",,", ",")
}
