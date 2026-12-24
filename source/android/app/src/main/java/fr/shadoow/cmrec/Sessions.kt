package fr.shadoow.cmrec

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

/**
 * Une session d'enregistrement, persistée dans files/sessions/<sid>/session.json.
 * Les morceaux audio (NNN.aac), leur heure de début (NNN.start), les transcriptions partielles (tNNN.txt)
 * et le cours rédigé (cours.md) sont dans le même dossier, jusqu'à ce que le PDF soit rangé.
 * module contient l'identifiant de la matière.
 */
data class Session(
    val sid: String,
    val module: String,
    val date: String,
    val startedAt: Long,
    /**
     * recording, paused ; stopped (à traiter), processing, waiting (réseau ou quota), needs_key, failed ;
     * stored (PDF créé, en attente de rangement).
     */
    val state: String,
    val elapsedMs: Long = 0,
    /** heure (ms) de début de la portion en cours d'enregistrement, 0 si à l'arrêt */
    val runStart: Long = 0,
    val nextSeq: Int = 0,
    val chunks: List<Int> = emptyList(),
    val error: String? = null,
    /** étape en cours : transcribe, write, pdf */
    val step: String = "",
    val done: Int = 0,
    val total: Int = 0,
    /** heure de reprise prévue après un quota atteint, 0 sinon */
    val resumeAt: Long = 0,
    /** parties refusées deux fois par le fournisseur : remplacées par une mention dans le cours */
    val skip: Set<Int> = emptySet(),
    val events: List<String> = emptyList(),
) {
    val live: Boolean get() = state == "recording" || state == "paused"

    fun elapsedNow(now: Long = System.currentTimeMillis()): Long =
        elapsedMs + if (runStart > 0) now - runStart else 0

    fun toJson(): JSONObject = JSONObject()
        .put("sid", sid).put("module", module).put("date", date).put("startedAt", startedAt)
        .put("state", state).put("elapsedMs", elapsedMs).put("runStart", runStart)
        .put("nextSeq", nextSeq).put("chunks", JSONArray(chunks)).put("error", error)
        .put("step", step).put("done", done).put("total", total).put("resumeAt", resumeAt)
        .put("skip", JSONArray(skip.toList())).put("events", JSONArray(events))

    companion object {
        fun fromJson(o: JSONObject): Session {
            fun ints(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getInt(it) } } ?: emptyList()
            fun strs(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            fun str(k: String) = if (o.isNull(k)) null else o.optString(k)
            return Session(
                o.getString("sid"), o.getString("module"), o.getString("date"), o.getLong("startedAt"),
                o.getString("state"), o.optLong("elapsedMs"), o.optLong("runStart"), o.optInt("nextSeq"),
                ints("chunks"), str("error"), o.optString("step"), o.optInt("done"), o.optInt("total"),
                o.optLong("resumeAt"), ints("skip").toSet(), strs("events"),
            )
        }
    }
}

object Sessions {
    private val lock = Any()
    private val _all = MutableStateFlow<List<Session>>(emptyList())
    /** Toutes les sessions connues, mises à jour à chaque écriture (pour l'interface). */
    val all: StateFlow<List<Session>> = _all

    private fun root(ctx: Context) = File(ctx.filesDir, "sessions").apply { mkdirs() }
    fun dir(ctx: Context, sid: String) = File(root(ctx), sid)
    fun chunkFile(ctx: Context, sid: String, seq: Int) = File(dir(ctx, sid), "%03d.aac".format(java.util.Locale.ROOT, seq))

    fun create(ctx: Context, module: String): Session {
        val s = Session(UUID.randomUUID().toString(), module, LocalDate.now().toString(),
            System.currentTimeMillis(), "recording")
        dir(ctx, s.sid).mkdirs()
        save(ctx, s)
        return s
    }

    fun startFile(chunk: File) = File(chunk.parentFile, chunk.nameWithoutExtension + ".start")

    /**
     * Ajoute à la session les morceaux présents sur le disque mais jamais déclarés fermés (appli tuée).
     * L'ADTS reste lisible jusqu'à la dernière trame écrite.
     */
    fun recoverChunks(ctx: Context, s: Session): Session {
        val files = dir(ctx, s.sid).listFiles { f -> f.name.matches(Regex("\\d{3}\\.aac")) } ?: return s
        val extra = mutableListOf<Int>()
        for (f in files) {
            val seq = f.nameWithoutExtension.toInt()
            if (seq in s.chunks) continue
            if (f.length() < 64) { f.delete(); continue }   // vide : rien à garder
            val sf = startFile(f)
            if (!sf.exists()) sf.writeText((f.lastModified() - f.length() / 4).toString()) // 32 kbit/s = 4 o/ms
            extra += seq
        }
        if (extra.isEmpty()) return s
        return update(ctx, s.sid) { it.copy(chunks = (it.chunks + extra).distinct().sorted(),
            nextSeq = maxOf(it.nextSeq, extra.max() + 1)) } ?: s
    }

    fun load(ctx: Context, sid: String): Session? = synchronized(lock) {
        val f = File(dir(ctx, sid), "session.json")
        if (!f.exists()) null else runCatching { Session.fromJson(JSONObject(f.readText())) }.getOrNull()
    }

    fun save(ctx: Context, s: Session) = synchronized(lock) {
        val d = dir(ctx, s.sid).apply { mkdirs() }
        val tmp = File(d, "session.json.tmp")
        tmp.writeText(s.toJson().toString())
        if (!tmp.renameTo(File(d, "session.json"))) throw java.io.IOException("écriture impossible")
        refresh(ctx)
    }

    /** Lecture, modification et écriture atomiques. */
    fun update(ctx: Context, sid: String, f: (Session) -> Session): Session? = synchronized(lock) {
        val s = load(ctx, sid) ?: return null
        val n = f(s)
        save(ctx, n)
        n
    }

    fun delete(ctx: Context, sid: String) = synchronized(lock) {
        dir(ctx, sid).deleteRecursively()
        refresh(ctx)
    }

    fun refresh(ctx: Context) {
        val list = root(ctx).listFiles()?.mapNotNull { d ->
            val f = File(d, "session.json")
            if (f.exists()) runCatching { Session.fromJson(JSONObject(f.readText())) }.getOrNull() else null
        } ?: emptyList()
        _all.value = list.sortedByDescending { it.startedAt }
    }
}
