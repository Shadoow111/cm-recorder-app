package fr.shadoow.cmrec

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Envois vers le serveur, Notion et Discord. Chacun a son état : l'échec de l'un n'arrête pas les autres. */
object Sends {
    private val locks = Dest.entries.associateWith { Mutex() }   // un envoi à la fois par destination

    fun enqueue(ctx: Context, id: String, d: Dest, now: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<SendWorker>().setConstraints(NET)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .setInputData(workDataOf("id" to id, "dest" to d.name)).addTag("cm").build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("send-${d.name}-$id",
            if (now) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, req)
    }

    /** Envois prévus à la création du PDF : toutes les destinations cochées. */
    fun auto(ctx: Context, c: Course) =
        Dest.entries.forEach { d -> if (d.place in c.places && !c.send(d).sent) ask(ctx, c.id, d) }

    /** Demande un envoi (ou un nouvel essai). Un envoi déjà réussi vers Discord repart comme nouveau message. */
    fun ask(ctx: Context, id: String, d: Dest) {
        Courses.update(ctx, id) { c ->
            val s = c.send(d)
            c.with(d, if (d == Dest.DISCORD && s.sent) Send(Send.WAITING) else s.copy(state = Send.WAITING, error = null))
        }
        enqueue(ctx, id, d, now = true)
    }

    /** Après un changement de réglages, les envois en échec vers cette destination repartent. */
    fun retryFailed(ctx: Context, d: Dest) =
        Courses.all.value.filter { it.send(d).state == Send.FAILED }.forEach { ask(ctx, it.id, d) }

    suspend fun run(ctx: Context, id: String, d: Dest): Boolean = locks.getValue(d).withLock {
        val c = Courses.get(ctx, id) ?: return true
        val s = c.send(d)
        if (!s.busy) return true
        fun set(f: (Send) -> Send) = Courses.update(ctx, id) { it.with(d, f(it.send(d))) }
        try {
            // au premier essai ref est vide ; s'il ne l'est plus, un essai précédent a pu aboutir
            set { it.copy(state = Send.SENDING, error = null, tries = it.tries + 1) }
            val file = Courses.fetch(ctx, c)
            val sub = Subjects.get(c.subject)
            val line = showDate(c.date, Lang.shown(ctx)) + " · " + c.title
            val ref = when (d) {
                Dest.SERVER -> {
                    val api = ServerApi(ctx)
                    val path = s.ref?.str("path") ?: freePath(api, sub?.folder ?: "Cours", c.name)
                    val r = JSONObject().put("path", path)
                    set { it.copy(ref = r) }       // noté avant l'envoi : un nouvel essai réécrit le même fichier
                    api.put(path, file); r
                }
                Dest.NOTION -> {
                    val page = sub?.notionPage?.ifBlank { null } ?: throw UserError(R.string.err_notion_no_page)
                    val n = Notion(ctx); val max = n.me().second
                    val light = fit(ctx, id, file, max)
                    if (light == null) {
                        Courses.update(ctx, id) { it.copy(kept = true) }
                        throw UserError(R.string.err_too_big)
                    }
                    if (light != file) Courses.update(ctx, id) { it.copy(kept = true) }   // l'original reste sur le téléphone
                    val others = Courses.all.value.filter { it.id != id }.mapNotNull { it.notion.ref?.str("pdf") }.toSet()
                    if (s.ref == null) set { it.copy(ref = JSONObject().put("page", page)) }
                    val r = n.attach(page, line, c.name, light, s.ref, others)
                    set { it.copy(ref = r) }
                    if (!n.confirm(r.getString("pdf"))) throw IOException("PDF pas encore visible dans Notion")
                    r
                }
                Dest.DISCORD -> {
                    val user = Prefs(ctx).discordUser.ifBlank { throw UserError(R.string.err_discord_none) }
                    val dc = Discord(ctx)
                    val light = fit(ctx, id, file, Discord.MAX) ?: throw UserError(R.string.err_too_big)
                    val nonce = s.ref?.str("nonce") ?: dc.nonce()
                    val since = s.ref?.optLong("since")
                    set { it.copy(ref = JSONObject().put("nonce", nonce).put("since", since ?: System.currentTimeMillis())) }
                    dc.sendPdf(user, "${sub?.full ?: ""}\n$line", c.name, light, nonce, since)
                }
            }
            set { it.copy(state = Send.SENT, ref = ref, error = null, tries = 0) }
            Courses.settle(ctx, id)
            return true
        } catch (e: UserError) {
            set { it.copy(state = Send.FAILED, error = e.toText(ctx)) }
            Notifs.sendFailed(ctx, c, Subjects.get(c.subject)?.label ?: "", d, e.toText(ctx))
            Courses.settle(ctx, id)
            return true
        } catch (e: IOException) {
            set { it.copy(state = Send.WAITING, error = e.toText(ctx)) }
            val wait = (e as? HttpError)?.retryAfterSec
            if (wait != null && wait <= 120) { delay((wait * 1000).toLong() + 250) }
            return false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            set { it.copy(state = Send.FAILED, error = e.toText(ctx)) }
            return true
        } finally {
            File(ctx.cacheDir, "leger/$id").deleteRecursively()
        }
    }

    /** Fichier à envoyer : l'original, une version allégée s'il dépasse la limite, ou null. */
    private fun fit(ctx: Context, id: String, f: File, max: Long): File? =
        if (f.length() <= max) f else PdfTools.shrink(f, max, File(ctx.cacheDir, "leger/$id"))

    /** Le serveur peut déjà contenir un cours du même nom (autre téléphone, réinstallation) : on ne l'écrase pas. */
    private fun freePath(api: ServerApi, folder: String, name: String): String {
        val used = api.list(folder).map { it.name.lowercase() }.toSet()
        val stem = name.removeSuffix(".pdf")
        return folder + "/" + generateSequence(1) { it + 1 }.map { if (it == 1) name else "$stem-$it.pdf" }.first { it.lowercase() !in used }
    }

    /** Supprime une copie. La dernière n'est supprimée que sur demande explicite (vérifié par l'écran). */
    fun delete(ctx: Context, id: String, d: Dest) {
        val c = Courses.get(ctx, id) ?: return
        val ref = c.send(d).ref
        when (d) {
            Dest.SERVER -> ref?.str("path")?.let { ServerApi(ctx).delete(it) }
            Dest.NOTION -> if (ref?.str("pdf") != null) Notion(ctx).remove(ref)
            Dest.DISCORD -> {}
        }
        WorkManager.getInstance(ctx).cancelUniqueWork("send-${d.name}-$id")
        Courses.update(ctx, id) { it.with(d, Send()) }
    }

    /**
     * Retrouve les PDF déjà présents sur le serveur et renvoie le nombre ajouté. asked = false (mise à jour
     * de l'appli) : les matières créées pour les accueillir vont dans les archives, pas sur l'accueil.
     */
    fun importServer(ctx: Context, asked: Boolean = true): Int {
        var added = 0
        for (r in ServerApi(ctx).list()) {
            val ref = Send(Send.SENT, ref = JSONObject().put("path", r.path))
            if (Courses.all.value.any { it.server.ref?.str("path") == r.path }) continue
            val sub = Subjects.all.value.firstOrNull { it.folder == r.folder }
                ?: Subjects.all.value.firstOrNull { it.id == r.folder }
                ?: Subjects.create(ctx, r.folder, id = r.folder, folder = r.folder).let { s ->
                    if (asked) s else s.copy(archived = true).also { Subjects.save(ctx, it) }
                }
            val same = Courses.of(sub.id).firstOrNull { it.name == r.name && it.server.state == Send.NONE &&
                (Courses.local(ctx, it).length() == r.size) }
            if (same != null) { Courses.update(ctx, same.id) { it.copy(server = ref) }; continue }
            val date = Regex("\\d{4}-\\d{2}-\\d{2}").find(r.name)?.value ?: java.time.Instant.ofEpochMilli(r.mtime)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            // deux PDF différents du même nom : le nom local change, pas celui du serveur
            val name = if (Courses.of(sub.id).none { it.name == r.name }) r.name
                else generateSequence(2) { it + 1 }.map { r.name.removeSuffix(".pdf") + "-$it.pdf" }.first { n -> Courses.of(sub.id).none { it.name == n } }
            Courses.save(ctx, Course(java.util.UUID.randomUUID().toString(), sub.id, date, "", name, r.mtime, r.size,
                Storage.join(listOf(Storage.PHONE, Storage.SERVER)), server = ref))
            added++
        }
        return added
    }
}

class SendWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        if (Sends.run(applicationContext, id, Dest.valueOf(inputData.getString("dest")!!))) Result.success() else Result.retry()
    }
}

/** Une seule fois, après la mise à jour depuis l'ancienne version : rattache les PDF du serveur. */
class ImportWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try { Sends.importServer(applicationContext, asked = false); Result.success() }
        catch (e: IOException) { Result.retry() } catch (e: UserError) { Result.failure() }
    }
}
