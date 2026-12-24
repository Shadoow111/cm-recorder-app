package fr.shadoow.cmrec

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Schéma 2 : passage de la version 1 (matières fixes, traitement par le serveur) à la version 2.
 * Schéma 3 : plusieurs destinations au choix, et plus aucune ancienne matière fixe sur l'accueil.
 * Ne fait rien sur une installation neuve. Ne supprime aucun PDF.
 */
object Migration {
    private const val DONE = "schema"

    /** Empreintes des anciens intitulés par défaut : un intitulé différent a été modifié par l'utilisateur. */
    private val OLD_TITLES = setOf(-685303356, 461987119, 719812235, 1636046364, -1496141822, -34677048, -1039167316)

    fun run(ctx: Context) {
        val v = Prefs(ctx).sp.getInt(DONE, 0)
        if (v < 2) toV2(ctx)
        if (v < 3) toV3(ctx)
    }

    private fun toV2(ctx: Context) {
        val prefs = Prefs(ctx); val sp = prefs.sp
        val titles = sp.all.filterKeys { it.startsWith("title_") }.mapKeys { it.key.removePrefix("title_") }.mapValues { it.value as? String ?: "" }
        val pdfDirs = File(ctx.filesDir, "pdfs").listFiles { f -> f.isDirectory } ?: emptyArray()
        val pdfs = pdfDirs.associate { d -> d.name to (d.listFiles { f -> f.name.endsWith(".pdf") && f.length() > 0 }?.toList() ?: emptyList()) }
        val sessions = File(ctx.filesDir, "sessions").listFiles()?.mapNotNull { d ->
            runCatching { JSONObject(File(d, "session.json").readText()) }.getOrNull()
        } ?: emptyList()

        val keep = (pdfs.filterValues { it.isNotEmpty() }.keys + sessions.map { it.optString("module") } +
            titles.filterValues { it.isNotBlank() && it.trim().hashCode() !in OLD_TITLES }.keys).filter { it.isNotBlank() }.toSortedSet()
        for (m in keep) if (Subjects.get(m) == null)
            Subjects.create(ctx, titles[m]?.trim()?.ifBlank { null } ?: m, code = m, id = m, folder = slug(m))

        for ((m, files) in pdfs) for (f in files) {
            if (Courses.of(m).any { it.name == f.name }) continue
            val date = Regex("\\d{4}-\\d{2}-\\d{2}").find(f.name)?.value ?: java.time.LocalDate.now().toString()
            Courses.save(ctx, Course("v1-" + f.name.removeSuffix(".pdf"), m, date, "", f.name, f.lastModified(), f.length()))
        }

        // cours dont l'audio était déjà parti (au moins en partie) vers l'ancien serveur
        for (o in sessions) if ((o.optJSONArray("uploaded")?.length() ?: 0) > 0 || o.optBoolean("finishSent"))
            Sessions.update(ctx, o.getString("sid")) { it.copy(state = "failed", runStart = 0, error = ctx.tr(R.string.err_old_session)) }

        val token = sp.getString("token", "") ?: ""
        val ed = sp.edit()
        titles.keys.forEach { ed.remove("title_$it") }
        if (token.isNotBlank()) {
            Secrets.set(ctx, Secrets.SERVER, token)
            if (Secrets.get(ctx, Secrets.SERVER) != null) ed.remove("token")
            if (prefs.server.isNotBlank()) {
                ed.putString("storage", Storage.SERVER)      // comportement habituel conservé
                WorkManager.getInstance(ctx).enqueueUniqueWork("import", ExistingWorkPolicy.KEEP,
                    OneTimeWorkRequestBuilder<ImportWorker>().setConstraints(NET).build())
            }
        } else if (keep.isEmpty() && titles.isEmpty()) ed.remove("server")
        ed.putInt(DONE, 2).commit()
    }

    private fun toV3(ctx: Context) {
        val prefs = Prefs(ctx); val sp = prefs.sp
        // avant, « serveur » voulait dire serveur et téléphone ; les copies automatiques étaient à part
        fun places(old: String) = if (old == Storage.SERVER) setOf(Storage.PHONE, Storage.SERVER) else Storage.parse(old)
        val general = places(prefs.storage)
        val raw = runCatching { JSONArray(File(ctx.filesDir, "subjects.json").readText()).objects().associateBy { it.getString("id") } }.getOrDefault(emptyMap())
        for (s in Subjects.all.value) {
            val o = raw[s.id] ?: continue
            val more = buildSet {
                if (o.optBoolean("autoNotion")) add(Storage.NOTION)
                if (o.optBoolean("autoDiscord")) add(Storage.DISCORD)
            }
            val own = if (s.storage.isBlank() && (general + more) == general) "" else Storage.join((if (s.storage.isBlank()) general else places(s.storage)) + more)
            if (own != s.storage || more.isNotEmpty()) Subjects.save(ctx, s.copy(storage = own))
        }
        for (c in Courses.all.value) if (c.storage == Storage.SERVER) Courses.save(ctx, c.copy(storage = Storage.join(places(c.storage))))

        // anciennes matières fixes jamais personnalisées : supprimées si elles sont vides, sinon archivées avec leurs PDF
        val used = File(ctx.filesDir, "sessions").listFiles()?.mapNotNull { d ->
            runCatching { JSONObject(File(d, "session.json").readText()).getString("module") }.getOrNull()
        }?.toSet() ?: emptySet()
        for (s in Subjects.all.value) {
            val mine = Courses.of(s.id)
            val made = s.id.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}"))                         // créée à la main
            val touched = (s.name != s.id && s.name.hashCode() !in OLD_TITLES) || s.color != 0 || s.notionPage.isNotBlank() ||
                s.extra.isNotBlank() || s.id in used || mine.any { it.title.isNotBlank() }     // un cours fait avec la version 2 a un titre
            if (made || touched) continue
            if (mine.isEmpty()) Subjects.remove(ctx, s.id) else Subjects.save(ctx, s.copy(archived = true))
        }
        val model = sp.getString("model", "") ?: ""
        sp.edit().putString("storage", Storage.join(general).ifEmpty { Storage.PHONE }).apply {
            if (model.isNotBlank()) putString("model_gemini", model)
            remove("model")
        }.putInt(DONE, 3).commit()
    }
}
