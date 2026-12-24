package fr.shadoow.cmrec

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import fr.shadoow.cmrec.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** État de l'enregistrement en cours, partagé avec l'interface. */
data class Live(
    val sid: String,
    val module: String,
    val paused: Boolean,
    val manualPause: Boolean,
    val autoReason: String?,
    val stopArmed: Boolean,
)

object RecState {
    val live = MutableStateFlow<Live?>(null)
    val level = MutableStateFlow(0f)
}

class RecordingService : Service() {
    companion object {
        const val ACTION_START = "start"           // extra module, ou sid pour reprendre
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_STOP = "stop"             // arrêt direct (déjà confirmé dans l'appli)
        const val ACTION_STOP_ARM = "stop_arm"     // 1er appui dans la notification
        const val ACTION_STOP_CONFIRM = "stop_ok"  // 2e appui
        const val ACTION_STOP_DISARM = "stop_no"
        const val ACTION_REPOST = "repost"
        const val EXTRA_MODULE = "module"
        const val EXTRA_SID = "sid"

        fun start(ctx: Context, module: String? = null, sid: String? = null) {
            val i = Intent(ctx, RecordingService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_MODULE, module).putExtra(EXTRA_SID, sid)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun send(ctx: Context, action: String) {
            ctx.startService(Intent(ctx, RecordingService::class.java).setAction(action))
        }

        private val CALL_MODES = setOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION, 4 /* CALL_SCREENING */, 5 /* CALL_REDIRECT */,
            6 /* COMMUNICATION_REDIRECT */)
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var audio: AudioManager
    private var wake: PowerManager.WakeLock? = null
    private var recorder: Recorder? = null
    private var sid: String? = null
    private var module = ""
    private var manualPause = false
    private var autoReason: String? = null
    private var armed = false
    private var silencedTicks = 0
    private var normalTicks = 0
    private var lastRetry = 0L
    private var foreground = false

    override fun attachBaseContext(b: Context) = super.attachBaseContext(Lang.wrap(b))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audio = getSystemService(AudioManager::class.java)
        Notifs.channels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_START) {
            if (sid == null) begin(intent.getStringExtra(EXTRA_MODULE), intent.getStringExtra(EXTRA_SID))
            return START_NOT_STICKY
        }
        if (sid == null) { stopSelf(); return START_NOT_STICKY }  // notification périmée
        when (action) {
            ACTION_PAUSE -> { manualPause = true; autoReason = null; pause("pause") }
            ACTION_RESUME -> { manualPause = false; autoReason = null; resume() }
            ACTION_STOP, ACTION_STOP_CONFIRM -> finishRecording()
            ACTION_STOP_ARM -> {
                armed = true; publish()
                main.removeCallbacks(disarm); main.postDelayed(disarm, 5_000)
            }
            ACTION_STOP_DISARM -> disarm.run()
            ACTION_REPOST -> publish()
        }
        return START_NOT_STICKY
    }

    private val disarm = Runnable { armed = false; publish() }

    // ---- cycle de vie ---------------------------------------------------------------

    private fun begin(newModule: String?, resumeSid: String?) {
        val s = when {
            resumeSid != null -> Sessions.load(this, resumeSid)
            newModule != null -> Sessions.create(this, newModule)
            else -> null
        } ?: run { stopSelf(); return }
        sid = s.sid; module = s.module
        // startForeground immédiatement (obligatoire), type micro
        startForeground(Notifs.ID_REC, build(s), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        foreground = true
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cmrec:enregistrement")
            .apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        resume()
        main.post(monitor)
    }

    private fun finishRecording() {
        val id = sid ?: return
        main.removeCallbacks(monitor); main.removeCallbacks(disarm)
        recorder?.stop(); recorder = null
        Sessions.update(this, id) {
            it.copy(state = "stopped", elapsedMs = it.elapsedNow(), runStart = 0)
        }
        Processing.enqueue(this, id)
        sid = null
        RecState.live.value = null
        RecState.level.value = 0f
        wake?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // tué proprement par le système : on ferme le morceau, la session reste reprenable
        main.removeCallbacksAndMessages(null)
        recorder?.stop(); recorder = null
        sid?.let { id -> Sessions.update(this, id) { it.copy(state = "paused", elapsedMs = it.elapsedNow(), runStart = 0) } }
        wake?.let { if (it.isHeld) it.release() }
        RecState.live.value = null
        super.onDestroy()
    }

    // ---- enregistrement ---------------------------------------------------------------

    private fun resume() {
        val id = sid ?: return
        if (recorder != null) return
        val s = Sessions.load(this, id) ?: return
        val r = Recorder(
            fileFor = { Sessions.chunkFile(this, id, it) },
            seq = s.nextSeq,
            onChunkOpened = { seq -> Sessions.update(this, id) { it.copy(nextSeq = maxOf(it.nextSeq, seq + 1)) } },
            onChunkClosed = { seq, f, startMs -> chunkClosed(id, seq, f, startMs) },
            onError = { msg -> main.post { recorder = null; autoPause(getString(R.string.rec_no_mic)) } },
        )
        if (!r.start()) {
            autoPause(getString(R.string.rec_no_mic))
            return
        }
        recorder = r
        silencedTicks = 0
        val wasAuto = autoReason
        autoReason = null
        Sessions.update(this, id) {
            it.copy(state = "recording", runStart = System.currentTimeMillis(),
                events = if (wasAuto != null) it.events + getString(R.string.rec_ev_resume, now()) else it.events)
        }
        publish()
    }

    private fun chunkClosed(id: String, seq: Int, f: java.io.File, startMs: Long) {
        if (f.length() < 64) { f.delete(); return }   // morceau vide (pause immédiate)
        Sessions.startFile(f).writeText(startMs.toString())
        Sessions.update(this, id) { it.copy(chunks = (it.chunks + seq).distinct().sorted()) }
    }

    private fun pause(event: String) {
        val id = sid ?: return
        recorder?.stop(); recorder = null
        Sessions.update(this, id) {
            val ev = if (event == "pause") it.events else it.events + "${now()} $event"
            it.copy(state = "paused", elapsedMs = it.elapsedNow(), runStart = 0, events = ev)
        }
        publish()
    }

    private fun autoPause(reason: String) {
        if (manualPause) return
        if (autoReason == null) {
            autoReason = reason
            pause(getString(R.string.rec_ev_pause, reason))
        } else {
            autoReason = reason; publish()
        }
        lastRetry = System.currentTimeMillis()
    }

    private fun callActive() = audio.mode in CALL_MODES

    /** Surveillance chaque seconde : appels, micro pris par une autre appli, niveau sonore. */
    private val monitor = object : Runnable {
        override fun run() {
            val r = recorder
            if (r != null) {
                RecState.level.value = r.level
                if (callActive()) autoPause(getString(R.string.rec_call))
                else {
                    silencedTicks = if (r.isSilenced()) silencedTicks + 1 else 0
                    if (silencedTicks >= 2) autoPause(getString(R.string.rec_mic_taken))
                }
            } else {
                RecState.level.value = 0f
                if (!manualPause && autoReason != null) {
                    normalTicks = if (callActive()) 0 else normalTicks + 1
                    val waitMs = if (autoReason == getString(R.string.rec_call)) 0 else 10_000
                    if (normalTicks >= 2 && System.currentTimeMillis() - lastRetry >= waitMs) {
                        lastRetry = System.currentTimeMillis()
                        resume()
                    }
                }
            }
            main.postDelayed(this, 1_000)
        }
    }

    // ---- notification -----------------------------------------------------------------

    private fun now() = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    private fun publish() {
        val id = sid ?: return
        val s = Sessions.load(this, id) ?: return
        RecState.live.value = Live(id, module, recorder == null, manualPause, autoReason, armed)
        if (foreground) getSystemService(NotificationManager::class.java).notify(Notifs.ID_REC, build(s))
    }

    private fun pi(action: String, code: Int): PendingIntent = PendingIntent.getService(this, code,
        Intent(this, RecordingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun build(s: Session): Notification {
        val paused = recorder == null
        val elapsed = s.elapsedNow()
        val label = Subjects.get(s.module)?.label ?: ""
        val title = when {
            armed -> getString(R.string.rec_confirm_stop)
            paused && autoReason != null -> getString(R.string.rec_paused_auto, autoReason)
            paused -> getString(R.string.rec_paused)
            else -> getString(R.string.rec_running)
        }
        val text = if (paused) "$label · ${fmt(elapsed)}" else label
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_MODULE, s.module)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, Notifs.CH_REC)
            .setSmallIcon(R.drawable.ic_rec)
            .setColor(0xFFE53935.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .setDeleteIntent(pi(ACTION_REPOST, 6))   // Android 14 : si on la balaie, elle revient
        if (paused) {
            b.setUsesChronometer(false).setShowWhen(false)
        } else {
            b.setUsesChronometer(true).setShowWhen(true).setWhen(System.currentTimeMillis() - elapsed)
        }
        if (armed) {
            // « Confirmer » prend la place exacte du bouton « Arrêter » : un second appui confirme
            b.addAction(0, getString(R.string.cancel), pi(ACTION_STOP_DISARM, 4))
            b.addAction(0, getString(R.string.rec_stop_ok), pi(ACTION_STOP_CONFIRM, 3))
        } else {
            if (paused) b.addAction(0, getString(R.string.resume), pi(ACTION_RESUME, 1))
            else b.addAction(0, getString(R.string.pause), pi(ACTION_PAUSE, 2))
            b.addAction(0, getString(R.string.stop), pi(ACTION_STOP_ARM, 5))
        }
        return b.build()
    }
}

fun fmt(ms: Long): String {
    val t = ms / 1000
    return if (t >= 3600) "%d:%02d:%02d".format(Locale.ROOT, t / 3600, t / 60 % 60, t % 60) else "%02d:%02d".format(Locale.ROOT, t / 60, t % 60)
}
