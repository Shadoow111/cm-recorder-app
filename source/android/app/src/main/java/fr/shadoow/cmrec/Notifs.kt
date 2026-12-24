package fr.shadoow.cmrec

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import fr.shadoow.cmrec.ui.MainActivity

object Notifs {
    const val CH_REC = "rec"
    const val CH_DONE = "done"
    const val CH_WORK = "work"
    const val ID_REC = 1
    const val ID_WORK = 2
    const val ID_LOGIN = 3

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        fun ch(id: String, name: Int, level: Int) = nm.createNotificationChannel(
            NotificationChannel(id, ctx.tr(name), level).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(id == CH_DONE)
            })
        ch(CH_REC, R.string.ch_rec, NotificationManager.IMPORTANCE_LOW)
        ch(CH_WORK, R.string.ch_work, NotificationManager.IMPORTANCE_LOW)
        ch(CH_DONE, R.string.ch_done, NotificationManager.IMPORTANCE_DEFAULT)
    }

    private fun canPost(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun open(ctx: Context, code: Int, extra: String, value: String): PendingIntent =
        PendingIntent.getActivity(ctx, code, Intent(ctx, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(extra, value),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun post(ctx: Context, id: Int, title: String, text: String, pi: PendingIntent) {
        if (!canPost(ctx)) return
        val n = NotificationCompat.Builder(ctx, CH_DONE).setSmallIcon(R.drawable.ic_done)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PUBLIC).build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (e: SecurityException) { }
    }

    fun progress(ctx: Context, text: String): Notification =
        NotificationCompat.Builder(ctx, CH_WORK).setSmallIcon(R.drawable.ic_done)
            .setContentTitle(ctx.tr(R.string.work_title)).setContentText(text)
            .setProgress(0, 0, true).setOngoing(true).setSilent(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)).build()

    fun login(ctx: Context): Notification = NotificationCompat.Builder(ctx, CH_WORK).setSmallIcon(R.drawable.ic_done)
        .setContentTitle(ctx.tr(R.string.app_name)).setContentText(ctx.tr(R.string.login_wait)).setOngoing(true).setSilent(true)
        .setContentIntent(PendingIntent.getActivity(ctx, 4, Intent(ctx, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)).build()

    fun ready(ctx: Context, c: Course, label: String) =
        post(ctx, c.id.hashCode(), ctx.tr(R.string.n_ready, label), c.title.ifBlank { c.name },
            open(ctx, c.id.hashCode(), MainActivity.EXTRA_COURSE, c.id))

    fun failed(ctx: Context, subject: String, err: String) =
        post(ctx, "fail$subject".hashCode(), ctx.tr(R.string.n_failed, Subjects.get(subject)?.label ?: ""),
            ctx.tr(R.string.n_failed_text, err), open(ctx, "fail$subject".hashCode(), MainActivity.EXTRA_MODULE, subject))

    fun needsKey(ctx: Context, subject: String, err: String? = null) =
        post(ctx, "key".hashCode(), ctx.tr(R.string.n_key), err ?: ctx.tr(R.string.n_key_text),
            open(ctx, "key".hashCode(), MainActivity.EXTRA_SCREEN, "key"))

    fun sendFailed(ctx: Context, c: Course, label: String, d: Dest, err: String) =
        post(ctx, (d.name + c.id).hashCode(), ctx.tr(R.string.n_send_failed, ctx.tr(destName(d)), label), err,
            open(ctx, (d.name + c.id).hashCode(), MainActivity.EXTRA_MODULE, c.subject))
}

fun destName(d: Dest) = when (d) {
    Dest.SERVER -> R.string.dest_server; Dest.NOTION -> R.string.dest_notion; Dest.DISCORD -> R.string.dest_discord
}
