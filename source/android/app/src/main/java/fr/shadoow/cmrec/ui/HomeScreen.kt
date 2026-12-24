package fr.shadoow.cmrec.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.shadoow.cmrec.*
import fr.shadoow.cmrec.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items

/** Fait avancer l'affichage du chrono. */
@Composable
fun rememberNow(periodMs: Long = 500): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(periodMs) } }
    return now
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(act: MainActivity) {
    val live by RecState.live.collectAsStateWithLifecycle()
    val sessions by Sessions.all.collectAsStateWithLifecycle()
    val subjects by Subjects.all.collectAsStateWithLifecycle()
    val courses by Courses.all.collectAsStateWithLifecycle()
    val update by Update.state.collectAsStateWithLifecycle()
    var archives by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<Subject?>(null) }
    var deleting by remember { mutableStateOf<Subject?>(null) }
    val now = rememberNow()
    val shown = subjects.filter { it.archived == archives }.sortedBy { it.full.lowercase() }
    val noKey = !Providers.ready(act)
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(if (archives) R.string.archives else R.string.app_name)) }, actions = {
            IconButton(onClick = { act.push(Screen.Checks) }) { Icon(Icons.Filled.VerifiedUser, stringResource(R.string.checks)) }
            IconButton(onClick = { act.push(Screen.Settings) }) { Icon(Icons.Filled.Settings, stringResource(R.string.settings)) }
        })
    }) { pad ->
        LazyVerticalGrid(columns = GridCells.Adaptive(160.dp), modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            live?.let { l ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    val s = sessions.firstOrNull { it.sid == l.sid }
                    Card(colors = CardDefaults.cardColors(containerColor = RecRed),
                        modifier = Modifier.fillMaxWidth().clickable { act.push(Screen.Module(l.module)) }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).background(Color.White, CircleShape))
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(if (l.paused) R.string.rec_paused else R.string.rec_running) + " · " +
                                (Subjects.get(l.module)?.label ?: "") + (s?.let { " · " + fmt(it.elapsedNow(now)) } ?: ""),
                                color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        }
                    }
                }
            }
            if (update.phase in UPDATE_SHOWN && live == null) item(span = { GridItemSpan(maxLineSpan) }) { UpdateCard(act, update) }
            if (noKey && subjects.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Card(Modifier.fillMaxWidth().clickable { act.push(Screen.Key) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(stringResource(R.string.no_key_title), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Info(stringResource(R.string.no_key_text))
                    }
                }
            }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(if (archives) R.string.no_archive else R.string.no_subject), style = MaterialTheme.typography.titleLarge)
                }
            }
            items(shown, key = { it.id }) { s ->
                val busy = sessions.count { it.module == s.id && !it.live && it.state != "stored" }
                val n = courses.count { it.subject == s.id }
                Card(Modifier.fillMaxWidth().heightIn(min = 110.dp)
                    .combinedClickable(onLongClick = { menu = s }, onLongClickLabel = stringResource(R.string.edit)) { act.push(Screen.Module(s.id)) }) {
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        Box(Modifier.width(6.dp).fillMaxHeight().heightIn(min = 110.dp).background(if (s.color != 0) Color(s.color) else Color.Transparent))
                        Column(Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(s.label, fontSize = if (s.code.isBlank()) 19.sp else 24.sp, fontWeight = FontWeight.Bold)
                                if (live?.module == s.id) { Spacer(Modifier.width(8.dp)); Box(Modifier.size(12.dp).background(RecRed, CircleShape)) }
                            }
                            if (s.code.isNotBlank() && s.code != s.name) Text(s.name, style = MaterialTheme.typography.bodyMedium)
                            if (n > 0) Text(pluralStringResource(R.plurals.courses, n, n), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (busy > 0) Text(stringResource(R.string.in_prep, busy), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            if (!archives) item(span = { GridItemSpan(maxLineSpan) }) {
                BigButton(stringResource(R.string.add_subject), Icons.Filled.Add) { act.push(Screen.Edit(null)) }
            }
            if (archives || subjects.any { it.archived }) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { archives = !archives }) { Text(stringResource(if (archives) R.string.see_active else R.string.see_archives)) }
            }
        }
    }
    menu?.let { s ->
        AlertDialog(onDismissRequest = { menu = null }, title = { Text(s.full) }, text = {
            Column {
                Action(Icons.Filled.Edit, stringResource(R.string.edit)) { menu = null; act.push(Screen.Edit(s.id)) }
                Action(Icons.Filled.Archive, stringResource(if (s.archived) R.string.unarchive else R.string.archive)) {
                    menu = null; Subjects.save(act, s.copy(archived = !s.archived))
                }
                Action(Icons.Filled.Delete, stringResource(R.string.delete), danger = true) { menu = null; deleting = s }
            }
        }, confirmButton = { TextButton(onClick = { menu = null }) { Text(stringResource(R.string.cancel)) } })
    }
    deleting?.let { DeleteSubject(act, it) { deleting = null } }
}

/** Une mise à jour existe. Une simple recherche ou un échec sans version connue ne s'affiche pas sur l'accueil. */
val UPDATE_SHOWN = setOf(Update.Phase.FOUND, Update.Phase.LOADING, Update.Phase.READY)

@Composable
fun UpdateCard(act: MainActivity, u: Update.State) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.update_title, u.name), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        // la liste des nouveautés n'est écrite qu'en français
        if (stringResource(R.string.lang) == "fr") u.news.forEach { Info("• $it") }
        when (u.phase) {
            Update.Phase.LOADING -> { Info(stringResource(R.string.update_loading)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            Update.Phase.READY -> BigButton(stringResource(R.string.update_install), Icons.Filled.SystemUpdate) { Update.install(act) }
            else -> BigButton(stringResource(R.string.update_download, "%.1f".format(u.size / 1e6)), Icons.Filled.Download) { Update.check(act, true) }
        }
    }
}

@Composable
fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
    val c = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = c); Spacer(Modifier.width(14.dp)); Text(text, color = c, fontSize = 16.sp)
    }
}

/** Suppression d'une matière : s'il y a des PDF, on demande quoi en faire avant. */
@Composable
private fun DeleteSubject(act: MainActivity, s: Subject, onClose: () -> Unit) {
    val list = remember(s.id) { Courses.of(s.id) }
    val pending = remember(s.id) { Sessions.all.value.any { it.module == s.id && it.state != "stored" } }
    val others = remember(s.id) { Subjects.all.value.filter { it.id != s.id && !it.archived }.sortedBy { it.full.lowercase() } }
    var target by remember { mutableStateOf<String?>(null) }   // matière d'accueil, ou "" pour supprimer
    if (pending) { Message(stringResource(R.string.del_subject_busy, s.label), onClose); return }
    if (list.isEmpty()) {
        Confirm(stringResource(R.string.del_subject_title, s.label), stringResource(R.string.del_subject_empty),
            stringResource(R.string.delete), danger = true, onDismiss = onClose) { Subjects.remove(act, s.id) }
        return
    }
    val onlyHere = list.count { !Courses.safeWithoutLocal(it) }
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.del_subject_title, s.label)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(pluralStringResource(R.plurals.del_subject_pdfs, list.size, list.size))
            others.forEach { o -> Choice(target == o.id, stringResource(R.string.move_to, o.full)) { target = o.id } }
            Choice(target == "", stringResource(R.string.del_pdfs),
                if (onlyHere > 0) pluralStringResource(R.plurals.del_only_copy, onlyHere, onlyHere) else stringResource(R.string.del_pdfs_remote)) { target = "" }
        }
    }, confirmButton = {
        TextButton(enabled = target != null, onClick = {
            val t = target!!
            list.forEach { if (t.isEmpty()) Courses.forget(act, it.id) else Courses.move(act, it.id, t) }
            Subjects.remove(act, s.id); onClose()
        }) { Text(stringResource(R.string.delete_subject), color = MaterialTheme.colorScheme.error) }
    }, dismissButton = {
        Row {
            TextButton(onClick = { Subjects.save(act, s.copy(archived = true)); onClose() }) { Text(stringResource(R.string.archive_instead)) }
            TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
        }
    })
}
