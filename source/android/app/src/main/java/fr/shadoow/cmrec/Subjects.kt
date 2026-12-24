package fr.shadoow.cmrec

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.UUID

data class Subject(
    val id: String,
    val name: String,
    val code: String = "",
    /** couleur ARGB, 0 = aucune */
    val color: Int = 0,
    /** dossier sur le serveur et début du nom des fichiers, unique et figé à la création */
    val folder: String,
    val notionPage: String = "",
    val notionTitle: String = "",
    /** destinations des PDF (voir [Storage]), vide = réglage général */
    val storage: String = "",
    /** présentation du PDF (voir [Styles]), vide = classique */
    val style: String = "",
    /** consignes ajoutées au prompt général */
    val extra: String = "",
    val archived: Boolean = false,
) {
    /** Nom court pour les notifications et les listes. */
    val label: String get() = code.ifBlank { name }
    val full: String get() = if (code.isBlank() || code == name) name else "$code · $name"

    fun places(ctx: Context): Set<String> = Storage.parse(storage.ifBlank { Prefs(ctx).storage }).ifEmpty { setOf(Storage.PHONE) }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("code", code).put("color", color)
        .put("folder", folder).put("notionPage", notionPage).put("notionTitle", notionTitle).put("storage", storage)
        .put("style", style).put("extra", extra).put("archived", archived)

    companion object {
        fun fromJson(o: JSONObject) = Subject(o.getString("id"), o.getString("name"), o.optString("code"), o.optInt("color"),
            o.getString("folder"), o.optString("notionPage"), o.optString("notionTitle"), o.optString("storage"),
            o.optString("style"), o.optString("extra"), o.optBoolean("archived"))
    }
}

/** « Bases de données » -> « Bases-de-donnees », « 数学 » -> « shu-xue » : sûr comme nom de fichier et de dossier. */
fun slug(s: String): String = android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII").transliterate(s)
    .replace(Regex("[^A-Za-z0-9.]+"), "-").replace(Regex("\\.{2,}"), ".").trim('-', '.').take(40).trim('-', '.').ifEmpty { "Cours" }

object Subjects {
    enum class Clash { NONE, NAME, CODE }

    private val lock = Any()
    private val _all = MutableStateFlow<List<Subject>>(emptyList())
    val all: StateFlow<List<Subject>> = _all

    private fun file(ctx: Context) = File(ctx.filesDir, "subjects.json")

    fun refresh(ctx: Context) = synchronized(lock) {
        _all.value = runCatching { JSONArray(file(ctx).readText()).objects().map(Subject::fromJson) }.getOrDefault(emptyList())
    }

    private fun write(ctx: Context, l: List<Subject>) {
        file(ctx).writeAtomic(JSONArray(l.map { it.toJson() }).toString())
        _all.value = l
    }

    fun get(id: String): Subject? = _all.value.firstOrNull { it.id == id }

    private fun norm(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        .replace(Regex("\\s+"), " ").lowercase()

    /** Doublon de nom ou de code, sans tenir compte des majuscules et des accents. */
    fun clash(name: String, code: String, except: String? = null): Clash {
        val others = _all.value.filter { it.id != except }
        return when {
            others.any { norm(it.name) == norm(name) } -> Clash.NAME
            code.isNotBlank() && others.any { norm(it.code) == norm(code) } -> Clash.CODE
            else -> Clash.NONE
        }
    }

    fun create(ctx: Context, name: String, code: String = "", color: Int = 0, id: String? = null, folder: String? = null): Subject =
        synchronized(lock) {
            val base = folder ?: slug(code.ifBlank { name })
            var f = base; var n = 2
            while (_all.value.any { it.folder.equals(f, ignoreCase = true) }) f = "$base-${n++}"
            val s = Subject(id ?: UUID.randomUUID().toString().take(13), name.trim(), code.trim(), color, f)
            write(ctx, _all.value + s)
            s
        }

    fun save(ctx: Context, s: Subject) = synchronized(lock) { write(ctx, _all.value.map { if (it.id == s.id) s else it }) }
    fun remove(ctx: Context, id: String) = synchronized(lock) { write(ctx, _all.value.filter { it.id != id }) }
}
