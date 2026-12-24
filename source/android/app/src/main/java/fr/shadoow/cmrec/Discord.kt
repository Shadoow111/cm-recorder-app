package fr.shadoow.cmrec

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Envoi en message privé par le bot de l'utilisateur, en simple HTTP : aucun bot à laisser allumé.
 * Documentation : docs.discord.com, API v10. 20 Mio par fichier, 25 Mio par requête.
 */
class Discord(private val ctx: Context, private val token: String? = Secrets.get(ctx, Secrets.DISCORD)) {
    companion object {
        const val MAX = 19L * 1024 * 1024
        const val PORTAL = "https://discord.com/developers/applications"
        fun serverInvite(app: String) = "https://discord.com/oauth2/authorize?client_id=$app&scope=bot&permissions=0&integration_type=0"
        fun userInstall(app: String) = "https://discord.com/oauth2/authorize?client_id=$app&scope=applications.commands&integration_type=1"
    }

    private fun ask(method: String, path: String, body: Http.Body? = null): String {
        val t = token ?: throw UserError(R.string.err_discord_none)
        try {
            return Http.text(method, Endpoints.discord + path, mapOf("Authorization" to "Bot $t",
                "User-Agent" to "DiscordBot (https://localhost, ${BuildConfig.VERSION_NAME})"), body)
        } catch (e: HttpError) {
            throw when (e.json?.optInt("code") ?: 0) {
                50278 -> UserError(R.string.err_discord_no_server)
                50007 -> UserError(R.string.err_discord_blocked)
                10013 -> UserError(R.string.err_discord_user)
                40005, 50045 -> UserError(R.string.err_too_big)
                40003 -> HttpError(429, e.body, 60.0)
                else -> when (e.code) {
                    401 -> UserError(R.string.err_discord_token)
                    403 -> UserError(R.string.err_discord_blocked)
                    404, 400 -> UserError(R.string.err_discord_user)
                    413 -> UserError(R.string.err_too_big)
                    429 -> HttpError(429, e.body, e.json?.optDouble("retry_after")?.takeIf { !it.isNaN() } ?: e.retryAfterSec)
                    else -> e
                }
            }
        }
    }

    /** app : identifiant de l'application. owner : compte qui l'a créée, donc celui de l'utilisateur. bare : ni image ni description. */
    data class Bot(val name: String, val app: String, val owner: String, val ownerName: String, val bare: Boolean)

    fun bot(): Bot {
        val o = JSONObject(ask("GET", "/users/@me"))
        val app = runCatching { JSONObject(ask("GET", "/applications/@me")) }.getOrNull()
        // une application d'équipe a pour propriétaire un compte technique : on prend le responsable de l'équipe
        val team = app?.optJSONObject("team")
        val owner = if (team == null) app?.optJSONObject("owner") else team.optJSONArray("members")?.objects()
            ?.mapNotNull { it.optJSONObject("user") }?.firstOrNull { it.optString("id") == team.optString("owner_user_id") }
        return Bot(o.optString("username"), app?.str("id") ?: o.getString("id"), owner?.str("id") ?: "", owner?.let { shown(it) } ?: "",
            app != null && o.str("avatar").isNullOrBlank() && app.str("icon").isNullOrBlank() && app.str("description").isNullOrBlank())
    }

    /** Donne au bot tout neuf l'image de l'appli et une description. Un bot déjà personnalisé n'est pas modifié. */
    fun dress(description: String) {
        val side = 512; val bmp = android.graphics.Bitmap.createBitmap(side, side, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp); c.drawColor(ctx.getColor(R.color.launcher_bg))
        ctx.getDrawable(R.drawable.ic_launcher_fg)!!.apply { setBounds(-side / 4, -side / 4, side * 5 / 4, side * 5 / 4); draw(c) }
        val png = java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val img = "data:image/png;base64," + android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
        ask("PATCH", "/applications/@me", Http.json(JSONObject().put("description", description).put("icon", img)))
        ask("PATCH", "/users/@me", Http.json(JSONObject().put("avatar", img)))
    }

    private fun shown(o: JSONObject): String {
        val n = o.str("global_name"); val u = o.optString("username")
        return if (n.isNullOrBlank()) u else "$n (@$u)"
    }

    fun user(id: String): String {
        if (!id.matches(Regex("\\d{15,21}"))) throw UserError(R.string.err_discord_user)
        val o = JSONObject(ask("GET", "/users/$id"))
        if (o.optBoolean("bot")) throw UserError(R.string.err_discord_is_bot)
        return shown(o)
    }

    private fun open(user: String) =
        JSONObject(ask("POST", "/users/@me/channels", Http.json(JSONObject().put("recipient_id", user)))).getString("id")

    private fun base(content: String, nonce: String) = JSONObject().put("content", content.take(1900))
        .put("allowed_mentions", JSONObject().put("parse", JSONArray())).put("nonce", nonce).put("enforce_nonce", true)

    fun hello(user: String, text: String) {
        val ch = open(user)
        ask("POST", "/channels/$ch/messages", Http.json(base(text, nonce())))
    }

    fun nonce(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(24)

    /**
     * nonce : le même à chaque essai d'un même envoi. Discord l'ignore après quelques minutes,
     * since : heure du premier essai,
     * d'où la recherche du message dans la conversation quand un essai précédent a pu aboutir.
     */
    fun sendPdf(user: String, text: String, name: String, f: File, nonce: String, since: Long?): JSONObject {
        val ch = open(user); val size = f.length()
        if (since != null) {
            JSONArray(ask("GET", "/channels/$ch/messages?limit=50")).objects().firstOrNull { m ->
                // l'heure d'envoi est contenue dans l'identifiant du message
                (m.optString("id").toLongOrNull() ?: 0L).shr(22) + 1_420_070_400_000L > since - 120_000 && m.optJSONArray("attachments")?.objects()?.any { it.optString("filename") == name && it.optLong("size") == size } == true
            }?.let { return JSONObject().put("channel", ch).put("message", it.getString("id")) }
        }
        val payload = base(text, nonce).put("attachments", JSONArray().put(JSONObject().put("id", 0).put("filename", name)))
        val r = JSONObject(ask("POST", "/channels/$ch/messages", Http.multipart(listOf(
            Http.Part("payload_json", "application/json", null, payload.toString().toByteArray()),
            Http.Part("files[0]", "application/pdf", name, f.readBytes())))))
        return JSONObject().put("channel", ch).put("message", r.getString("id"))
    }
}
