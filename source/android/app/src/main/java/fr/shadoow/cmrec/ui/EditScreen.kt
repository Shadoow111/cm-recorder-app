package fr.shadoow.cmrec.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

private val COLORS = listOf(0, 0xFFE57373, 0xFFFFB74D, 0xFFFFF176, 0xFF81C784, 0xFF4DD0E1, 0xFF64B5F6, 0xFFBA68C8, 0xFFF06292).map { it.toInt() }

/** Création ou modification d'une matière. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditScreen(act: MainActivity, id: String?) {
    val old = remember { id?.let { Subjects.get(it) } }
    // rememberSaveable : la saisie reste quand on part relier un compte puis qu'on revient
    var name by rememberSaveable { mutableStateOf(old?.name ?: "") }
    var code by rememberSaveable { mutableStateOf(old?.code ?: "") }
    var color by rememberSaveable { mutableIntStateOf(old?.color ?: 0) }
    var style by rememberSaveable { mutableStateOf(Styles.get(old?.style ?: "").id) }
    var pageId by rememberSaveable { mutableStateOf(old?.notionPage ?: "") }
    var pageTitle by rememberSaveable { mutableStateOf(old?.notionTitle ?: "") }
    val page = NotionPage(pageId, pageTitle)
    fun link(p: NotionPage) { pageId = p.id; pageTitle = p.title }
    var storage by rememberSaveable { mutableStateOf(old?.storage ?: "") }
    var extra by rememberSaveable { mutableStateOf(old?.extra ?: "") }
    var picking by remember { mutableStateOf(false) }
    val general = Prefs(act).storage
    val clash = Subjects.clash(name, code, id)
    val ok = name.isNotBlank() && clash == Subjects.Clash.NONE

    Page(act, stringResource(if (old == null) R.string.add_subject else R.string.edit_subject)) {
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(stringResource(R.string.subject_name)) }, singleLine = true,
            isError = clash == Subjects.Clash.NAME && name.isNotBlank(),
            supportingText = { if (clash == Subjects.Clash.NAME && name.isNotBlank()) Text(stringResource(R.string.dup_name)) },
            modifier = Modifier.fillMaxWidth())
        OutlinedTextField(code, { code = it.take(20) }, label = { Text(stringResource(R.string.subject_code)) }, singleLine = true,
            isError = clash == Subjects.Clash.CODE,
            supportingText = { if (clash == Subjects.Clash.CODE) Text(stringResource(R.string.dup_code)) },
            modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.subject_color))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            COLORS.forEach { c ->
                Box(Modifier.size(44.dp).background(if (c == 0) MaterialTheme.colorScheme.surfaceVariant else Color(c), CircleShape)
                    .border(if (c == color) 3.dp else 0.dp, if (c == color) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                    .clickable { color = c }, contentAlignment = Alignment.Center) {
                    if (c == 0) Icon(Icons.Filled.Block, stringResource(R.string.no_color))
                }
            }
        }

        Text(stringResource(R.string.style_title))
        StyleChoice(act, style, color, name) { style = it }

        Heading(stringResource(R.string.notion_page))
        if (page.id.isBlank()) Info(stringResource(R.string.notion_page_none)) else Text(page.title.ifBlank { page.id }, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { if (Secrets.has(act, Secrets.NOTION)) picking = true else act.push(Screen.NotionAccount) }) {
                Text(stringResource(if (!Secrets.has(act, Secrets.NOTION)) R.string.notion_link_first else if (page.id.isBlank()) R.string.notion_choose else R.string.notion_change))
            }
            if (page.id.isNotBlank()) TextButton(onClick = { link(NotionPage("", "")) }) { Text(stringResource(R.string.remove)) }
        }

        Heading(stringResource(R.string.storage))
        StorageChoice(act, storage, onChange = { storage = it }, general = general)
        if (Storage.NOTION in Storage.parse(storage.ifBlank { general }) && page.id.isBlank())
            Text(stringResource(R.string.storage_needs_page), color = MaterialTheme.colorScheme.error)

        Heading(stringResource(R.string.extra))
        OutlinedTextField(extra, { extra = it }, modifier = Modifier.fillMaxWidth(), minLines = 3,
            placeholder = { Text(stringResource(R.string.extra_hint)) })

        BigButton(stringResource(R.string.save), enabled = ok) {
            val base = old?.let { Subjects.get(it.id) } ?: Subjects.create(act, name, code, color)
            Subjects.save(act, base.copy(name = name.trim(), code = code.trim(), color = color, notionPage = page.id, notionTitle = page.title,
                style = style, storage = storage, extra = extra.trim()))
            // les envois restés en échec faute de page repartent
            if (page.id.isNotBlank() && page.id != old?.notionPage)
                Courses.of(base.id).filter { it.notion.state == Send.FAILED }.forEach { Sends.ask(act, it.id, Dest.NOTION) }
            act.pop()
        }
    }
    if (picking) NotionPicker(act, onClose = { picking = false }) { link(it); picking = false }
}

fun placeName(p: String) = when (p) {
    Storage.SERVER -> R.string.dest_server; Storage.NOTION -> R.string.dest_notion; Storage.DISCORD -> R.string.dest_discord; else -> R.string.st_phone
}

/** Une ou plusieurs destinations. general non nul : choix d'une matière, qui peut suivre le réglage général. */
@Composable
fun StorageChoice(act: MainActivity, value: String, onChange: (String) -> Unit, general: String? = null) = Column {
    if (general != null) Tick(stringResource(R.string.st_general), value.isBlank(),
        Storage.parse(general).map { stringResource(placeName(it)) }.joinToString(", ")) { onChange(if (it) "" else general) }
    if (value.isBlank()) return@Column
    val on = Storage.parse(value)
    Storage.all.forEach { p ->
        val (detail, link) = when (p) {
            Storage.SERVER -> R.string.st_server_d to Screen.Server.takeIf { Prefs(act).server.isBlank() || !Secrets.has(act, Secrets.SERVER) }
            Storage.NOTION -> R.string.st_notion_d to Screen.NotionAccount.takeIf { !Secrets.has(act, Secrets.NOTION) }
            Storage.DISCORD -> R.string.st_discord_d to Screen.DiscordAccount.takeIf { Prefs(act).discordUser.isBlank() }
            else -> R.string.st_phone_d to null
        }
        val name = stringResource(placeName(p))
        // il reste toujours au moins une case cochée
        Tick(name, p in on, stringResource(detail), enabled = on != setOf(p)) { onChange(Storage.join(if (it) on + p else on - p)) }
        if (p in on && link != null) WideButton(stringResource(R.string.st_link, name)) { act.push(link) }
    }
    if (Storage.PHONE !in on) Info(stringResource(if (on == setOf(Storage.DISCORD)) R.string.st_discord_only else R.string.st_phone_off))
}

/** Présentation du PDF : vignettes à faire défiler, et exemple réel avec la couleur choisie. */
@Composable
private fun StyleChoice(act: MainActivity, value: String, color: Int, subject: String, onChange: (String) -> Unit) {
    val job = rememberJob(act); val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Styles.all.forEach { s ->
            val on = s.id == value
            Column(Modifier.width(112.dp).selectable(on, role = androidx.compose.ui.semantics.Role.RadioButton) { onChange(s.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(s.thumb), null, Modifier.fillMaxWidth().aspectRatio(0.707f)
                    .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant))
                Text(stringResource(s.label), fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
    Info(stringResource(Styles.get(value).detail) + " " + stringResource(R.string.style_next))
    WideButton(stringResource(R.string.style_preview), enabled = !job.busy) {
        job.busy = true; job.message = null
        scope.launch {
            try {
                val out = java.io.File(act.cacheDir, "pdf/style.pdf")
                val today = java.time.LocalDate.now().toString(); val lang = Lang.shown(act)
                val md = act.assets.open("prompt/exemple-${if (lang == "fr") "fr" else "en"}.md").use { it.readBytes().decodeToString() }
                PdfTools.make(act, Markdown.parse(md, subject, today, lang), out, value, color)
                job.failed = false; act.push(Screen.Preview(out.path))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { job.failed = true; job.message = e.toText(act) }
            finally { job.busy = false }
        }
    }
    JobStatus(job)
}

/** Recherche parmi les pages autorisées, ou lien collé. Le titre est affiché avant de valider. */
@Composable
private fun NotionPicker(act: MainActivity, onClose: () -> Unit, onPick: (NotionPage) -> Unit) {
    var q by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<NotionPage>?>(null) }
    var found by remember { mutableStateOf<NotionPage?>(null) }
    val job = rememberJob(act)
    val ctx = act
    fun go() {
        found = null
        job.run {
            val id = Notion.parseId(q)
            if (id != null) found = Notion(ctx).page(id) else list = Notion(ctx).search(q.trim())
            null
        }
    }
    LaunchedEffect(Unit) { go() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Heading(stringResource(R.string.notion_choose))
                OutlinedTextField(q, { q = it }, label = { Text(stringResource(R.string.notion_search)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { go() }, enabled = !job.busy) { Text(stringResource(R.string.search)) }
                    TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) }
                }
                JobStatus(job)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    val f = found
                    if (f != null) {
                        Info(stringResource(R.string.notion_found))
                        Text(f.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 8.dp))
                        BigButton(stringResource(R.string.notion_use)) { onPick(f) }
                    } else {
                        list?.forEach { p -> Action(Icons.Filled.Description, p.title) { q = p.id; go() } }
                        if (list?.isEmpty() == true || job.failed) { Info(stringResource(R.string.notion_empty)); Steps(R.string.notion_share_steps) }
                    }
                }
            }
        }
    }
}
