package fr.shadoow.cmrec

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Langue de l'appli. À partir d'Android 13, c'est le réglage « langue de l'appli » du système ; avant, un réglage à nous. */
object Lang {
    /** code et nom dans la langue elle-même */
    val all = listOf("en" to "English", "zh" to "中文", "hi" to "हिन्दी", "es" to "Español", "fr" to "Français", "ar" to "العربية",
        "bn" to "বাংলা", "pt" to "Português", "ru" to "Русский", "id" to "Bahasa Indonesia")

    /** langue choisie, vide = celle du téléphone */
    fun chosen(ctx: Context): String {
        val t = if (Build.VERSION.SDK_INT >= 33) ctx.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) "" else it[0].language }
            else Prefs(ctx).lang
        return if (t == "in") "id" else t
    }

    /** langue réellement affichée */
    fun shown(ctx: Context): String = ctx.tr(R.string.lang)

    fun set(ctx: Context, tag: String) {
        if (Build.VERSION.SDK_INT >= 33)
            ctx.getSystemService(LocaleManager::class.java).applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        else {
            Prefs(ctx).lang = tag
            (ctx.applicationContext as App).relocale()
        }
    }

    private fun conf(tag: String) = Configuration().apply { fontScale = 0f; setLocale(Locale.forLanguageTag(tag)) }   // 0 : taille du texte inchangée
    fun context(base: Context, tag: String): Context = base.createConfigurationContext(conf(tag))

    /** Contexte de base d'une activité ou d'un service. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val t = Prefs(base).lang
        return if (t.isEmpty()) base else context(base, t)
    }

    /** Textes de l'application elle-même (notifications, travaux en arrière-plan). */
    fun resources(base: Context): Resources? {
        if (Build.VERSION.SDK_INT >= 33) return null
        val t = Prefs(base).lang
        Locale.setDefault(if (t.isEmpty()) Resources.getSystem().configuration.locales[0] else Locale.forLanguageTag(t))
        return if (t.isEmpty()) null else context(base, t).resources
    }
}

/** Texte de l'appli dans la langue choisie, même hors écran (notifications, travaux en arrière-plan). */
fun Context.tr(id: Int, vararg args: Any): String {
    val r = (applicationContext as? App)?.texts ?: resources
    return if (args.isEmpty()) r.getString(id) else r.getString(id, *args)
}

/** Date d'un cours dans une langue : 15/12/2026 en français, forme habituelle du pays ailleurs. */
fun showDate(iso: String, lang: String): String {
    val d = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
    return if (lang == "fr") iso.split("-").reversed().joinToString("/")
    else d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.forLanguageTag(lang)))
}
