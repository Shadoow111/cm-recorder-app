package fr.shadoow.cmrec

/** Présentations du PDF. id = classe CSS dans assets/pdf/style.css, page = marge en centimètres. */
data class Style(val id: String, val label: Int, val detail: Int, val thumb: Int, val margin: Double)

object Styles {
    val all = listOf(
        Style("classique", R.string.style_classic, R.string.style_classic_d, R.drawable.style_classique, 2.2),
        Style("moderne", R.string.style_modern, R.string.style_modern_d, R.drawable.style_moderne, 2.0),
        Style("fiche", R.string.style_cards, R.string.style_cards_d, R.drawable.style_fiche, 1.8),
        Style("compact", R.string.style_compact, R.string.style_compact_d, R.drawable.style_compact, 1.3),
        Style("lecture", R.string.style_easy, R.string.style_easy_d, R.drawable.style_lecture, 2.0),
        Style("sobre", R.string.style_plain, R.string.style_plain_d, R.drawable.style_sobre, 2.0),
    )
    fun get(id: String) = all.firstOrNull { it.id == id } ?: all.first()
}
