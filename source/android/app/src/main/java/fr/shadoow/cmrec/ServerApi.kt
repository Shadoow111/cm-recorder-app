package fr.shadoow.cmrec

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RemotePdf(val folder: String, val name: String, val size: Long, val mtime: Long) { val path get() = "$folder/$name" }

/** Client du serveur de stockage facultatif. Il ne reçoit que des PDF. */
class ServerApi(ctx: Context) {
    private val base = Prefs(ctx).server
    private val token = Secrets.get(ctx, Secrets.SERVER)

    private fun <T> ask(f: (Map<String, String>) -> T): T {
        if (base.isBlank() || token.isNullOrBlank()) throw UserError(R.string.err_server_none)
        if (!base.startsWith("http://") && !base.startsWith("https://")) throw UserError(R.string.err_server_url)
        return try { f(mapOf("Authorization" to "Bearer $token")) } catch (e: HttpError) {
            throw when (e.code) {
                401, 403 -> UserError(R.string.err_server_token)
                404 -> UserError(R.string.err_pdf_missing)
                405 -> UserError(R.string.err_server_old)
                413 -> UserError(R.string.err_server_big)
                400, 415 -> UserError(R.string.err_server_refused)
                in 300..399 -> UserError(R.string.err_server_url)
                else -> e
            }
        } catch (e: java.net.MalformedURLException) { throw UserError(R.string.err_server_url) }
    }

    private fun url(path: String) = "$base/api/pdfs/" + path.split("/").joinToString("/") { Http.enc(it) }

    fun check() {
        val o = ask { Http.obj("GET", "$base/api/check", it) }
        if (o.optString("service") != "cm-recorder-stockage") throw UserError(R.string.err_server_old)
        if (!o.optBoolean("ok")) throw UserError(R.string.err_server_readonly)
    }

    fun list(folder: String? = null): List<RemotePdf> {
        val t = ask { Http.text("GET", "$base/api/pdfs" + (folder?.let { f -> "?module=${Http.enc(f)}" } ?: ""), it) }
        val a = runCatching { JSONArray(t) }.getOrElse { throw UserError(R.string.err_answer) }
        return a.objects().map { RemotePdf(it.getString("module"), it.getString("name"), it.optLong("size"), it.optLong("mtime")) }
    }

    /** Envoie et vérifie que le serveur a bien reçu le même contenu. */
    fun put(path: String, f: File) {
        val o: JSONObject = ask { Http.obj("PUT", url(path), it, Http.file("application/pdf", f)) }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        if (o.optLong("size") != f.length() || o.optString("sha256") != sha) throw java.io.IOException("copie incomplète")
    }

    fun download(path: String, dest: File) = ask { Http.download(url(path), dest, it) }

    /** Déjà absent : rien à faire. */
    fun delete(path: String) {
        try { ask { Http.text("DELETE", url(path), it) } } catch (e: UserError) { if (e.res != R.string.err_pdf_missing) throw e }
    }
}
