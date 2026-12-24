package fr.shadoow.cmrec

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Cherche la dernière version sur la page GitHub de l'appli, la télécharge et la propose à l'installation.
 * Rien n'est envoyé à cette adresse. Android refuse de lui-même un fichier signé avec une autre clé.
 */
object Update {
    enum class Phase { NONE, SEARCH, CURRENT, FOUND, LOADING, READY, FAILED }
    data class State(val phase: Phase = Phase.NONE, val code: Long = 0, val name: String = "", val size: Long = 0, val sha: String = "", val news: List<String> = emptyList())

    val state = MutableStateFlow(State())
    private const val EVERY_MS = 6 * 3_600_000L
    private val line = Executors.newSingleThreadExecutor()
    @Volatile private var last = 0L
    @Volatile private var waiting = false        // l'accord d'installer des applis est demandé dans les réglages d'Android

    private fun file(ctx: Context) = File(ctx.cacheDir, "maj/nouvelle.apk")
    /** Une installation ferme l'appli : jamais pendant un enregistrement. */
    private fun recording() = RecState.live.value != null

    /** À chaque retour dans l'appli : suite d'une installation en attente, sinon recherche de temps en temps. */
    fun resume(act: Activity) {
        if (waiting) { waiting = false; if (act.packageManager.canRequestPackageInstalls()) { install(act); return } }
        if (System.currentTimeMillis() - last > EVERY_MS) check(act, false)
    }

    /** Sans « download », le fichier n'est pris tout seul que sur une connexion non limitée (Wi-Fi). */
    fun check(c: Context, download: Boolean) {
        val ctx = c.applicationContext; last = System.currentTimeMillis()
        line.execute {
            try { search(ctx, download) } catch (e: Exception) { state.value = state.value.copy(phase = Phase.FAILED) }
        }
    }

    private fun search(ctx: Context, download: Boolean) {
        state.value = State(Phase.SEARCH)
        val o = Http.obj("GET", "${Endpoints.update}/version.json?${System.currentTimeMillis() / 60_000}")
        val s = State(Phase.FOUND, o.getLong("version"), o.getString("nom"), o.getLong("octets"), o.getString("sha256"),
            o.optJSONArray("nouveautes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList())
        val f = file(ctx)
        if (s.code <= BuildConfig.VERSION_CODE) { f.delete(); state.value = State(Phase.CURRENT); return }
        if (!valid(ctx, f, s)) {
            val net = ctx.getSystemService(ConnectivityManager::class.java)
            if (!download && net.isActiveNetworkMetered) { state.value = s; return }
            state.value = s.copy(phase = Phase.LOADING)
            Http.download("${Endpoints.update}/cm-recorder.apk?v=${s.code}", f)
            if (!valid(ctx, f, s)) { f.delete(); state.value = s.copy(phase = Phase.FAILED); return }
        }
        state.value = s.copy(phase = Phase.READY)
    }

    /** Empreinte annoncée, bonne appli, version annoncée. */
    private fun valid(ctx: Context, f: File, s: State): Boolean {
        if (!f.isFile || f.length() != s.size) return false
        val m = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); while (true) { val n = i.read(b); if (n < 0) break; m.update(b, 0, n) } }
        if (!m.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }.equals(s.sha, ignoreCase = true)) return false
        val p = ctx.packageManager.getPackageArchiveInfo(f.path, 0) ?: return false
        return p.packageName == ctx.packageName && p.longVersionCode == s.code && s.code > BuildConfig.VERSION_CODE
    }

    fun install(act: Activity) {
        val s = state.value
        if (s.phase != Phase.READY || recording()) return
        if (!act.packageManager.canRequestPackageInstalls()) {
            waiting = true
            Toast.makeText(act, act.getString(R.string.update_allow), Toast.LENGTH_LONG).show()
            try { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))) }
            catch (e: Exception) { waiting = false; state.value = s.copy(phase = Phase.FAILED) }
            return
        }
        val ctx = act.applicationContext
        line.execute {
            try {
                val f = file(ctx)
                if (!valid(ctx, f, s) || recording()) throw IllegalStateException("fichier refusé")
                val pi = ctx.packageManager.packageInstaller
                val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(ctx.packageName); setSize(f.length()) })
                pi.openSession(id).use { w ->
                    w.openWrite("appli", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; w.fsync(out) }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    w.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags).intentSender)
                }
            } catch (e: Exception) { state.value = s.copy(phase = Phase.FAILED) }
        }
    }
}

/** Réponse d'Android pendant l'installation : ouvre sa fenêtre de confirmation, ou signale l'échec. Fermé aux autres applis. */
class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(ctx: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // un enregistrement a pu commencer entre-temps
                if (RecState.live.value == null) i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Toast.makeText(ctx, ctx.tr(R.string.update_failed), Toast.LENGTH_LONG).show()
        }
    }
}
