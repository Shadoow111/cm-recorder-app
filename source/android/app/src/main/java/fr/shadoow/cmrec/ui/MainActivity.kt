package fr.shadoow.cmrec.ui

import fr.shadoow.cmrec.tr
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.shadoow.cmrec.Lang
import fr.shadoow.cmrec.Prefs
import fr.shadoow.cmrec.RecState
import fr.shadoow.cmrec.RecordingService
import fr.shadoow.cmrec.Session
import fr.shadoow.cmrec.Sessions
import fr.shadoow.cmrec.Courses
import fr.shadoow.cmrec.Processing
import fr.shadoow.cmrec.R
import fr.shadoow.cmrec.Subjects
import androidx.compose.ui.res.stringResource
import fr.shadoow.cmrec.fmt

sealed class Screen {
    data object Home : Screen()
    data class Module(val id: String) : Screen()
    data class Edit(val id: String?) : Screen()
    data class Viewer(val course: String) : Screen()
    data class Preview(val path: String) : Screen()
    data object Key : Screen()
    data object Server : Screen()
    data object NotionAccount : Screen()
    data object DiscordAccount : Screen()
    data object Prompt : Screen()
    data object Onboarding : Screen()
    data object Settings : Screen()
    data object Checks : Screen()

    /** Forme courte, pour retrouver l'écran après un changement de langue. */
    fun save(): String = when (this) {
        is Module -> "module:$id"; is Edit -> "edit:${id ?: ""}"; is Viewer -> "viewer:$course"; is Preview -> "preview:$path"
        else -> SIMPLE.entries.first { it.value == this }.key
    }

    companion object {
        private val SIMPLE by lazy { mapOf("home" to Home, "key" to Key, "server" to Server, "notion" to NotionAccount, "discord" to DiscordAccount,
            "prompt" to Prompt, "onboarding" to Onboarding, "settings" to Settings, "checks" to Checks) }
        fun load(s: String): Screen? = s.substringAfter(':', "").let { v -> when (s.substringBefore(':')) {
            "module" -> Module(v); "edit" -> Edit(v.ifEmpty { null }); "viewer" -> Viewer(v); "preview" -> Preview(v); else -> SIMPLE[s]
        } }
    }
}

/** Écran de la pile. Le numéro, unique, permet de retrouver sa saisie en revenant dessus. */
private data class Entry(val screen: Screen, val id: Long = next++) { companion object { var next = System.currentTimeMillis() } }

val RecRed = Color(0xFFE53935)

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_MODULE = "open_module"
        const val EXTRA_COURSE = "open_course"
        const val EXTRA_SCREEN = "open_screen"
    }

    private val stack = mutableStateListOf(Entry(Screen.Home))
    private val themeState = mutableStateOf("dark")
    /** étape de l'accueil, gardée quand on ouvre un autre écran */
    val step = mutableStateOf(0)

    override fun attachBaseContext(b: Context) = super.attachBaseContext(Lang.wrap(b))

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putStringArray("stack", stack.map { "${it.id} ${it.screen.save()}" }.toTypedArray()); out.putInt("step", step.value)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val prefs = Prefs(this)
        themeState.value = prefs.theme
        val before = savedInstanceState?.getStringArray("stack")?.mapNotNull { e ->
            Screen.load(e.substringAfter(' '))?.let { Entry(it, e.substringBefore(' ').toLong()) } }
        if (!before.isNullOrEmpty()) { stack.clear(); stack.addAll(before); step.value = savedInstanceState.getInt("step") }
        else if (!prefs.onboarded) push(Screen.Onboarding)
        handle(intent)
        setContent {
            val dark = when (themeState.value) {
                "dark" -> true; "light" -> false; else -> isSystemInDarkTheme()
            }
            // icônes système lisibles même si le thème de l'appli diffère de celui du téléphone
            androidx.compose.runtime.LaunchedEffect(dark) {
                val clear = android.graphics.Color.TRANSPARENT
                val bar = if (dark) androidx.activity.SystemBarStyle.dark(clear) else androidx.activity.SystemBarStyle.light(clear, 0x66000000)
                enableEdgeToEdge(bar, bar)
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Color(0xFF9CC3F5))
                else lightColorScheme(primary = Color(0xFF1F3A5F))) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    Root()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        themeState.value = Prefs(this).theme
        // tout ce qui doit avancer repart (réseau revenu, appli relancée...)
        Processing.resync(this, RecState.live.value?.sid)
        fr.shadoow.cmrec.Update.resume(this)
    }

    private fun handle(i: Intent?) {
        i ?: return
        val course = i.getStringExtra(EXTRA_COURSE)?.let { Courses.get(this, it) }
        val m = i.getStringExtra(EXTRA_MODULE)?.ifBlank { null }
        if (course != null || m != null || i.getStringExtra(EXTRA_SCREEN) != null) stack.removeAll { it.screen !is Screen.Home }
        when {
            course != null -> { push(Screen.Module(course.subject)); push(Screen.Viewer(course.id)) }
            m != null -> push(Screen.Module(m))
            i.getStringExtra(EXTRA_SCREEN) == "key" -> push(Screen.Key)
        }
        i.removeExtra(EXTRA_COURSE); i.removeExtra(EXTRA_MODULE); i.removeExtra(EXTRA_SCREEN)
    }

    fun push(s: Screen) { stack.add(Entry(s)) }
    fun pop() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else finish() }
    fun setLang(tag: String) { Lang.set(this, tag); if (Build.VERSION.SDK_INT < 33) recreate() }
    fun setTheme(t: String) { Prefs(this).theme = t; themeState.value = t }

    @Composable
    private fun Root() {
        BackHandler(enabled = stack.size > 1) { pop() }
        val kept = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        val top = stack.last()
        kept.SaveableStateProvider(top.id) { Show(top.screen) }
        InterruptedDialog()
    }

    @Composable
    private fun Show(s: Screen) {
        when (s) {
            Screen.Home -> HomeScreen(this)
            is Screen.Module -> ModuleScreen(this, s.id)
            is Screen.Edit -> EditScreen(this, s.id)
            is Screen.Viewer -> ViewerScreen(this, s.course)
            is Screen.Preview -> PreviewScreen(this, s.path)
            Screen.Key -> KeyScreen(this)
            Screen.Server -> ServerScreen(this)
            Screen.NotionAccount -> NotionScreen(this)
            Screen.DiscordAccount -> DiscordScreen(this)
            Screen.Prompt -> PromptScreen(this)
            Screen.Onboarding -> OnboardingScreen(this)
            Screen.Settings -> SettingsScreen(this)
            Screen.Checks -> ChecksScreen(this)
        }
    }

    /** Session restée « en cours » alors que le service n'existe plus : l'appli a été tuée. */
    @Composable
    private fun InterruptedDialog() {
        val live by RecState.live.collectAsStateWithLifecycle()
        val all by Sessions.all.collectAsStateWithLifecycle()
        var dismissed by remember { mutableStateOf(setOf<String>()) }
        val orphan = all.firstOrNull { it.live && live?.sid != it.sid && it.sid !in dismissed } ?: return
        val ctx = this
        val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
            if (r[Manifest.permission.RECORD_AUDIO] == true) RecordingService.start(ctx, sid = orphan.sid)
        }
        LaunchedEffect(orphan.sid) { recoverInterrupted(ctx, orphan) }
        AlertDialog(
            onDismissRequest = { dismissed = dismissed + orphan.sid },
            title = { Text(stringResource(R.string.interrupted)) },
            text = { Text(stringResource(R.string.interrupted_text, Subjects.get(orphan.module)?.label ?: "", fmt(orphan.elapsedNow()))) },
            confirmButton = {
                TextButton(onClick = {
                    dismissed = dismissed + orphan.sid
                    if (hasMic(ctx)) RecordingService.start(ctx, sid = orphan.sid)
                    else perm.launch(permissionsNeeded())
                }) { Text(stringResource(R.string.resume)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    dismissed = dismissed + orphan.sid
                    Sessions.update(ctx, orphan.sid) { it.copy(state = "stopped", runStart = 0) }
                    Processing.enqueue(ctx, orphan.sid)
                }) { Text(stringResource(R.string.finish_course)) }
            },
        )
    }
}

fun hasMic(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun permissionsNeeded(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    else arrayOf(Manifest.permission.RECORD_AUDIO)

/** Recale la durée sur le dernier son écrit, récupère les morceaux non fermés. */
fun recoverInterrupted(ctx: Context, s: Session) {
    var cur = Sessions.recoverChunks(ctx, s)
    if (cur.runStart > 0) {
        val last = Sessions.dir(ctx, s.sid).listFiles()?.filter { it.name.endsWith(".aac") }
            ?.maxOfOrNull { it.lastModified() }
            ?: cur.runStart
        cur = Sessions.update(ctx, s.sid) {
            it.copy(state = "paused", elapsedMs = it.elapsedMs + maxOf(0, last - it.runStart), runStart = 0,
                events = it.events + ctx.tr(R.string.rec_ev_killed))
        } ?: cur
    }
}
