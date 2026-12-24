package fr.shadoow.cmrec

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

enum class Dest(val place: String) { SERVER(Storage.SERVER), NOTION(Storage.NOTION), DISCORD(Storage.DISCORD) }

/** État d'un envoi. ref garde de quoi retrouver la copie (chemin, ID de blocs ou de message). */
data class Send(val state: String = NONE, val error: String? = null, val ref: JSONObject? = null, val tries: Int = 0) {
    val sent get() = state == SENT
    val busy get() = state == WAITING || state == SENDING
    fun toJson(): JSONObject = JSONObject().put("state", state).put("error", error).put("ref", ref).put("tries", tries)

    companion object {
        const val NONE = ""
        const val WAITING = "waiting"
        const val SENDING = "sending"
        const val SENT = "sent"
        const val FAILED = "failed"
        fun fromJson(o: JSONObject?) = if (o == null) Send() else
            Send(o.optString("state"), o.str("error"), o.optJSONObject("ref"), o.optInt("tries"))
    }
}

/** Un cours produit : son PDF, les endroits choisis pour le ranger et ses copies. */
data class Course(
    val id: String,
    val subject: String,
    val date: String,
    val title: String,
    val name: String,
    val created: Long,
    val size: Long = 0,
    val storage: String = Storage.PHONE,
    val server: Send = Send(),
    val notion: Send = Send(),
    val discord: Send = Send(),
    /** gardé sur le téléphone alors que ce n'était pas demandé (PDF trop lourd pour Notion) */
    val kept: Boolean = false,
    /** fin de conservation de la transcription (ms), 0 = supprimée dès le rangement */
    val textUntil: Long = 0,
    /** régénération : "", running, waiting ou failed */
    val redo: String = "",
    val redoError: String? = null,
) {
    val places: Set<String> get() = Storage.parse(storage)
    /** destinations qui comptent comme un vrai rangement : Discord n'en est pas un */
    private val safe get() = Dest.entries.filter { it != Dest.DISCORD && it.place in places }
    /** Le PDF doit rester sur le téléphone : c'est demandé, ou aucun autre rangement sûr ne l'est. */
    val stays: Boolean get() = Storage.PHONE in places || kept || safe.isEmpty()
    val allSafeSent: Boolean get() = safe.all { send(it).sent }
    val allSent: Boolean get() = Dest.entries.all { it.place !in places || send(it).sent }

    fun send(d: Dest) = when (d) { Dest.SERVER -> server; Dest.NOTION -> notion; Dest.DISCORD -> discord }
    fun with(d: Dest, s: Send) = when (d) {
        Dest.SERVER -> copy(server = s); Dest.NOTION -> copy(notion = s); Dest.DISCORD -> copy(discord = s)
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("subject", subject).put("date", date).put("title", title)
        .put("name", name).put("created", created).put("size", size).put("storage", storage)
        .put("server", server.toJson()).put("notion", notion.toJson()).put("discord", discord.toJson())
        .put("kept", kept).put("textUntil", textUntil).put("redo", redo).put("redoError", redoError)

    companion object {
        fun fromJson(o: JSONObject) = Course(o.getString("id"), o.getString("subject"), o.getString("date"), o.optString("title"),
            o.getString("name"), o.optLong("created"), o.optLong("size"), o.optString("storage", Storage.PHONE),
            Send.fromJson(o.optJSONObject("server")), Send.fromJson(o.optJSONObject("notion")),
            Send.fromJson(o.optJSONObject("discord")), o.optBoolean("kept"), o.optLong("textUntil"),
            o.optString("redo"), o.str("redoError"))
    }
}

object Courses {
    private val lock = Any()
    private val _all = MutableStateFlow<List<Course>>(emptyList())
    val all: StateFlow<List<Course>> = _all

    private fun dir(ctx: Context) = File(ctx.filesDir, "courses").apply { mkdirs() }
    private fun meta(ctx: Context, id: String) = File(dir(ctx), "$id.json")
    fun local(ctx: Context, c: Course) = File(ctx.filesDir, "pdfs/${c.subject}/${c.name}")
    fun transcript(ctx: Context, id: String) = File(ctx.filesDir, "transcripts/$id.txt")

    fun refresh(ctx: Context) = synchronized(lock) {
        _all.value = dir(ctx).listFiles { f -> f.name.endsWith(".json") }?.mapNotNull { f ->
            runCatching { Course.fromJson(JSONObject(f.readText())) }.getOrNull()
        }?.sortedWith(ORDER) ?: emptyList()
    }

    private val ORDER = compareByDescending<Course> { it.date }.thenByDescending { it.created }

    fun get(ctx: Context, id: String): Course? = synchronized(lock) {
        runCatching { Course.fromJson(JSONObject(meta(ctx, id).readText())) }.getOrNull()
    }

    fun save(ctx: Context, c: Course) = synchronized(lock) {
        meta(ctx, c.id).writeAtomic(c.toJson().toString())
        _all.value = (_all.value.filter { it.id != c.id } + c).sortedWith(ORDER)
    }

    fun update(ctx: Context, id: String, f: (Course) -> Course): Course? = synchronized(lock) {
        get(ctx, id)?.let(f)?.also { save(ctx, it) }
    }

    fun of(subject: String) = _all.value.filter { it.subject == subject }

    /** R101_2026-12-15.pdf, puis _2, _3... */
    fun freeName(ctx: Context, s: Subject, date: String): String = synchronized(lock) {
        val stem = "${s.folder.replace(".", "")}_$date"
        val used = _all.value.map { it.name.lowercase() }.toSet()
        generateSequence(1) { it + 1 }.map { if (it == 1) "$stem.pdf" else "${stem}_$it.pdf" }
            .first { it.lowercase() !in used && !File(ctx.filesDir, "pdfs/${s.id}/$it").exists() }
    }

    /** Copies confirmées en dehors de celle visée. Discord n'est pas un stockage, il ne compte pas. */
    fun safeWithoutLocal(c: Course) = c.server.sent || c.notion.sent
    fun isLastCopy(ctx: Context, c: Course, removing: Dest?): Boolean = when (removing) {
        null -> !safeWithoutLocal(c)
        Dest.SERVER -> !local(ctx, c).exists() && !c.notion.sent
        Dest.NOTION -> !local(ctx, c).exists() && !c.server.sent
        Dest.DISCORD -> false
    }

    /** Le PDF est-il en sécurité là où l'utilisateur l'a choisi ? L'audio n'est supprimé qu'à partir de là. */
    fun settled(ctx: Context, c: Course) = if (c.stays) local(ctx, c).length() > 0 || safeWithoutLocal(c) else c.allSafeSent

    /**
     * Une fois le PDF rangé : supprime l'audio, puis la transcription si elle n'est pas conservée,
     * puis la copie locale si le téléphone n'est pas coché et que tous les envois demandés ont réussi.
     */
    fun settle(ctx: Context, id: String) = synchronized(lock) {
        val c = get(ctx, id) ?: return@synchronized
        if (!settled(ctx, c)) return@synchronized
        if (!c.stays && c.allSent && Dest.entries.none { c.send(it).busy } && c.redo.isEmpty())
            local(ctx, c).delete()
        if (Sessions.load(ctx, id)?.state == "stored") Sessions.delete(ctx, id)
        if (c.redo.isEmpty() && c.textUntil < System.currentTimeMillis()) transcript(ctx, id).delete()
        _all.value = _all.value.toList()
    }

    /** Fichier local, téléchargé depuis le serveur ou Notion si besoin. */
    fun fetch(ctx: Context, c: Course): File {
        val f = local(ctx, c)
        if (f.length() > 0) return f
        val dest = if (Storage.PHONE !in c.places) File(ctx.cacheDir, "pdf/${c.id}/${c.name}") else f
        if (dest.length() > 0) return dest
        when {
            c.server.sent -> ServerApi(ctx).download(c.server.ref?.optString("path") ?: "", dest)
            c.notion.sent -> Notion(ctx).download(c.notion.ref?.optString("pdf") ?: "", dest)
            else -> throw UserError(R.string.err_pdf_missing)
        }
        if (!PdfTools.isValid(dest)) { dest.delete(); throw UserError(R.string.err_pdf_broken) }
        _all.value = _all.value.toList()
        return dest
    }

    fun forget(ctx: Context, id: String) = synchronized(lock) {
        val c = get(ctx, id) ?: return@synchronized
        local(ctx, c).delete()
        File(ctx.cacheDir, "pdf/$id").deleteRecursively()
        transcript(ctx, id).delete()
        meta(ctx, id).delete()
        if (Sessions.load(ctx, id)?.state == "stored") Sessions.delete(ctx, id)
        _all.value = _all.value.filter { it.id != id }
    }

    fun move(ctx: Context, id: String, to: String) = synchronized(lock) {
        val c = get(ctx, id) ?: return@synchronized
        val from = local(ctx, c); val n = c.copy(subject = to); val dst = local(ctx, n)
        if (from.exists()) {
            dst.parentFile?.mkdirs()
            if (!from.renameTo(dst)) throw UserError(R.string.err_storage)
        }
        save(ctx, n)
    }

    fun share(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, ctx.tr(R.string.share)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
