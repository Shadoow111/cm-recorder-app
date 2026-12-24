package android.print

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * Écrit un document imprimable directement dans un fichier PDF, sans passer par la fenêtre d'impression.
 * Placé dans le paquet android.print car les constructeurs des deux rappels n'y sont visibles que là.
 */
object PdfPrinter {
    fun print(adapter: PrintDocumentAdapter, attrs: PrintAttributes, out: File, done: (Boolean) -> Unit) {
        val stop = CancellationSignal()
        adapter.onStart()
        adapter.onLayout(null, attrs, stop, object : PrintDocumentAdapter.LayoutResultCallback() {
            override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) {
                val fd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_WRITE or
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
                fun end(ok: Boolean) { runCatching { fd.close() }; adapter.onFinish(); done(ok) }
                adapter.onWrite(arrayOf(PageRange.ALL_PAGES), fd, stop, object : PrintDocumentAdapter.WriteResultCallback() {
                    override fun onWriteFinished(pages: Array<out PageRange>?) = end(!pages.isNullOrEmpty())
                    override fun onWriteFailed(error: CharSequence?) = end(false)
                    override fun onWriteCancelled() = end(false)
                })
            }
            override fun onLayoutFailed(error: CharSequence?) = done(false)
            override fun onLayoutCancelled() = done(false)
        }, Bundle())
    }
}
