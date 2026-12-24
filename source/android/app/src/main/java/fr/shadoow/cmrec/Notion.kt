package fr.shadoow.cmrec

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * D'où vient le jeton Notion. Aujourd'hui : l'intégration personnelle de l'utilisateur. Une connexion OAuth
 * (avec un serveur qui garde le secret client) pourra s'ajouter ici sans toucher au reste.
 */
fun interface NotionAuth { fun token(): String? }

data class NotionPage(val id: String, val title: String)

/** API officielle Notion (documentation : developers.notion.com, version 2026-12-01). */
class Notion(
    private val ctx: Context,
    private val auth: NotionAuth = NotionAuth { Secrets.get(ctx, Secrets.NOTION) },
) {
    companion object {
        const val VERSION = "2026-12-01"
        /** un envoi en une seule partie est limité à 20 Mio */
        const val SINGLE_MAX = 20L * 1024 * 1024
        const val INTEGRATIONS = "https://app.notion.com/developers/connections"

        /** Accepte un UID, avec ou sans tirets, ou un lien Notion. Dans « ?p=... », c'est la page ouverte en aperçu. */
        fun parseId(input: String): String? {
            val t = input.trim()
            val hex = Regex("[0-9a-fA-F]{8}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{4}-?[0-9a-fA-F]{12}(?![0-9a-fA-F])")
            val raw = Regex("[?&]p=([0-9a-fA-F-]{32,36})").find(t)?.groupValues?.get(1)
                ?: hex.findAll(t.substringBefore('?').substringBefore('#')).lastOrNull()?.value ?: return null
            val h = raw.replace("-", "").lowercase()
            if (h.length != 32) return null
            return "${h.take(8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}"
        }
    }

    private fun <T> ask(f: (Map<String, String>) -> T): T {
        val t = auth.token() ?: throw UserError(R.string.err_notion_none)
        return try { f(mapOf("Authorization" to "Bearer $t", "Notion-Version" to VERSION)) } catch (e: HttpError) {
            throw when (e.code) {
                401 -> UserError(R.string.err_notion_token)
                403 -> UserError(R.string.err_notion_rights)
                404 -> NotFound()
                400 -> Refused((e.json?.str("message") ?: "").take(200))
                else -> e       // 409, 429, 5xx : à réessayer
            }
        }
    }

    class NotFound : UserError(R.string.err_notion_access)
    class Refused(msg: String) : UserError(R.string.err_notion_refused, msg)

    private fun get(path: String) = ask { Http.obj("GET", "${Endpoints.notion}/v1/$path", it) }
    private fun send(method: String, path: String, o: JSONObject) = ask { Http.obj(method, "${Endpoints.notion}/v1/$path", it, Http.json(o)) }

    /** (nom de l'espace ou de l'intégration, taille maximale d'un fichier) */
    fun me(): Pair<String, Long> {
        val o = get("users/me"); val bot = o.optJSONObject("bot")
        val max = bot?.optJSONObject("workspace_limits")?.optLong("max_file_upload_size_in_bytes") ?: 0
        val name = listOfNotNull(o.str("name"), bot?.str("workspace_name")).filter { it.isNotBlank() }.joinToString(" · ")
        return name to (if (max > 0) minOf(max, SINGLE_MAX) else 5L * 1024 * 1024)
    }

    private fun title(o: JSONObject): String {
        val props = o.optJSONObject("properties")
        val t = props?.keys()?.asSequence()?.mapNotNull { props.optJSONObject(it) }?.firstOrNull { it.optString("type") == "title" || it.has("title") }
        return plain(t?.optJSONArray("title")).ifBlank { ctx.tr(R.string.untitled) }
    }

    private fun plain(a: JSONArray?) = a?.objects()?.joinToString("") {
        it.str("plain_text") ?: it.optJSONObject("text")?.optString("content") ?: ""
    }?.trim() ?: ""

    fun search(q: String): List<NotionPage> = send("POST", "search", JSONObject().put("query", q).put("page_size", 50)
        .put("filter", JSONObject().put("property", "object").put("value", "page"))
        .put("sort", JSONObject().put("timestamp", "last_edited_time").put("direction", "descending")))
        .optJSONArray("results")?.objects()?.filter { !it.optBoolean("in_trash") }?.map { NotionPage(it.getString("id"), title(it)) } ?: emptyList()

    /** Vérifie l'accès et renvoie le titre de la page. */
    fun page(id: String): NotionPage {
        val o = get("pages/$id")
        if (o.optBoolean("in_trash")) throw UserError(R.string.err_notion_trash)
        return NotionPage(o.optString("id", id), title(o))
    }

    private fun children(id: String): Sequence<JSONObject> = sequence {
        var cur = ""
        while (true) {
            val o = get("blocks/$id/children?page_size=100$cur")
            o.optJSONArray("results")?.objects()?.let { yieldAll(it) }
            val next = o.str("next_cursor")
            if (!o.optBoolean("has_more") || next.isNullOrBlank()) break
            cur = "&start_cursor=" + Http.enc(next)
        }
    }

    /** Le bloc, ou null s'il a été supprimé dans Notion. */
    private fun block(id: String): JSONObject? = try { get("blocks/$id").takeIf { !it.optBoolean("in_trash") } } catch (e: NotFound) { null }

    private fun text(t: String) = JSONArray().put(JSONObject().put("type", "text").put("text", JSONObject().put("content", t.take(1900))))
    private fun pdf(upload: String) = JSONObject().put("type", "file_upload").put("file_upload", JSONObject().put("id", upload))

    /** Titre dépliable de la page : retrouvé s'il existe, sinon créé à la fin. Aucun autre bloc n'est modifié. */
    private fun container(page: String): String {
        val prefs = Prefs(ctx)
        // le titre a pu être créé quand l'appli était dans une autre langue
        val names = Lang.all.map { Lang.context(ctx, it.first).getString(R.string.notion_toggle) }
        prefs.notionContainer(page)?.let { if (block(it) != null) return it }
        val found = children(page).firstOrNull { b ->
            val t = b.optString("type"); val h = b.optJSONObject(t)
            t.startsWith("heading_") && h?.optBoolean("is_toggleable") == true && plain(h.optJSONArray("rich_text")) in names
        }?.getString("id")
        val id = found ?: send("PATCH", "blocks/$page/children", JSONObject().put("position", JSONObject().put("type", "end"))
            .put("children", JSONArray().put(JSONObject().put("object", "block").put("type", "heading_2").put("heading_2",
                JSONObject().put("rich_text", text(ctx.tr(R.string.notion_toggle))).put("is_toggleable", true)))))
            .getJSONArray("results").getJSONObject(0).getString("id")
        prefs.setNotionContainer(page, id)
        return id
    }

    private fun upload(f: File, name: String): String {
        val id = send("POST", "file_uploads", JSONObject().put("mode", "single_part").put("filename", name)
            .put("content_type", "application/pdf")).getString("id")
        val o = ask { h -> Http.obj("POST", "${Endpoints.notion}/v1/file_uploads/$id/send", h,
            Http.multipart(listOf(Http.Part("file", "application/pdf", name, f.readBytes())))) }
        if (o.optString("status") != "uploaded") throw java.io.IOException("envoi incomplet")
        return id
    }

    /**
     * Range le PDF dans la page et renvoie les ID de ses blocs. ref : ID d'un envoi précédent du même cours,
     * remplacé sur place. others : blocs des autres cours, pour ne jamais les confondre avec celui-ci.
     */
    fun attach(page: String, line: String, name: String, f: File, ref: JSONObject?, others: Set<String>): JSONObject {
        val old = ref?.takeIf { it.optString("page") == page }
        val oldPdf = old?.str("pdf")?.let { id -> block(id)?.let { id } }
        val box = container(page)
        if (oldPdf != null) {
            val para = old.str("line")
            val up = upload(f, name)
            val pdfId = try {
                send("PATCH", "blocks/$oldPdf", JSONObject().put("pdf", JSONObject().put("file_upload", JSONObject().put("id", up))))
                oldPdf
            } catch (e: Refused) {
                // remplacement sur place refusé : nouveau bloc juste après la date, puis retrait de l'ancien
                val body = JSONObject().put("children", JSONArray().put(pdfBlock(up)))
                if (para != null && block(para) != null)
                    body.put("position", JSONObject().put("type", "after_block").put("after_block", JSONObject().put("id", para)))
                val id = send("PATCH", "blocks/$box/children", body).getJSONArray("results").getJSONObject(0).getString("id")
                ask { Http.obj("DELETE", "${Endpoints.notion}/v1/blocks/$oldPdf", it) }
                id
            }
            if (para != null) runCatching { send("PATCH", "blocks/$para", JSONObject().put("paragraph", JSONObject().put("rich_text", text(line)))) }
            return ref(page, box, para, pdfId)
        }
        // un envoi précédent a pu réussir sans que la réponse arrive : on cherche ses blocs avant d'en créer
        if (ref != null) {
            val l = children(box).toList()
            for (i in 0 until l.size - 1) {
                val a = l[i]; val b = l[i + 1]
                if (a.optString("type") == "paragraph" && b.optString("type") == "pdf" && b.getString("id") !in others &&
                    plain(a.optJSONObject("paragraph")?.optJSONArray("rich_text")) == line)
                    return ref(page, box, a.getString("id"), b.getString("id"))
            }
        }
        val up = upload(f, name)
        val r = send("PATCH", "blocks/$box/children", JSONObject().put("children", JSONArray()
            .put(JSONObject().put("object", "block").put("type", "paragraph").put("paragraph", JSONObject().put("rich_text", text(line))))
            .put(pdfBlock(up)))).getJSONArray("results").objects()
        val p = r.firstOrNull { it.optString("type") == "pdf" }?.getString("id") ?: throw UserError(R.string.err_answer)
        return ref(page, box, r.first().getString("id"), p)
    }

    private fun pdfBlock(up: String) = JSONObject().put("object", "block").put("type", "pdf").put("pdf", pdf(up))
    private fun ref(page: String, box: String, line: String?, pdf: String) =
        JSONObject().put("page", page).put("box", box).put("line", line).put("pdf", pdf)

    /** Le PDF est réellement présent et téléchargeable dans Notion. */
    fun confirm(blockId: String): Boolean = fileUrl(blockId) != null

    private fun fileUrl(id: String): String? = block(id)?.optJSONObject("pdf")?.let { p ->
        p.optJSONObject("file")?.str("url") ?: p.optJSONObject("external")?.str("url")
    }

    fun download(blockId: String, dest: File) =
        Http.download(fileUrl(blockId) ?: throw UserError(R.string.err_notion_gone), dest, follow = true)

    /** Retire uniquement les blocs créés pour ce cours. */
    fun remove(ref: JSONObject) {
        for (k in listOf("pdf", "line")) ref.str(k)?.let { id ->
            try { ask { Http.obj("DELETE", "${Endpoints.notion}/v1/blocks/$id", it) } } catch (e: NotFound) { } catch (e: Refused) { }
        }
    }
}
