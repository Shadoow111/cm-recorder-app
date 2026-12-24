package fr.shadoow.cmrec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PdfPrinter
import android.print.PrintAttributes
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Fabrication du PDF sur le téléphone : Markdown -> page HTML embarquée (KaTeX, polices) -> impression PDF. */
object PdfTools {
    /** Crée le PDF, retire ses métadonnées et le vérifie. out n'existe que si tout a réussi. */
    suspend fun make(ctx: Context, doc: Doc, out: File, subject: Subject? = null) = make(ctx, doc, out, subject?.style ?: "", subject?.color ?: 0)

    suspend fun make(ctx: Context, doc: Doc, out: File, style: String, color: Int) {
        val tmp = File(out.parentFile, ".${out.name}.brut").apply { parentFile?.mkdirs(); delete() }
        try {
            print(ctx, doc, tmp, Styles.get(style), color)
            withContext(Dispatchers.IO) {
                val clean = scrub(tmp.readBytes())
                java.io.FileOutputStream(tmp).use { it.write(clean); it.fd.sync() }
                if (leftovers(clean).isNotEmpty() || !isValid(tmp)) throw UserError(R.string.err_pdf_broken)
                if (!tmp.renameTo(out)) throw UserError(R.string.err_storage)
            }
        } finally { tmp.delete() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun print(ctx: Context, doc: Doc, out: File, style: Style, color: Int) = withContext(Dispatchers.Main) {
        // contexte d'origine : avant Android 13, celui de l'appli porte une autre langue et n'a pas les ressources du moteur
        val web = try { WebView((ctx.applicationContext as App).baseContext) } catch (e: Exception) { throw UserError(R.string.err_webview) }
        var step = "chargement"
        try {
            withTimeout(120_000) {
                // la page n'est pas affichée : sans cela, Android peut mettre son moteur en pause
                web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                web.settings.apply { javaScriptEnabled = true; blockNetworkLoads = true; allowContentAccess = false }
                val w = (900 * ctx.resources.displayMetrics.density).toInt()
                web.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY))
                web.layout(0, 0, w, w)
                val loaded = CompletableDeferred<Unit>()
                web.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) { loaded.complete(Unit) }
                    override fun onRenderProcessGone(view: WebView?, d: android.webkit.RenderProcessGoneDetail?): Boolean {
                        loaded.completeExceptionally(UserError(R.string.err_webview)); return true
                    }
                }
                web.loadUrl("file:///android_asset/pdf/page.html")
                loaded.await()
                val q = JSONObject::quote
                step = "mise en page"
                js(web, "rendre(${q(doc.title)},${q(doc.date)},${q(doc.body)},${q(doc.lang)},${q(style.id)},${style.margin}," +
                    q(if (color == 0) "" else "#%06x".format(java.util.Locale.ROOT, color and 0xFFFFFF)) + ")").let { if (it != "true") throw UserError(R.string.err_layout) }
                step = "polices"
                while (js(web, "window.pret===true") != "true") delay(50)
                step = "impression"
                val attrs = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(PrintAttributes.Resolution("pdf", "pdf", 600, 600))
                    // marges fixées par @page dans style.css : ici, un arrondi fait refuser l'impression aux moteurs récents
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
                val done = CompletableDeferred<Unit>()
                PdfPrinter.print(web.createPrintDocumentAdapter("cours"), attrs, out) { ok ->
                    if (ok) done.complete(Unit) else done.completeExceptionally(UserError(R.string.err_layout))
                }
                done.await()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            android.util.Log.w("cmrec", "PDF : délai dépassé pendant l'étape $step")
            throw UserError(R.string.err_layout)
        } finally { web.destroy() }
    }

    private suspend fun js(web: WebView, code: String): String {
        val r = CompletableDeferred<String>()
        web.evaluateJavascript(code) { r.complete(it ?: "null") }
        return r.await()
    }

    /**
     * Vide le dictionnaire Info (auteur, logiciel, dates) et les métadonnées XMP. Les octets sont remplacés
     * par des espaces : les positions notées dans la table du PDF restent justes.
     */
    fun scrub(pdf: ByteArray): ByteArray {
        val b = pdf.copyOf(); val s = String(pdf, Charsets.ISO_8859_1)
        fun blank(from: Int, to: Int) { for (i in from until to) b[i] = 32 }
        for (m in Regex("/(Info|Metadata)\\s+(\\d+)\\s+\\d+\\s+R").findAll(s)) {
            blank(m.range.first, m.range.last + 1)
            val at = Regex("(?:^|[\\r\\n])${m.groupValues[2]}\\s+\\d+\\s+obj\\b").find(s)?.range?.last?.plus(1) ?: continue
            if (m.groupValues[1] == "Info") {
                val open = s.indexOf("<<", at); val close = dictEnd(s, open)
                if (open >= 0 && close > 0) blank(open + 2, close)
            } else {
                val a = s.indexOf("stream", at); val z = s.indexOf("endstream", a)
                if (a >= 0 && z > 0) blank(a + 8, z - 1)
            }
        }
        return b
    }

    /** Fin (position de « >> ») du dictionnaire ouvert en open, en ignorant ce qui est dans les chaînes. */
    private fun dictEnd(s: String, open: Int): Int {
        if (open < 0) return -1
        var i = open + 2; var depth = 1; var par = 0
        while (i < s.length - 1) {
            val c = s[i]
            when {
                c == '\\' -> i++
                c == '(' -> par++
                c == ')' && par > 0 -> par--
                par > 0 -> {}
                c == '<' && s[i + 1] == '<' -> { depth++; i++ }
                c == '>' && s[i + 1] == '>' -> { if (--depth == 0) return i; i++ }
            }
            i++
        }
        return -1
    }

    fun leftovers(pdf: ByteArray): List<String> =
        Regex("/(Producer|Creator|Author|CreationDate|ModDate|Keywords|Subject)\\b|/Info\\s+\\d+|xmpmeta")
            .findAll(String(pdf, Charsets.ISO_8859_1)).map { it.value }.toList()

    /** Lisible, au moins une page, et première page non blanche. */
    fun isValid(f: File): Boolean = runCatching {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                if (r.pageCount < 1) return false
                r.openPage(0).use { p ->
                    val bmp = Bitmap.createBitmap(p.width.coerceIn(100, 600), p.height.coerceIn(100, 850), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val px = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    bmp.recycle()
                    px.any { it != Color.WHITE }
                }
            }
        }
    }.getOrDefault(false)

    /** Version allégée (pages en images JPEG) sous max octets, ou null si c'est impossible. */
    fun shrink(src: File, max: Long, dir: File): File? {
        for ((dpi, q) in listOf(130 to 70, 100 to 60, 80 to 45)) {
            val out = File(dir, "leger-$dpi.pdf").apply { parentFile?.mkdirs() }
            runCatching { rasterize(src, out, dpi, q) }.onFailure { out.delete(); return null }
            if (out.length() <= max && isValid(out)) return out
            out.delete()
        }
        return null
    }

    private fun rasterize(src: File, out: File, dpi: Int, quality: Int) {
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { r ->
                java.io.BufferedOutputStream(out.outputStream()).use { os ->
                    val at = mutableListOf<Long>(); var pos = 0L
                    fun w(b: ByteArray) { os.write(b); pos += b.size }
                    fun w(t: String) = w(t.toByteArray(Charsets.ISO_8859_1))
                    fun obj(body: () -> Unit) { at += pos; w("${at.size} 0 obj\n"); body(); w("\nendobj\n") }
                    val n = r.pageCount
                    w("%PDF-1.4\n")
                    obj { w("<</Type/Catalog/Pages 2 0 R>>") }
                    obj { w("<</Type/Pages/Count $n/Kids[${(0 until n).joinToString(" ") { "${3 + it * 3} 0 R" }}]>>") }
                    for (i in 0 until n) r.openPage(i).use { p ->
                        val bmp = Bitmap.createBitmap(p.width * dpi / 72, p.height * dpi / 72, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val jpg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                        val id = 3 + i * 3; val draw = "q ${p.width} 0 0 ${p.height} 0 0 cm /I Do Q"
                        obj { w("<</Type/Page/Parent 2 0 R/MediaBox[0 0 ${p.width} ${p.height}]/Resources<</XObject<</I ${id + 1} 0 R>>>>/Contents ${id + 2} 0 R>>") }
                        obj { w("<</Type/XObject/Subtype/Image/Width ${bmp.width}/Height ${bmp.height}/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length ${jpg.size}>>stream\n"); w(jpg); w("\nendstream") }
                        obj { w("<</Length ${draw.length}>>stream\n$draw\nendstream") }
                        bmp.recycle()
                    }
                    val x = pos
                    w("xref\n0 ${at.size + 1}\n0000000000 65535 f \n")
                    at.forEach { w("%010d 00000 n \n".format(java.util.Locale.ROOT, it)) }
                    w("trailer\n<</Size ${at.size + 1}/Root 1 0 R>>\nstartxref\n$x\n%%EOF\n")
                }
            }
        }
    }
}
