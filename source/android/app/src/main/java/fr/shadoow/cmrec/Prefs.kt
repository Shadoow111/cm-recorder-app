package fr.shadoow.cmrec

import android.content.Context
import android.content.SharedPreferences

/** Où vont les PDF : une ou plusieurs destinations, notées « phone,notion ». */
object Storage {
    const val PHONE = "phone"
    const val SERVER = "server"
    const val NOTION = "notion"
    const val DISCORD = "discord"
    /** ordre d'affichage */
    val all = listOf(SERVER, PHONE, NOTION, DISCORD)

    fun parse(s: String): Set<String> = s.split(",").filter { it in all }.toSet()
    fun join(l: Collection<String>): String = all.filter { it in l }.joinToString(",")
}

class Prefs(ctx: Context) {
    internal val sp: SharedPreferences = ctx.getSharedPreferences("cmrec", Context.MODE_PRIVATE)

    private fun s(k: String, d: String = "") = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()

    var server: String
        get() = s("server").trimEnd('/')
        set(v) = put("server", v.trim().trimEnd('/'))

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit().putBoolean("onboarded", v).apply()

    /** Réglage propre à la marque, impossible à vérifier automatiquement : coché à la main. */
    var vendorDone: Boolean
        get() = sp.getBoolean("vendor_done", false)
        set(v) = sp.edit().putBoolean("vendor_done", v).apply()

    /** dark, light ou system */
    var theme: String
        get() = s("theme", "dark")
        set(v) = put("theme", v)

    var storage: String
        get() = s("storage", Storage.PHONE)
        set(v) = put("storage", v)

    /** Destination retirée du réglage général, par exemple quand on délie un compte. */
    fun drop(place: String) { storage = Storage.join(Storage.parse(storage) - place).ifEmpty { Storage.PHONE } }

    /** service qui rédige le cours */
    var writer: String
        get() = s("provider", "gemini")
        set(v) = put("provider", v)

    /** service qui transcrit l'audio */
    var listener: String
        get() = s("listener", "gemini")
        set(v) = put("listener", v)

    /** Modèle choisi chez ce fournisseur, vide = choix automatique. */
    fun model(provider: String): String = s("model_$provider")
    fun setModel(provider: String, id: String) = put("model_$provider", id)

    /** inscription de cette installation chez OpenAI, réutilisée à chaque connexion. Ce n'est pas un secret. */
    var chatgptClient: String
        get() = s("chatgpt_client")
        set(v) { sp.edit().putString("chatgpt_client", v).commit() }

    /** numéro tiré au hasard pour cette installation, demandé par OpenAI, sans lien avec le téléphone ni la personne */
    val hostId: String
        @Synchronized get() = s("host_id").ifEmpty { "urn:uuid:${java.util.UUID.randomUUID()}".also { sp.edit().putString("host_id", it).commit() } }

    /** langue choisie dans l'appli avant Android 13, vide = celle du téléphone */
    var lang: String
        get() = s("lang")
        set(v) { sp.edit().putString("lang", v).commit() }

    /** Conservation de la transcription après rangement du PDF : 0, 7 ou 30 jours. */
    var keepDays: Int
        get() = sp.getInt("keep_days", 0)
        set(v) = sp.edit().putInt("keep_days", v).apply()

    var notionName: String
        get() = s("notion_name")
        set(v) = put("notion_name", v)

    var discordUser: String
        get() = s("discord_user")
        set(v) = put("discord_user", v)

    var discordName: String
        get() = s("discord_name")
        set(v) = put("discord_name", v)

    /** Bloc « CM enregistrés » créé dans chaque page Notion. */
    fun notionContainer(page: String): String? = sp.getString("notion_box_$page", null)
    fun setNotionContainer(page: String, block: String?) = sp.edit().putString("notion_box_$page", block).apply()
}
