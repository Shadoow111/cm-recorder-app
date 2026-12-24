package fr.shadoow.cmrec.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import fr.shadoow.cmrec.Courses
import fr.shadoow.cmrec.R
import fr.shadoow.cmrec.Subjects
import fr.shadoow.cmrec.toText
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Rendu des pages, un seul thread (PdfRenderer n'est pas réentrant). */
@OptIn(ExperimentalCoroutinesApi::class)
private class PdfDoc(file: File) {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val cache = LruCache<Int, Bitmap>(4)
    val dispatcher = Dispatchers.IO.limitedParallelism(1)
    val count = renderer.pageCount
    val ratios: List<Float> = (0 until count).map { i ->
        renderer.openPage(i).use { it.width.toFloat() / it.height }
    }

    suspend fun page(i: Int, widthPx: Int): Bitmap = withContext(dispatcher) {
        cache.get(i) ?: renderer.openPage(i).use { p ->
            val w = widthPx.coerceIn(400, 2400)
            val h = (w * p.height.toFloat() / p.width).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            cache.put(i, bmp)
            bmp
        }
    }

    fun close() { runCatching { renderer.close() }; runCatching { fd.close() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(act: MainActivity, id: String) {
    val courses by Courses.all.collectAsStateWithLifecycle()
    val c = courses.firstOrNull { it.id == id }
    if (c == null) { LaunchedEffect(id) { act.pop() }; return }
    var menu by remember { mutableStateOf(false) }
    PdfScreen(act, c.title.ifBlank { c.name.removeSuffix(".pdf") }, c.size, { Courses.fetch(act, c) }) {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.actions)) }
    }
    if (menu) CourseMenu(act, c, Subjects.get(c.subject)) { menu = false }
}

/** Résultat d'un essai du prompt. */
@Composable
fun PreviewScreen(act: MainActivity, path: String) = PdfScreen(act, stringResource(R.string.preview), path, { File(path) }) {}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PdfScreen(act: MainActivity, title: String, tag: Any, load: () -> File, actions: @Composable () -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    val file by produceState<File?>(null, tag) {
        value = try { withContext(Dispatchers.IO) { load() } } catch (e: Exception) { error = e.toText(act); null }
    }
    val broken = stringResource(R.string.err_pdf_broken)
    val doc = remember(file) { file?.let { f -> runCatching { PdfDoc(f) }.getOrElse { error = broken; null } } }
    DisposableEffect(doc) { onDispose { doc?.close() } }
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { act.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            actions = { actions() })
    }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).background(Color(0xFF606060)), contentAlignment = Alignment.Center) {
            when {
                error != null -> Text(error!!, color = Color.White, modifier = Modifier.padding(24.dp))
                doc == null -> CircularProgressIndicator()
                else -> Pages(doc)
            }
        }
    }
}

@Composable
private fun Pages(doc: PdfDoc) {
    var zoom by remember { mutableFloatStateOf(1f) }
    val hScroll = rememberScrollState()
    BoxWithConstraints(
        Modifier.fillMaxSize()
            // zoom à deux doigts ; un doigt fait défiler normalement
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        if (ev.changes.count { it.pressed } >= 2) {
                            zoom = (zoom * ev.calculateZoom()).coerceIn(1f, 4f)
                            ev.changes.forEach { it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            }
    ) {
        val width = maxWidth * zoom
        val px = (constraints.maxWidth * 1.25f).toInt()
        // la largeur de l'écran est lue avant le défilement horizontal, qui la rendrait illimitée
        Box(Modifier.horizontalScroll(hScroll, enabled = zoom > 1.01f)) { LazyColumn(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(doc.count) { i ->
                val bmp by produceState<Bitmap?>(null, i) { value = doc.page(i, px) }
                Box(Modifier.fillMaxWidth().aspectRatio(doc.ratios[i]).background(Color.White)) {
                    bmp?.let {
                        Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillWidth)
                    }
                }
            }
        } }
    }
}
