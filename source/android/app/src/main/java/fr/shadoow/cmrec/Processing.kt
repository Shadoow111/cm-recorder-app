package fr.shadoow.cmrec

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

internal val NET = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

/**
 * De l'audio au PDF. Chaque étape terminée est écrite sur le disque (tNNN.txt, cours.md, PDF) :
 * après une coupure, un quota atteint ou un redémarrage, on reprend exactement où on en était.
 */
object Processing {
    /** morceaux de 5 minutes regroupés par requête : 10 minutes, pour ménager le quota journalier */
    private const val GROUP = 2
    private val one = Mutex()      // un seul cours à la fois

    fun enqueue(ctx: Context, sid: String, delayMs: Long = 0, now: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<ProcessWorker>()
            .setConstraints(NET)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("id" to sid)).addTag("cm").build()
        // la reprise différée a son propre nom : elle est programmée par un travail encore en cours
        WorkManager.getInstance(ctx).enqueueUniqueWork(if (delayMs > 0) "later-$sid" else "process-$sid",
            if (now || delayMs > 0) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    /** Au lancement de l'appli et après une coupure : tout ce qui doit avancer repart. */
    fun resync(ctx: Context, recordingSid: String?) {
        Sessions.refresh(ctx)
        val now = System.currentTimeMillis()
        for (s in Sessions.all.value) {
            if (s.sid == recordingSid) continue
            when (s.state) {
                "stopped", "processing" -> enqueue(ctx, s.sid)
                "waiting" -> if (s.resumeAt <= now) enqueue(ctx, s.sid)
                "needs_key" -> if (Providers.ready(ctx)) enqueue(ctx, s.sid)
                "stored" -> Courses.settle(ctx, s.sid)
            }
        }
        for (c in Courses.all.value) {
            if (c.redo == "running" || c.redo == "waiting") redo(ctx, c.id)
            Dest.entries.forEach { if (c.send(it).busy) Sends.enqueue(ctx, c.id, it) }
            if (c.textUntil in 1 until now) Courses.settle(ctx, c.id)
        }
    }

    /** Nouvel essai demandé par l'utilisateur. Une partie déjà refusée par le fournisseur est alors sautée. */
    fun retry(ctx: Context, sid: String) {
        Sessions.update(ctx, sid) { it.copy(state = "stopped", error = null, resumeAt = 0) }
        enqueue(ctx, sid, now = true)
    }

    fun abandon(ctx: Context, sid: String) {
        val wm = WorkManager.getInstance(ctx)
        wm.cancelUniqueWork("process-$sid"); wm.cancelUniqueWork("later-$sid")
        Sessions.delete(ctx, sid)
    }

    sealed class End { data object Ok : End(); data object Retry : End() }

    suspend fun run(ctx: Context, sid: String, progress: suspend (String) -> Unit): End = one.withLock {
        val s0 = Sessions.load(ctx, sid) ?: return End.Ok
        if (s0.live || s0.state == "stored" || s0.state == "failed") return End.Ok
        val s = Sessions.recoverChunks(ctx, s0)
        val subject = Subjects.get(s.module)
        val label = subject?.label ?: ""
        val ear = Providers.of(ctx, Role.LISTEN); val pen = Providers.of(ctx, Role.WRITE)
        val earKey = Providers.key(ctx, ear); val penKey = Providers.key(ctx, pen)
        if (earKey == null || penKey == null) {
            Sessions.update(ctx, sid) { it.copy(state = "needs_key", error = null) }
            Notifs.needsKey(ctx, s.module)
            return End.Ok
        }
        val dir = Sessions.dir(ctx, sid)
        val groups = s.chunks.sorted().chunked(GROUP)
        var part = -1
        try {
            if (groups.isEmpty()) throw UserError(R.string.err_no_audio)
            suspend fun step(name: String, done: Int, text: String) {
                Sessions.update(ctx, sid) { it.copy(state = "processing", step = name, done = done, total = groups.size, error = null, resumeAt = 0) }
                progress("$label · $text")
            }
            // 1) transcription, partie par partie
            for ((i, g) in groups.withIndex()) {
                part = g.first()
                val out = File(dir, "t%03d.txt".format(Locale.ROOT, part))
                if (out.exists()) continue
                step("transcribe", i, ctx.tr(R.string.step_transcribe_n, i + 1, groups.size))
                val files = g.map { Sessions.chunkFile(ctx, sid, it) }.filter { it.exists() }
                val head = "[" + hour(files.firstOrNull()?.let { startMs(it) } ?: 0) + "]\n"
                val text = when {
                    files.isEmpty() || part in s.skip -> ctx.tr(R.string.gap_in_text)
                    else -> {
                        // des fichiers ADTS mis bout à bout forment un flux valide
                        val audio = ByteArrayOutputStream().also { o -> files.forEach { f -> f.inputStream().use { it.copyTo(o) } } }
                        listen(ctx, ear, earKey, audio.toByteArray(), Prompts.transcription(ctx, subject), subject?.full ?: "")
                    }
                }.trim()
                out.writeAtomic(head + text.ifEmpty { SILENCE } + "\n")
            }
            part = -1
            val texts = groups.map { File(dir, "t%03d.txt".format(Locale.ROOT, it.first())).readText().trim() }
            if (texts.all { it.endsWith(SILENCE) }) throw UserError(R.string.err_no_speech)
            val transcript = texts.joinToString("\n\n").replace(SILENCE, ctx.tr(R.string.silence_in_text))

            // 2) rédaction à partir de la transcription complète
            val md = File(dir, "cours.md")
            if (!md.exists()) {
                step("write", groups.size, ctx.tr(R.string.step_write))
                md.writeAtomic(Providers.withModel(ctx, pen, penKey, Role.WRITE) { m -> patient { pen.write(penKey, m, Prompts.writing(ctx, subject, s.date), transcript) } })
            }
            // 3) PDF, puis rangement
            step("pdf", groups.size, ctx.tr(R.string.step_pdf))
            val doc = try { Markdown.parse(md.readText(), subject?.name ?: ctx.tr(R.string.course), s.date, Lang.shown(ctx)) }
                catch (e: UserError) { md.delete(); throw e }
            store(ctx, s, subject, doc, transcript)
            End.Ok
        } catch (e: AiError) {
            when (e.kind) {
                AiError.Kind.QUOTA -> {
                    val at = maxOf(e.resumeAt, System.currentTimeMillis() + 60_000)
                    Sessions.update(ctx, sid) { it.copy(state = "waiting", error = e.toText(ctx), resumeAt = at) }
                    enqueue(ctx, sid, delayMs = at - System.currentTimeMillis())
                }
                AiError.Kind.KEY -> {
                    Sessions.update(ctx, sid) { it.copy(state = "needs_key", error = e.toText(ctx)) }
                    Notifs.needsKey(ctx, s.module, e.toText(ctx))
                }
                AiError.Kind.BLOCKED -> {
                    // au prochain essai demandé par l'utilisateur, cette partie sera remplacée par une mention
                    if (part >= 0) Sessions.update(ctx, sid) { it.copy(skip = it.skip + part) }
                    fail(ctx, s, e.toText(ctx) + if (part >= 0) " " + ctx.tr(R.string.err_ai_blocked_part, hour(startMs(Sessions.chunkFile(ctx, sid, part)))) else "")
                }
                else -> fail(ctx, s, e.toText(ctx))
            }
            End.Ok
        } catch (e: IOException) {          // réseau, 5xx : WorkManager réessaie dès que possible
            Sessions.update(ctx, sid) { it.copy(state = "waiting", error = e.toText(ctx), resumeAt = 0) }
            End.Retry
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(ctx, s, e.toText(ctx)); End.Ok
        }
    }

    private const val SILENCE = "[SILENCE]"

    /** Transcrit une partie. Une réponse vide ou anormalement courte est revérifiée une fois, la plus complète est gardée. */
    private suspend fun listen(ctx: Context, p: AiProvider, key: String, audio: ByteArray, ask: String, about: String): String {
        suspend fun once(extra: String) = Providers.withModel(ctx, p, key, Role.LISTEN) { m -> patient { p.transcribe(key, m, audio, ask + extra, about) } }.trim()
        val seconds = audio.size / 4000            // 32 kbit/s
        val a = once("")
        if (a != SILENCE && a.isNotEmpty() && (a.length >= seconds || seconds < 20)) return a
        val b = try { once("\n\nListen to the whole recording: a faint or distant voice counts as speech.") }
            catch (e: AiError) { if (a == SILENCE || a.isEmpty()) throw e else return a }   // une réponse courte vaut mieux que rien
        return listOf(a, b).filter { it != SILENCE && it.isNotEmpty() }.maxByOrNull { it.length } ?: SILENCE
    }

    /** Courtes attentes (limite par minute, serveur surchargé) absorbées sur place, le reste remonte. */
    internal suspend fun <T> patient(f: () -> T): T {
        var n = 0
        while (true) {
            try { return withContext(Dispatchers.IO) { f() } } catch (e: AiError) {
                val wait = e.resumeAt - System.currentTimeMillis()
                if (e.kind != AiError.Kind.QUOTA || wait > 90_000 || ++n > 4) throw e
                delay(maxOf(wait, 500))
            } catch (e: HttpError) {
                if (e.code < 500 || ++n > 2) throw e
                delay(2_000L shl n)
            }
        }
    }

    private fun startMs(chunk: File) = Sessions.startFile(chunk).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() ?: 0L
    private fun hour(ms: Long) = SimpleDateFormat("HH:mm", Locale.ROOT).format(Date(ms))

    private fun fail(ctx: Context, s: Session, msg: String) {
        Sessions.update(ctx, s.sid) { it.copy(state = "failed", error = msg) }
        Notifs.failed(ctx, s.module, msg)
    }

    private suspend fun store(ctx: Context, s: Session, subject: Subject?, doc: Doc, transcript: String) {
        val prefs = Prefs(ctx)
        val sub = subject ?: throw UserError(R.string.err_no_subject)
        // l'identifiant du cours est celui de la session : refaire cette étape ne crée pas de doublon
        val old = Courses.get(ctx, s.sid)
        val c0 = old ?: Course(s.sid, sub.id, s.date, doc.title, Courses.freeName(ctx, sub, s.date), System.currentTimeMillis())
        val f = Courses.local(ctx, c0)
        PdfTools.make(ctx, doc, f, sub)
        Courses.transcript(ctx, s.sid).writeAtomic(transcript)
        val c = c0.copy(title = doc.title, size = f.length(), storage = Storage.join(sub.places(ctx)),
            textUntil = if (prefs.keepDays > 0) System.currentTimeMillis() + prefs.keepDays * 86_400_000L else 0)
        Courses.save(ctx, c)
        Sessions.update(ctx, s.sid) { it.copy(state = "stored", step = "", error = null) }
        Sends.auto(ctx, c)
        Courses.settle(ctx, c.id)
        Notifs.ready(ctx, c, sub.label)
    }

    // ---- nouvelle rédaction à partir de la transcription conservée --------------------------

    fun redo(ctx: Context, id: String, now: Boolean = false, delayMs: Long = 0) {
        val req = OneTimeWorkRequestBuilder<RedoWorker>().setConstraints(NET)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("id" to id)).addTag("cm").build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(if (delayMs > 0) "redolater-$id" else "redo-$id",
            if (now || delayMs > 0) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    fun askRedo(ctx: Context, id: String) {
        Courses.update(ctx, id) { it.copy(redo = "waiting", redoError = null) }
        redo(ctx, id, now = true)
    }

    suspend fun runRedo(ctx: Context, id: String, progress: suspend (String) -> Unit): End = one.withLock {
        val c = Courses.get(ctx, id) ?: return End.Ok
        if (c.redo != "running" && c.redo != "waiting") return End.Ok
        val sub = Subjects.get(c.subject)
        fun stop(msg: String) { Courses.update(ctx, id) { it.copy(redo = "failed", redoError = msg) } }
        try {
            val t = Courses.transcript(ctx, id).takeIf { it.exists() }?.readText() ?: throw UserError(R.string.err_no_transcript)
            val p = Providers.of(ctx, Role.WRITE)
            val key = Providers.key(ctx, p) ?: throw UserError(R.string.err_ai_none)
            Courses.update(ctx, id) { it.copy(redo = "running") }
            progress((sub?.label ?: "") + " · " + ctx.tr(R.string.step_write))
            val doc = Markdown.parse(Providers.withModel(ctx, p, key, Role.WRITE) { m -> patient { p.write(key, m, Prompts.writing(ctx, sub, c.date), t) } }, c.title, c.date, Lang.shown(ctx))
            val f = Courses.local(ctx, c)
            PdfTools.make(ctx, doc, f, sub)      // l'ancien PDF n'est remplacé qu'une fois le nouveau vérifié
            File(ctx.cacheDir, "pdf/$id").deleteRecursively()
            // les copies existantes sont à refaire ; leurs références sont gardées pour remplacer, pas dupliquer
            fun again(s: Send) = if (s.state == Send.NONE) s else s.copy(state = Send.WAITING, error = null, tries = 0)
            val n = Courses.update(ctx, id) {
                it.copy(title = doc.title, size = f.length(), redo = "", redoError = null, kept = false,
                    server = again(it.server), notion = again(it.notion),
                    discord = if (Storage.DISCORD in it.places) Send(Send.WAITING) else Send())
            } ?: return End.Ok
            Dest.entries.forEach { if (n.send(it).busy) Sends.enqueue(ctx, id, it, now = true) }
            Courses.settle(ctx, id)
            Notifs.ready(ctx, n, sub?.label ?: "")
            End.Ok
        } catch (e: AiError) {
            if (e.kind == AiError.Kind.QUOTA) {
                Courses.update(ctx, id) { it.copy(redo = "waiting", redoError = e.toText(ctx)) }
                redo(ctx, id, delayMs = maxOf(60_000, e.resumeAt - System.currentTimeMillis()))
            } else stop(e.toText(ctx))
            End.Ok
        } catch (e: IOException) {
            Courses.update(ctx, id) { it.copy(redo = "waiting", redoError = e.toText(ctx)) }; End.Retry
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { stop(e.toText(ctx)); End.Ok }
    }
}

/** Travail long avec notification de progression, qui continue appli fermée. */
abstract class LongWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    abstract suspend fun work(id: String, progress: suspend (String) -> Unit): Processing.End

    private fun info(text: String): ForegroundInfo {
        val n = Notifs.progress(applicationContext, text)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(Notifs.ID_WORK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(Notifs.ID_WORK, n)
    }

    override suspend fun getForegroundInfo() = info("")

    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        val end = withContext(Dispatchers.IO) {
            work(id) { t ->
                // refusé par Android si l'appli est en arrière-plan sans exemption de batterie : on continue sans
                runCatching { setForeground(info(t)) }
            }
        }
        return if (end == Processing.End.Retry) Result.retry() else Result.success()
    }
}

class ProcessWorker(ctx: Context, p: WorkerParameters) : LongWorker(ctx, p) {
    override suspend fun work(id: String, progress: suspend (String) -> Unit) = Processing.run(applicationContext, id, progress)
}

class RedoWorker(ctx: Context, p: WorkerParameters) : LongWorker(ctx, p) {
    override suspend fun work(id: String, progress: suspend (String) -> Unit) = Processing.runRedo(applicationContext, id, progress)
}
