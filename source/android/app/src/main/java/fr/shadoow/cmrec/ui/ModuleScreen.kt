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
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.filled.ArrowBack

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleScreen(act: MainActivity, id: String) {
    val subjects by Subjects.all.collectAsStateWithLifecycle()
    val subject = subjects.firstOrNull { it.id == id }
    if (subject == null) { LaunchedEffect(id) { act.pop() }; return }
    val live by RecState.live.collectAsStateWithLifecycle()
    val sessions by Sessions.all.collectAsStateWithLifecycle()
    val courses by Courses.all.collectAsStateWithLifecycle()
    val mine = courses.filter { it.subject == id }
    var menu by remember { mutableStateOf<String?>(null) }

    Scaffold(topBar = {
        TopAppBar(
            title = {
                Column {
                    Text(subject.label, fontWeight = FontWeight.Bold, maxLines = 1)
                    if (subject.code.isNotBlank() && subject.code != subject.name) Text(subject.name, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            },
            navigationIcon = { IconButton(onClick = { act.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            actions = { IconButton(onClick = { act.push(Screen.Edit(id)) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit)) } },
        )
    }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp)) {
            item { Spacer(Modifier.height(8.dp)); RecordPanel(act, id, live, sessions) }
            val proc = sessions.filter { it.module == id && !it.live && it.state != "stored" }
            if (proc.isNotEmpty()) {
                item { Heading(stringResource(R.string.processing)) }
                items(proc, key = { "s" + it.sid }) { s -> ProcessingCard(act, s) }
            }
            item { Heading(stringResource(R.string.courses_title)) }
            if (mine.isEmpty()) item { Info(stringResource(R.string.no_course)) }
            items(mine, key = { "c" + it.id }) { c -> CourseRow(act, c) { menu = c.id }; HorizontalDivider() }
            item { Spacer(Modifier.height(32.dp)) }
        }
    }
    menu?.let { m -> mine.firstOrNull { it.id == m }?.let { CourseMenu(act, it, subject) { menu = null } } }
}

/** Où se trouve le PDF, en clair. */
@Composable
fun placeText(act: MainActivity, c: Course): String {
    val l = buildList {
        if (Courses.local(act, c).exists()) add(stringResource(R.string.place_phone))
        if (c.server.sent) add(stringResource(R.string.place_server))
        if (c.notion.sent) add(stringResource(R.string.place_notion))
    }
    return if (l.isEmpty()) stringResource(R.string.place_none) else stringResource(R.string.place, l.joinToString(", "))
}

@Composable
private fun CourseRow(act: MainActivity, c: Course, onMenu: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { act.push(Screen.Viewer(c.id)) }.padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.course_of, showDate(c.date, stringResource(R.string.lang))), fontWeight = FontWeight.SemiBold)
                Text(c.title.ifBlank { c.name }, style = MaterialTheme.typography.bodyMedium)
                Text(placeText(act, c), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onMenu, modifier = Modifier.size(52.dp)) { Icon(Icons.Filled.MoreVert, stringResource(R.string.actions)) }
        }
        Dest.entries.forEach { d -> SendLine(act, c, d) }
        if (c.redo == "running" || c.redo == "waiting") Text(stringResource(R.string.redo_running) + (c.redoError?.let { " ($it)" } ?: ""),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 36.dp))
        if (c.redo == "failed") Text(stringResource(R.string.redo_failed, c.redoError ?: ""), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 36.dp))
    }
}

/** État d'un envoi : envoyé, en attente, ou échec avec Réessayer. */
@Composable
private fun SendLine(act: MainActivity, c: Course, d: Dest) {
    val s = c.send(d)
    if (s.state == Send.NONE) return
    val name = stringResource(destName(d))
    Row(Modifier.fillMaxWidth().padding(start = 36.dp), verticalAlignment = Alignment.CenterVertically) {
        val (icon, color) = when (s.state) {
            Send.SENT -> Icons.Filled.CheckCircle to Color(0xFF66BB6A)
            Send.FAILED -> Icons.Filled.Error to MaterialTheme.colorScheme.error
            else -> Icons.Filled.Schedule to MaterialTheme.colorScheme.primary
        }
        Icon(icon, null, Modifier.size(16.dp), tint = color); Spacer(Modifier.width(6.dp))
        Text(when (s.state) {
            Send.SENT -> stringResource(R.string.send_sent, name)
            Send.FAILED -> stringResource(R.string.send_failed, name, s.error ?: "")
            Send.SENDING -> stringResource(R.string.send_sending, name)
            else -> stringResource(R.string.send_waiting, name) + (s.error?.let { " ($it)" } ?: "")
        }, Modifier.weight(1f).padding(vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = color)
        if (s.state == Send.FAILED) TextButton(onClick = { Sends.ask(act, c.id, d) }) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
fun CourseMenu(act: MainActivity, c: Course, subject: Subject?, onClose: () -> Unit) {
    val job = rememberJob(act)
    var deleting by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        if (uri != null) job.run {
            val f = Courses.fetch(act, c)
            (act.contentResolver.openOutputStream(uri, "wt") ?: throw UserError(R.string.err_storage)).use { o -> f.inputStream().use { it.copyTo(o) } }
            act.getString(R.string.exported)
        }
    }
    if (deleting) { DeleteCourse(act, c, onClose); return }
    val here = Courses.local(act, c).exists()
    AlertDialog(onDismissRequest = onClose, title = { Text(c.title.ifBlank { c.name }) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(placeText(act, c), style = MaterialTheme.typography.bodySmall)
            JobStatus(job)
            Action(Icons.Filled.Visibility, stringResource(R.string.open)) { onClose(); act.push(Screen.Viewer(c.id)) }
            Action(Icons.Filled.Share, stringResource(R.string.share)) { job.run { Courses.share(act, Courses.fetch(act, c)); null } }
            Action(Icons.Filled.SaveAlt, stringResource(R.string.export)) { export.launch(c.name) }
            Dest.entries.forEach { d ->
                val s = c.send(d)
                if (!s.busy && !(s.sent && d == Dest.SERVER)) Action(when (d) { Dest.SERVER -> Icons.Filled.Dns; Dest.NOTION -> Icons.Filled.Description; else -> Icons.Filled.Forum },
                    if (s.sent) stringResource(R.string.resend_to, stringResource(destName(d))) else stringResource(R.string.send_to, stringResource(destName(d)))) {
                    // rien n'est relié : on ouvre l'écran qui permet de le faire
                    val need = when (d) {
                        Dest.SERVER -> if (Prefs(act).server.isBlank() || !Secrets.has(act, Secrets.SERVER)) Screen.Server else null
                        Dest.NOTION -> if (!Secrets.has(act, Secrets.NOTION)) Screen.NotionAccount
                            else if (subject?.notionPage.isNullOrBlank()) subject?.let { Screen.Edit(it.id) } else null
                        Dest.DISCORD -> if (Prefs(act).discordUser.isBlank()) Screen.DiscordAccount else null
                    }
                    onClose()
                    if (need != null) act.push(need) else Sends.ask(act, c.id, d)
                }
            }
            if (!here) Action(Icons.Filled.Download, stringResource(R.string.keep_here)) {
                job.run { val f = Courses.fetch(act, c); val l = Courses.local(act, c)
                    if (f != l) { l.parentFile?.mkdirs(); f.copyTo(l, overwrite = true) }
                    Courses.update(act, c.id) { it.copy(kept = true) }; null }
            }
            if (here && Courses.safeWithoutLocal(c)) Action(Icons.Filled.PhoneAndroid, stringResource(R.string.free_here)) {
                Courses.local(act, c).delete(); Courses.update(act, c.id) { it.copy(kept = false) }; onClose()
            }
            if (Courses.transcript(act, c.id).exists() && c.redo != "running" && c.redo != "waiting")
                Action(Icons.Filled.Refresh, stringResource(R.string.redo)) { onClose(); Processing.askRedo(act, c.id) }
            Action(Icons.Filled.Delete, stringResource(R.string.delete), danger = true) { deleting = true }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } })
}

/** Choix des copies à supprimer. La suppression de la dernière est annoncée clairement. */
@Composable
private fun DeleteCourse(act: MainActivity, c: Course, onClose: () -> Unit) {
    val here = Courses.local(act, c).exists()
    var phone by remember { mutableStateOf(here) }
    var server by remember { mutableStateOf(c.server.sent) }
    var notion by remember { mutableStateOf(c.notion.sent) }
    val job = rememberJob(act)
    val left = (here && !phone) || (c.server.sent && !server) || (c.notion.sent && !notion)
    AlertDialog(onDismissRequest = { if (!job.busy) onClose() }, title = { Text(stringResource(R.string.del_course)) }, text = {
        Column {
            if (here) Tick(stringResource(R.string.st_phone), phone) { phone = it }
            if (c.server.sent) Tick(stringResource(R.string.dest_server), server) { server = it }
            if (c.notion.sent) Tick(stringResource(R.string.dest_notion), notion) { notion = it }
            Text(stringResource(if (left) R.string.del_some else R.string.del_all), color = if (left) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            if (c.discord.sent) Info(stringResource(R.string.del_discord))
            JobStatus(job)
        }
    }, confirmButton = {
        TextButton(enabled = !job.busy && (!left || phone || server || notion), onClick = {
            job.run(done = onClose) {
                // copies distantes d'abord : si l'une est injoignable, rien n'est perdu sur le téléphone
                if (server) Sends.delete(act, c.id, Dest.SERVER)
                if (notion) Sends.delete(act, c.id, Dest.NOTION)
                if (!left) Courses.forget(act, c.id)
                else if (phone) { Courses.local(act, c).delete(); Courses.update(act, c.id) { it.copy(kept = false) } }
                null
            }
        }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
    }, dismissButton = { TextButton(enabled = !job.busy, onClick = onClose) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun ProcessingCard(act: MainActivity, s: Session) {
    var abandon by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.course_of, showDate(s.date, stringResource(R.string.lang))) + " · " + fmt(s.elapsedMs), fontWeight = FontWeight.Bold)
            val bad = s.state == "failed" || s.state == "needs_key"
            Text(when (s.state) {
                "failed" -> stringResource(R.string.st_failed)
                "needs_key" -> stringResource(R.string.st_needs_key)
                "waiting" -> if (s.resumeAt > 0) stringResource(R.string.st_quota, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                    .format(java.util.Date(s.resumeAt))) else stringResource(R.string.st_waiting)
                "processing" -> when (s.step) {
                    "transcribe" -> stringResource(R.string.step_transcribe_n, s.done + 1, s.total)
                    "write" -> stringResource(R.string.step_write)
                    else -> stringResource(R.string.step_pdf)
                }
                else -> stringResource(R.string.st_queued)
            }, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (s.state == "processing") {
                val total = (s.total + 2).coerceAtLeast(3)
                LinearProgressIndicator(progress = { (s.done + when (s.step) { "pdf" -> 1; else -> 0 }).toFloat() / total },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
            s.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Info(stringResource(R.string.audio_kept))
            Row {
                if (s.state == "needs_key") TextButton(onClick = { act.push(Screen.Key) }) { Text(stringResource(R.string.add_key)) }
                if (s.state in setOf("failed", "waiting", "needs_key")) TextButton(onClick = { Processing.retry(act, s.sid) }) { Text(stringResource(R.string.retry)) }
                TextButton(onClick = { abandon = true }) { Text(stringResource(R.string.abandon), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (abandon) Confirm(stringResource(R.string.abandon_title), stringResource(R.string.abandon_text), stringResource(R.string.abandon), danger = true,
        onDismiss = { abandon = false }) { Processing.abandon(act, s.sid) }
}

@Composable
private fun RecordPanel(act: MainActivity, id: String, live: Live?, sessions: List<Session>) {
    var confirmStop by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[android.Manifest.permission.RECORD_AUDIO] == true) RecordingService.start(act, module = id)
    }
    when {
        live == null -> Column {
            Button(
                onClick = {
                    if (hasMic(act)) RecordingService.start(act, module = id) else perm.launch(permissionsNeeded())
                },
                colors = ButtonDefaults.buttonColors(containerColor = RecRed, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth().height(110.dp),
            ) {
                Icon(Icons.Filled.Mic, null, Modifier.size(40.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.start), fontSize = 28.sp, fontWeight = FontWeight.Bold)
            }
        }
        live.module != id -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.rec_elsewhere, Subjects.get(live.module)?.label ?: ""))
                TextButton(onClick = { act.push(Screen.Module(live.module)) }) { Text(stringResource(R.string.go_there)) }
            }
        }
        else -> {
            val s = sessions.firstOrNull { it.sid == live.sid }
            val now = rememberNow(250)
            val level by RecState.level.collectAsStateWithLifecycle()
            Card(colors = CardDefaults.cardColors(
                containerColor = if (live.paused) MaterialTheme.colorScheme.surfaceVariant else RecRed.copy(alpha = 0.15f)),
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when {
                            live.paused && live.autoReason != null -> stringResource(R.string.rec_paused_auto, live.autoReason)
                            live.paused -> stringResource(R.string.rec_paused)
                            else -> stringResource(R.string.rec_running)
                        },
                        fontWeight = FontWeight.Bold,
                        color = if (live.paused) MaterialTheme.colorScheme.onSurfaceVariant else RecRed,
                    )
                    Text(fmt(s?.elapsedNow(now) ?: 0), fontSize = 56.sp, fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold)
                    LinearProgressIndicator(progress = { if (live.paused) 0f else level },
                        modifier = Modifier.fillMaxWidth().height(10.dp), color = RecRed)
                    Spacer(Modifier.height(8.dp))
                    s?.events?.takeLast(3)?.forEach {
                        Text(it, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = { RecordingService.send(act, if (live.paused) RecordingService.ACTION_RESUME else RecordingService.ACTION_PAUSE) },
                    modifier = Modifier.weight(1f).height(80.dp),
                ) {
                    Icon(if (live.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, null, Modifier.size(32.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (live.paused) stringResource(R.string.resume) else stringResource(R.string.pause), fontSize = 20.sp)
                }
                Button(
                    onClick = { confirmStop = true },
                    colors = ButtonDefaults.buttonColors(containerColor = RecRed, contentColor = Color.White),
                    modifier = Modifier.weight(1f).height(80.dp),
                ) {
                    Icon(Icons.Filled.Stop, null, Modifier.size(32.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.stop), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    if (confirmStop) AlertDialog(
        onDismissRequest = { confirmStop = false },
        title = { Text(stringResource(R.string.stop_title)) },
        text = { Text(stringResource(if (Providers.ready(act)) R.string.stop_text else R.string.stop_text_nokey)) },
        confirmButton = {
            TextButton(onClick = { confirmStop = false; RecordingService.send(act, RecordingService.ACTION_STOP) }) {
                Text(stringResource(R.string.stop), color = RecRed, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = { TextButton(onClick = { confirmStop = false }) { Text(stringResource(R.string.stop_continue)) } },
    )
}

