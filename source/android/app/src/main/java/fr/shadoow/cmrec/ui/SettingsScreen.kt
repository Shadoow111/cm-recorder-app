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
import androidx.compose.runtime.saveable.rememberSaveable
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

@Composable
fun SettingsScreen(act: MainActivity) {
    val prefs = remember { Prefs(act) }
    var storage by remember { mutableStateOf(prefs.storage) }
    var keep by remember { mutableIntStateOf(prefs.keepDays) }
    var theme by remember { mutableStateOf(prefs.theme) }
    val on = stringResource(R.string.set_on); val off = stringResource(R.string.set_off)
    fun state(b: Boolean) = if (b) on else off
    Page(act, stringResource(R.string.settings)) {
        Link(Icons.Filled.Key, stringResource(R.string.key_title), state(Providers.ready(act))) { act.push(Screen.Key) }
        Link(Icons.Filled.EditNote, stringResource(R.string.prompt_title),
            stringResource(if (remember { Prompts.isOriginal(act) }) R.string.prompt_is_original else R.string.prompt_is_mine)) { act.push(Screen.Prompt) }
        Link(Icons.Filled.Dns, stringResource(R.string.server_title), state(prefs.server.isNotBlank() && Secrets.has(act, Secrets.SERVER))) { act.push(Screen.Server) }
        Link(Icons.Filled.Description, stringResource(R.string.dest_notion), state(Secrets.has(act, Secrets.NOTION))) { act.push(Screen.NotionAccount) }
        Link(Icons.Filled.Forum, stringResource(R.string.dest_discord), state(prefs.discordUser.isNotBlank())) { act.push(Screen.DiscordAccount) }

        Heading(stringResource(R.string.storage_default))
        StorageChoice(act, storage, onChange = { storage = it; prefs.storage = it })

        Heading(stringResource(R.string.keep_title))
        Info(stringResource(R.string.keep_text))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0, 7, 30).forEach { d ->
                FilterChip(keep == d, { keep = d; prefs.keepDays = d }, { Text(if (d == 0) stringResource(R.string.keep_none) else stringResource(R.string.keep_days, d)) })
            }
        }

        Heading(stringResource(R.string.theme))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("dark" to R.string.theme_dark, "light" to R.string.theme_light, "system" to R.string.theme_system).forEach { (k, label) ->
                FilterChip(selected = theme == k, onClick = { theme = k; act.setTheme(k) }, label = { Text(stringResource(label)) })
            }
        }
        LangChoice(act)
        Heading(stringResource(R.string.about))
        Info(stringResource(R.string.about_text, BuildConfig.VERSION_NAME))
        val update by Update.state.collectAsStateWithLifecycle(); val live by RecState.live.collectAsStateWithLifecycle()
        if (update.phase in UPDATE_SHOWN) { if (live == null) UpdateCard(act, update) } else {
            WideButton(stringResource(R.string.update_check), update.phase != Update.Phase.SEARCH) { Update.check(act, false) }
            if (update.phase == Update.Phase.CURRENT) Info(stringResource(R.string.update_none))
            if (update.phase == Update.Phase.FAILED) Info(stringResource(R.string.update_failed))
        }
    }
}

/** Langue de l'appli, chaque langue écrite dans la sienne. */
@Composable
fun LangChoice(act: MainActivity) {
    var open by remember { mutableStateOf(false) }
    val now = Lang.chosen(act)
    Link(Icons.Filled.Language, stringResource(R.string.language), Lang.all.firstOrNull { it.first == now }?.second ?: stringResource(R.string.theme_system)) { open = true }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.language)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            (listOf("" to stringResource(R.string.theme_system)) + Lang.all).forEach { (tag, label) -> Choice(tag == now, label) { open = false; act.setLang(tag) } }
        }
    }, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.close)) } })
}

@Composable
private fun Link(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, state: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(16.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(14.dp))
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text(state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- clé API ------------------------------------------------------------------------------

@Composable
fun KeyScreen(act: MainActivity) = Page(act, stringResource(R.string.key_title)) { KeyForm(act) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeyForm(act: MainActivity) {
    var pid by rememberSaveable { mutableStateOf(chip(Providers.of(act, Role.WRITE)).id) }
    var rev by remember { mutableIntStateOf(0) }         // relit les accès et les choix après chaque changement
    val login by Login.state.collectAsStateWithLifecycle()
    Info(stringResource(R.string.key_intro)); Info(stringResource(R.string.key_plan))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Providers.shown.forEach { p ->
            val has = remember(rev, login) { under(p).any { Providers.hasKey(act, it) } }
            FilterChip(pid == p.id, { pid = p.id }, { Text(p.brand) }, leadingIcon = if (has) ({ Icon(Icons.Filled.Check, stringResource(R.string.set_on)) }) else null)
        }
    }
    key(pid) {
        val l = under(Providers.get(pid))
        l.forEach { p ->
            if (p is AccountProvider) AccountForm(act, p) { rev++ }
            else { if (l.size > 1) Heading(stringResource(R.string.login_or_key)); ProviderForm(act, p, title = l.size == 1) { rev++ } }
        }
    }

    // qui écoute, qui rédige : à choisir seulement entre les services reliés
    key(rev, login) {
        if (Providers.all.any { Providers.hasKey(act, it) }) Role.entries.forEach { r ->
            Heading(stringResource(if (r == Role.LISTEN) R.string.role_listen else R.string.role_write))
            val now = Providers.of(act, r); val l = Providers.all.filter { r in it.roles && Providers.hasKey(act, it) }
            if (l.isEmpty()) Info(stringResource(R.string.role_no_key))
            l.forEach { p ->
                Choice(p == now, p.brand, if (p == ChatGpt) stringResource(R.string.via_account) else if (p == OpenAi) stringResource(R.string.via_key) else null) {
                    Providers.choose(act, r, p); rev++; Processing.resync(act, RecState.live.value?.sid)
                }
            }
        }
        Privacy(act, under(Providers.get(pid)))
    }
}

/** Services réunis sous un même bouton : ChatGPT s'utilise avec un compte ou avec une clé. */
private fun under(p: AiProvider) = if (p == OpenAi) listOf(ChatGpt, OpenAi) else listOf(p)
private fun chip(p: AiProvider) = if (p == ChatGpt) OpenAi else p

/** Ce qui part du téléphone, et vers qui : le texte suit les services choisis et celui qu'on regarde. */
@Composable
private fun Privacy(act: MainActivity, seen: List<AiProvider>) {
    val ready = Providers.ready(act); val ear = Providers.of(act, Role.LISTEN); val pen = Providers.of(act, Role.WRITE)
    Card { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.privacy_title), fontWeight = FontWeight.Bold)
        Text(when {
            !ready -> stringResource(R.string.privacy_none)
            ear.name == pen.name -> stringResource(R.string.privacy_same, ear.name)
            else -> stringResource(R.string.privacy_two, ear.name, pen.name)
        })
        ((if (ready) listOf(ear, pen) else emptyList()) + seen).distinct().forEach { Text(stringResource(it.data)) }
        Text(stringResource(R.string.privacy_ask))
    } }
}

/** Connexion avec son compte, dans le navigateur. */
@Composable
private fun AccountForm(act: MainActivity, p: AccountProvider, onChange: () -> Unit) {
    val login by Login.state.collectAsStateWithLifecycle()
    var rev by remember { mutableIntStateOf(0) }
    var leave by remember { mutableStateOf(false) }
    val job = rememberJob(act)
    val mine = login.id == p.id; val waiting = mine && login.phase == Login.Phase.WAIT
    Text(p.name, fontWeight = FontWeight.Bold)
    Info(stringResource(p.intro))
    key(rev, login) {
        val saved = Providers.hasKey(act, p)
        if (saved) Text(stringResource(R.string.login_done, p.who(act) ?: p.brand), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        if (waiting) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)); Text(stringResource(R.string.login_wait))
            }
            TextButton(onClick = { Login.cancel() }) { Text(stringResource(R.string.cancel)) }
        } else if (!saved) BigButton(stringResource(R.string.login_button, p.brand), enabled = !job.busy) {
            var url = ""
            job.run(done = {
                androidx.core.content.ContextCompat.startForegroundService(act, android.content.Intent(act, LoginService::class.java)); act.browse(url)
            }) { url = Login.begin(act, p); null }
        }
        if (mine && login.phase == Login.Phase.FAILED) Text(login.error?.toText(act) ?: "", color = MaterialTheme.colorScheme.error)
        if (saved) BigButton(stringResource(R.string.test), enabled = !job.busy) {
            job.run(done = { rev++; onChange(); Processing.resync(act, RecState.live.value?.sid) }) {
                val k = Providers.key(act, p) ?: throw UserError(R.string.err_ai_none)
                act.getString(R.string.key_ok, kotlinx.coroutines.runBlocking { Providers.test(act, p, k) }.label)
            }
        }
        JobStatus(job)
        if (saved) {
            WideButton(stringResource(p.accountLabel)) { act.browse(p.accountUrl) }
            ModelChoice(act, p, remember { mutableStateOf(emptyList()) })
            TextButton(onClick = { leave = true }) { Text(stringResource(R.string.login_out), color = MaterialTheme.colorScheme.error) }
        }
    }
    if (leave) Confirm(stringResource(R.string.login_out), stringResource(R.string.key_forget_text), stringResource(R.string.login_out), danger = true,
        onDismiss = { leave = false }) {
        Login.clear()
        job.run(done = { rev++; onChange() }) { val ok = p.leave(act); Providers.assign(act); if (ok) null else act.getString(R.string.login_out_local, p.brand) }
    }
}

@Composable
private fun ModelChoice(act: MainActivity, p: AiProvider, list: MutableState<List<AiModel>>) {
    val prefs = remember { Prefs(act) }; var models by list
    var model by remember { mutableStateOf(prefs.model(p.id)) }
    LaunchedEffect(Unit) {
        if (models.isEmpty()) withContext(Dispatchers.IO) { runCatching { Providers.models(p, Providers.key(act, p)!!) } }.onSuccess { models = it }
    }
    if (models.isNotEmpty()) {
        Heading(stringResource(R.string.model_title))
        Choice(model.isBlank(), stringResource(R.string.model_auto), p.ranked(models, Role.WRITE).firstOrNull()?.label) { model = ""; prefs.setModel(p.id, "") }
        p.usable(models, Role.WRITE).forEach { m -> Choice(model == m.id, m.label, m.id.takeIf { it != m.label }) { model = m.id; prefs.setModel(p.id, m.id) } }
    }
}

/** Clé et modèle d'un fournisseur. */
@Composable
private fun ProviderForm(act: MainActivity, p: AiProvider, title: Boolean, onChange: () -> Unit) {
    val slot = Secrets.ai(p.id)
    var key by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Secrets.has(act, slot)) }
    val list = remember { mutableStateOf<List<AiModel>>(emptyList()) }; var models by list
    var forget by remember { mutableStateOf(false) }
    val job = rememberJob(act)

    if (title) Text(p.name, fontWeight = FontWeight.Bold)
    if (Role.LISTEN !in p.roles) Info(stringResource(R.string.role_write_only, p.brand))
    Steps(p.steps)
    WideButton(stringResource(R.string.key_get)) { act.browse(p.keyUrl) }
    SecretField(stringResource(R.string.key_field), key, saved) { key = it; job.clear() }
    BigButton(stringResource(if (key.isBlank() && saved) R.string.test else R.string.save_test), enabled = !job.busy && (key.isNotBlank() || saved)) {
        if (key.isNotBlank()) {
            Secrets.set(act, slot, key); key = ""
            // une clé qu'on vient d'ajouter est faite pour servir : ce service rédige, et transcrit si personne d'autre ne le peut
            if (!saved) Providers.choose(act, Role.WRITE, p)
            Providers.assign(act); saved = true; onChange()
        }
        job.run(done = { Processing.resync(act, RecState.live.value?.sid) }) {
            val k = Secrets.get(act, slot) ?: throw UserError(R.string.err_ai_none)
            val m = kotlinx.coroutines.runBlocking { Providers.test(act, p, k) }
            models = Providers.models(p, k)
            act.getString(R.string.key_ok, m.label)
        }
    }
    JobStatus(job)
    if (saved) {
        ModelChoice(act, p, list)
        TextButton(onClick = { forget = true }) { Text(stringResource(R.string.key_forget), color = MaterialTheme.colorScheme.error) }
    }
    if (forget) Confirm(stringResource(R.string.key_forget), stringResource(R.string.key_forget_text), stringResource(R.string.remove), danger = true,
        onDismiss = { forget = false }) { Secrets.set(act, slot, null); saved = false; models = emptyList(); job.clear(); Providers.assign(act); onChange() }
}

// ---- serveur personnel ----------------------------------------------------------------------

@Composable
fun ServerScreen(act: MainActivity) = Page(act, stringResource(R.string.server_title)) { ServerForm(act) }

@Composable
fun ServerForm(act: MainActivity) {
    val prefs = remember { Prefs(act) }
    var url by remember { mutableStateOf(prefs.server) }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Secrets.has(act, Secrets.SERVER)) }
    val job = rememberJob(act)
    fun save() {
        var u = url.trim().trimEnd('/')
        if (u.isNotEmpty() && "://" !in u) u = "https://$u"
        url = u; prefs.server = u
        if (token.isNotBlank()) { Secrets.set(act, Secrets.SERVER, token); token = ""; saved = true }
    }
    Info(stringResource(R.string.server_intro))
    OutlinedTextField(url, { url = it; job.clear() }, label = { Text(stringResource(R.string.server_url)) }, singleLine = true,
        placeholder = { Text("https://") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
    if (Http.isRiskyHttp(url)) Text(stringResource(R.string.server_http), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
    SecretField(stringResource(R.string.server_token), token, saved) { token = it; job.clear() }
    BigButton(stringResource(R.string.save_test), enabled = !job.busy && url.isNotBlank() && (token.isNotBlank() || saved)) {
        save()
        job.run(done = { Sends.retryFailed(act, Dest.SERVER) }) { ServerApi(act).check(); act.getString(R.string.server_ok) }
    }
    JobStatus(job)
    if (saved) {
        WideButton(stringResource(R.string.server_import), enabled = !job.busy) {
            save(); job.run { val n = Sends.importServer(act); act.resources.getQuantityString(R.plurals.imported, n, n) }
        }
        TextButton(onClick = { Secrets.set(act, Secrets.SERVER, null); prefs.server = ""; url = ""; saved = false; job.clear()
            prefs.drop(Storage.SERVER) }) {
            Text(stringResource(R.string.server_forget), color = MaterialTheme.colorScheme.error)
        }
    }
}

// ---- Notion -----------------------------------------------------------------------------------

@Composable
fun NotionScreen(act: MainActivity) = Page(act, stringResource(R.string.dest_notion)) { NotionForm(act) }

@Composable
fun NotionForm(act: MainActivity) {
    val prefs = remember { Prefs(act) }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Secrets.has(act, Secrets.NOTION)) }
    var name by remember { mutableStateOf(prefs.notionName) }
    val job = rememberJob(act)
    Info(stringResource(R.string.notion_intro))
    Steps(R.string.notion_steps)
    WideButton(stringResource(R.string.notion_open)) { act.browse(Notion.INTEGRATIONS) }
    SecretField(stringResource(R.string.notion_token), token, saved) { token = it; job.clear() }
    BigButton(stringResource(R.string.save_test), enabled = !job.busy && (token.isNotBlank() || saved)) {
        if (token.isNotBlank()) { Secrets.set(act, Secrets.NOTION, token); token = ""; saved = true }
        job.run(done = { name = prefs.notionName; Sends.retryFailed(act, Dest.NOTION) }) {
            val (n, max) = Notion(act).me(); prefs.notionName = n
            val pages = Notion(act).search("").size
            act.getString(R.string.notion_ok, n, (max / 1_048_576).toInt()) + "\n" +
                (if (pages == 0) act.getString(R.string.notion_no_page_shared) else act.resources.getQuantityString(R.plurals.notion_pages, pages, pages))
        }
    }
    JobStatus(job)
    if (saved && name.isNotBlank()) Info(stringResource(R.string.linked_to, name))
    if (saved) TextButton(onClick = { Secrets.set(act, Secrets.NOTION, null); prefs.notionName = ""; name = ""; saved = false; job.clear(); prefs.drop(Storage.NOTION) }) {
        Text(stringResource(R.string.notion_unlink), color = MaterialTheme.colorScheme.error)
    }
}

// ---- Discord ------------------------------------------------------------------------------------

@Composable
fun DiscordScreen(act: MainActivity) = Page(act, stringResource(R.string.dest_discord)) { DiscordForm(act) }

@Composable
fun DiscordForm(act: MainActivity) {
    val prefs = remember { Prefs(act) }
    var token by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Secrets.has(act, Secrets.DISCORD)) }
    var app by rememberSaveable { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var linked by remember { mutableStateOf(prefs.discordName) }
    var candidate by remember { mutableStateOf<Pair<String, String>?>(null) }
    var other by remember { mutableStateOf(false) }
    val job = rememberJob(act); val find = rememberJob(act); val test = rememberJob(act)

    Info(stringResource(R.string.discord_intro))
    Heading(stringResource(R.string.discord_1)); Steps(R.string.discord_steps_1)
    WideButton(stringResource(R.string.discord_portal)) { act.browse(Discord.PORTAL) }
    SecretField(stringResource(R.string.discord_token), token, saved) { token = it; job.clear() }
    BigButton(stringResource(R.string.discord_check), enabled = !job.busy && (token.isNotBlank() || saved)) {
        if (token.isNotBlank()) { Secrets.set(act, Secrets.DISCORD, token); token = ""; saved = true }
        job.run {
            val b = Discord(act).bot(); app = b.app
            if (b.bare) runCatching { Discord(act).dress(act.getString(R.string.discord_about)) }
            // le créateur du bot est presque toujours son utilisateur : pas d'identifiant à copier
            if (b.owner.isEmpty()) other = true else if (prefs.discordUser != b.owner) candidate = b.owner to b.ownerName
            act.getString(R.string.discord_bot_ok, b.name)
        }
    }
    JobStatus(job)

    Heading(stringResource(R.string.discord_2)); Steps(R.string.discord_steps_2)
    WideButton(stringResource(R.string.discord_invite), enabled = app.isNotBlank()) { act.browse(Discord.serverInvite(app)) }
    if (app.isBlank()) Info(stringResource(R.string.discord_invite_wait))

    Heading(stringResource(R.string.discord_3))
    if (linked.isNotBlank()) {
        Text(stringResource(R.string.linked_to, linked), fontWeight = FontWeight.Bold)
        BigButton(stringResource(R.string.discord_test), enabled = !test.busy) {
            test.run(done = { Sends.retryFailed(act, Dest.DISCORD) }) {
                Discord(act).hello(prefs.discordUser, act.getString(R.string.discord_hello)); act.getString(R.string.discord_sent)
            }
        }
        JobStatus(test)
    } else Info(stringResource(R.string.discord_wait_account))
    if (!other) TextButton(onClick = { other = true }, enabled = saved) { Text(stringResource(R.string.discord_other)) }
    else {
        Steps(R.string.discord_steps_3)
        OutlinedTextField(user, { user = it.filter { c -> c in '0'..'9' }.take(21); find.clear() }, label = { Text(stringResource(R.string.discord_user)) }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        WideButton(stringResource(R.string.discord_find), enabled = !find.busy && saved && user.isNotBlank()) {
            val u = user
            find.run { val n = Discord(act).user(u); candidate = u to n; null }
        }
        JobStatus(find)
    }
    if (saved) TextButton(onClick = {
        Secrets.set(act, Secrets.DISCORD, null); prefs.discordUser = ""; prefs.discordName = ""; prefs.drop(Storage.DISCORD)
        saved = false; user = ""; linked = ""; app = ""; job.clear(); find.clear(); test.clear()
    }) { Text(stringResource(R.string.discord_unlink), color = MaterialTheme.colorScheme.error) }

    candidate?.let { (u, n) ->
        Confirm(stringResource(R.string.discord_is_you), n, stringResource(R.string.discord_yes), onDismiss = { candidate = null }) {
            prefs.discordUser = u; prefs.discordName = n; linked = n; other = false
        }
    }
}

// ---- prompt de rédaction ---------------------------------------------------------------------------

@Composable
fun PromptScreen(act: MainActivity) {
    var savedText by remember { mutableStateOf(Prompts.current(act)) }
    var text by rememberSaveable { mutableStateOf(savedText) }
    var history by remember { mutableStateOf(Prompts.history(act)) }
    var reset by remember { mutableStateOf(false) }
    var leave by remember { mutableStateOf(false) }
    val sample = stringResource(R.string.prompt_sample)
    var test by remember { mutableStateOf(sample) }
    val job = rememberJob(act)
    val scope = rememberCoroutineScope()
    fun save(t: String) { Prompts.save(act, t); savedText = Prompts.current(act); text = savedText; history = Prompts.history(act) }
    fun back() { if (text != savedText) leave = true else act.pop() }
    androidx.activity.compose.BackHandler(enabled = text != savedText) { leave = true }

    Page(act, stringResource(R.string.prompt_title), onBack = { back() }) {
        Info(stringResource(R.string.prompt_intro))
        OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().height(380.dp),
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp))
        BigButton(stringResource(R.string.save), enabled = text != savedText && text.isNotBlank()) { save(text) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { text = savedText }, enabled = text != savedText, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(stringResource(R.string.cancel)) }
            OutlinedButton(onClick = { reset = true }, enabled = !Prompts.isOriginal(act) || text != savedText, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) { Text(stringResource(R.string.prompt_reset)) }
        }
        Heading(stringResource(R.string.prompt_test))
        Info(stringResource(R.string.prompt_test_text))
        OutlinedTextField(test, { test = it.take(6000) }, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10)
        BigButton(stringResource(R.string.test), enabled = !job.busy && test.isNotBlank() && text.isNotBlank()) {
            val tried = text; val sampleText = test
            val out = java.io.File(act.cacheDir, "pdf/essai.pdf")
            job.busy = true; job.message = null
            scope.launch {
                try {
                    val p = Providers.of(act, Role.WRITE)
                    val key = Providers.key(act, p) ?: throw UserError(R.string.err_ai_none)
                    val today = java.time.LocalDate.now().toString()
                    // le texte à l'écran est essayé sans être enregistré
                    val raw = Providers.withModel(act, p, key, Role.WRITE) { m -> Processing.patient { p.write(key, m, Prompts.writing(act, null, today, tried), sampleText) } }
                    PdfTools.make(act, Markdown.parse(raw, act.getString(R.string.course), today, Lang.shown(act)), out)
                    job.failed = false; act.push(Screen.Preview(out.path))
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { job.failed = true; job.message = e.toText(act) }
                finally { job.busy = false }
            }
        }
        JobStatus(job)
        if (history.isNotEmpty()) {
            Heading(stringResource(R.string.prompt_history))
            val fmt = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT) }
            history.forEach { (at, t) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(fmt.format(java.util.Date(at)), Modifier.weight(1f))
                    TextButton(onClick = { save(t) }) { Text(stringResource(R.string.restore)) }
                }
            }
        }
    }
    if (reset) Confirm(stringResource(R.string.prompt_reset), stringResource(R.string.prompt_reset_text), stringResource(R.string.prompt_reset), onDismiss = { reset = false }) {
        save(Prompts.original(act))
    }
    if (leave) Confirm(stringResource(R.string.prompt_leave), stringResource(R.string.prompt_leave_text), stringResource(R.string.leave), danger = true,
        onDismiss = { leave = false }) { act.pop() }
}

// ---- premier lancement ---------------------------------------------------------------------------------

@Composable
fun OnboardingScreen(act: MainActivity) {
    var step by act.step
    var mic by remember { mutableStateOf(hasMic(act)) }
    val subjects by Subjects.all.collectAsStateWithLifecycle()
    fun end() { Prefs(act).onboarded = true; act.pop() }
    androidx.activity.compose.BackHandler(enabled = step > 0) { step-- }
    key(step) {
        Page(act, stringResource(R.string.on_step, step + 1, 5), onBack = if (step > 0) ({ step-- }) else null) {
            LinearProgressIndicator(progress = { (step + 1) / 5f }, modifier = Modifier.fillMaxWidth())
            val titles = listOf(R.string.on_1, R.string.on_2, R.string.on_3, R.string.on_4, R.string.on_5)
            Text(stringResource(titles[step]), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            when (step) {
                0 -> { Info(stringResource(R.string.on_welcome)); LangChoice(act); ChecksList(act) { mic = it } }
                1 -> KeyForm(act)
                2 -> {
                    val prefs = remember { Prefs(act) }
                    var st by remember { mutableStateOf(prefs.storage) }
                    StorageChoice(act, st, onChange = { st = it; prefs.storage = it })
                    if (Storage.NOTION in Storage.parse(st)) Info(stringResource(R.string.on_notion_next))
                }
                3 -> {
                    Info(stringResource(R.string.on_accounts))
                    WideButton(stringResource(R.string.on_notion)) { act.push(Screen.NotionAccount) }
                    WideButton(stringResource(R.string.on_discord)) { act.push(Screen.DiscordAccount) }
                }
                4 -> {
                    Info(stringResource(R.string.on_subject))
                    subjects.forEach { Text("• " + it.full, fontWeight = FontWeight.SemiBold) }
                    WideButton(stringResource(R.string.add_subject)) { act.push(Screen.Edit(null)) }
                }
            }
            Spacer(Modifier.height(4.dp))
            BigButton(stringResource(if (step == 4) R.string.on_end else R.string.next), enabled = step > 0 || mic) { if (step == 4) end() else step++ }
            if (step == 0 && !mic) Info(stringResource(R.string.on_mic_needed))
            if (step in 1..3) TextButton(onClick = { step++ }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.skip)) }
        }
    }
}
