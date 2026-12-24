package fr.shadoow.cmrec

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Adresses des services. Modifiables uniquement par les tests automatiques. */
object Endpoints {
    @Volatile var gemini = "https://generativelanguage.googleapis.com"
    @Volatile var openai = "https://api.openai.com"
    @Volatile var openaiAuth = "https://auth.openai.com/api/accounts"
    @Volatile var openrouter = "https://openrouter.ai"
    @Volatile var claude = "https://api.anthropic.com"
    @Volatile var notion = "https://api.notion.com"
    @Volatile var discord = "https://discord.com/api/v10"
    @Volatile var update = BuildConfig.UPDATE
}

/** Erreur destinée à l'utilisateur : le texte vient des ressources, donc traduisible. */
open class UserError(val res: Int, vararg val args: Any) : Exception("erreur $res")

class HttpError(val code: Int, val body: String, val retryAfterSec: Double?) : IOException("HTTP $code") {
    val json: JSONObject? by lazy { runCatching { JSONObject(body) }.getOrNull() }
}

/** Texte affichable d'une erreur. Ne contient jamais ni clé, ni jeton, ni en-tête. */
fun Throwable.toText(ctx: Context): String = when (this) {
    is AiError -> (if (who.isEmpty()) "" else "$who : ") + ctx.tr(res, *args)
    is UserError -> ctx.tr(res, *args)
    is HttpError -> ctx.tr(R.string.err_http, code)
    is java.net.SocketTimeoutException -> ctx.tr(R.string.err_timeout)
    is javax.net.ssl.SSLException -> ctx.tr(R.string.err_tls)
    is IOException -> ctx.tr(R.string.err_network)
    else -> ctx.tr(R.string.err_unknown, javaClass.simpleName)
}

object Http {
    /** Corps envoyé en flux, de taille connue. */
    class Body(val type: String, val length: Long, val write: (java.io.OutputStream) -> Unit)

    fun json(o: JSONObject): Body = o.toString().toByteArray().let { b -> Body("application/json; charset=utf-8", b.size.toLong()) { it.write(b) } }
    fun form(vararg f: Pair<String, String>): Body = f.joinToString("&") { "${it.first}=${enc(it.second)}" }.toByteArray()
        .let { b -> Body("application/x-www-form-urlencoded", b.size.toLong()) { it.write(b) } }
    fun file(type: String, f: File) = Body(type, f.length()) { out -> f.inputStream().use { it.copyTo(out) } }

    class Part(val name: String, val type: String, val fileName: String?, val data: ByteArray)

    fun multipart(parts: List<Part>): Body {
        val sep = "cm" + java.util.UUID.randomUUID().toString().replace("-", "")
        val b = ByteArrayOutputStream()
        for (p in parts) {
            b.write("--$sep\r\nContent-Disposition: form-data; name=\"${p.name}\"".toByteArray())
            if (p.fileName != null) b.write("; filename=\"${p.fileName.replace("\"", "")}\"".toByteArray())
            b.write("\r\nContent-Type: ${p.type}\r\n\r\n".toByteArray())
            b.write(p.data); b.write("\r\n".toByteArray())
        }
        b.write("--$sep--\r\n".toByteArray())
        return Body("multipart/form-data; boundary=$sep", b.size().toLong()) { b.writeTo(it) }
    }

    fun <T> call(
        method: String, url: String, headers: Map<String, String> = emptyMap(), body: Body? = null,
        readTimeoutMs: Int = 120_000, follow: Boolean = false, read: (InputStream) -> T,
    ): T {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 20_000
            c.readTimeout = readTimeoutMs
            c.useCaches = false
            c.instanceFollowRedirects = follow       // un jeton ne doit pas suivre une redirection
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", body.type)
                c.setFixedLengthStreamingMode(body.length)
                // le serveur peut refuser avant la fin de l'envoi : on lit quand même sa réponse
                try { c.outputStream.use(body.write) } catch (e: IOException) {
                    if (runCatching { c.responseCode }.getOrDefault(-1) < 400) throw e
                }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val txt = c.errorStream?.use { it.readBytes().take(20_000).toByteArray().decodeToString() } ?: ""
                throw HttpError(code, txt, c.getHeaderField("Retry-After")?.toDoubleOrNull())
            }
            return c.inputStream.use(read)
        } catch (e: SecurityException) {
            throw IOException("réseau refusé")
        } finally {
            c.disconnect()
        }
    }

    /** Réponse envoyée au fil de l'eau (SSE) : f reçoit chaque objet JSON. */
    inline fun events(inp: InputStream, crossinline f: (JSONObject) -> Unit) = inp.bufferedReader().forEachLine { line ->
        if (line.startsWith("data:")) runCatching { JSONObject(line.substring(5)) }.getOrNull()?.let { f(it) }
    }

    fun text(method: String, url: String, headers: Map<String, String> = emptyMap(), body: Body? = null): String =
        call(method, url, headers, body) { it.readBytes().decodeToString() }

    fun obj(method: String, url: String, headers: Map<String, String> = emptyMap(), body: Body? = null): JSONObject =
        text(method, url, headers, body).let { t ->
            runCatching { JSONObject(t.ifBlank { "{}" }) }.getOrElse { throw UserError(R.string.err_answer) }
        }

    /** Téléchargement vers un fichier, jamais visible à moitié écrit. */
    fun download(url: String, dest: File, headers: Map<String, String> = emptyMap(), follow: Boolean = false) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, ".${dest.name}.part")
        try {
            call("GET", url, headers, follow = follow) { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (!tmp.renameTo(dest)) throw IOException("écriture impossible")
        } finally { tmp.delete() }
    }

    fun enc(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** HTTP simple vers une machine qui n'est ni sur le réseau local ni sur Tailscale. */
    fun isRiskyHttp(url: String): Boolean {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!u.scheme.equals("http", ignoreCase = true)) return false
        val h = (u.host ?: return true).lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".ts.net")) return false
        if (':' in h) return !(h == "::1" || h.startsWith("fe80") || h.startsWith("fc") || h.startsWith("fd"))
        if ('.' !in h) return false              // nom court : résolu seulement en local
        val p = h.split(".").map { it.toIntOrNull() ?: return true }
        if (p.size != 4) return true
        return !(p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 169 && p[1] == 254) || (p[0] == 100 && p[1] in 64..127))
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

/** Écriture atomique : l'ancien contenu reste en place si l'appli est coupée au milieu. */
fun File.writeAtomic(text: String) {
    parentFile?.mkdirs()
    val tmp = File(parentFile, "$name.tmp")
    java.io.FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
    if (!tmp.renameTo(this)) throw IOException("écriture impossible")
}
