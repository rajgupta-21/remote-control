package dev.remotecontrol.service

import android.Manifest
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
import dev.remotecontrol.MainActivity
import dev.remotecontrol.R
import dev.remotecontrol.constants.Constants
import dev.remotecontrol.ui.screens.verb

/** Posts and cancels notifications. Approval notifications carry Deny / Allow / Always allow actions. */
class Notifier(private val ctx: Context) {
    private val nm = NotificationManagerCompat.from(ctx)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val m = ctx.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(Constants.CHANNEL_APPROVAL, "Needs approval", NotificationManager.IMPORTANCE_HIGH))
        m.createNotificationChannel(NotificationChannel(Constants.CHANNEL_EVENTS, "Finished and failed tasks", NotificationManager.IMPORTANCE_DEFAULT))
        m.createNotificationChannel(NotificationChannel(Constants.CHANNEL_LIVE, "Working in the background", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) })
    }

    private fun idFor(sessionId: String) = 1000 + (sessionId.hashCode() and 0xFFFF)

    private fun openIntent(sessionId: String?): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        sessionId?.let { i.putExtra(MainActivity.EXTRA_SESSION, it) }
        return PendingIntent.getActivity(ctx, sessionId?.hashCode() ?: 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(sessionId: String, requestId: String, optionId: String, code: Int): PendingIntent {
        val i = Intent(ctx, ActionReceiver::class.java)
            .putExtra(ActionReceiver.SESSION, sessionId).putExtra(ActionReceiver.REQUEST, requestId).putExtra(ActionReceiver.OPTION, optionId)
            .putExtra(ActionReceiver.NOTIFICATION, idFor(sessionId))
        return PendingIntent.getBroadcast(ctx, idFor(sessionId) * 4 + code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun post(n: Note) {
        if (n is Note.Cancel) { nm.cancel(idFor(n.sessionId)); return }
        if (!allowed()) return
        val b = when (n) {
            is Note.Approval -> {
                val r = n.req
                val b = NotificationCompat.Builder(ctx, Constants.CHANNEL_APPROVAL)
                    .setContentTitle("${n.title} needs you" + if (n.more > 0) " · ${n.more} more waiting" else "")
                    .setContentText("Wants to ${verb(r.kind)}: ${r.detail ?: r.title}")
                    .setStyle(NotificationCompat.BigTextStyle().bigText("Wants to ${verb(r.kind)}:\n${r.detail ?: r.title}"))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                val reject = r.options.firstOrNull { it.kind == "reject_once" } ?: r.options.firstOrNull { it.kind.startsWith("reject") }
                val allow = r.options.firstOrNull { it.kind == "allow_once" }
                val always = r.options.firstOrNull { it.kind == "allow_always" }
                reject?.let { b.addAction(0, "Deny", action(n.sessionId, r.requestId, it.optionId, 0)) }
                allow?.let { b.addAction(0, "Allow", action(n.sessionId, r.requestId, it.optionId, 1)) }
                always?.let { b.addAction(0, "Always allow", action(n.sessionId, r.requestId, it.optionId, 2)) }
                b
            }
            is Note.Finished -> NotificationCompat.Builder(ctx, Constants.CHANNEL_EVENTS)
                .setContentTitle("Finished: ${n.title}")
                .setContentText(if (n.added + n.removed > 0) "+${n.added} −${n.removed} lines" else "Done")
            is Note.Failed -> NotificationCompat.Builder(ctx, Constants.CHANNEL_EVENTS)
                .setContentTitle("Stopped: ${n.title}")
                .setContentText(n.message)
            is Note.Asking -> NotificationCompat.Builder(ctx, Constants.CHANNEL_APPROVAL)
                .setContentTitle("${n.title} is asking you")
                .setContentText("Question: ${n.question}")
                .setStyle(NotificationCompat.BigTextStyle().bigText("Question: ${n.question}"))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            is Note.Cancel -> return
        }
        b.setSmallIcon(R.drawable.ic_stat_rc).setColor(0xFF5B8CFF.toInt()).setAutoCancel(true).setContentIntent(openIntent(n.sessionId))
        @Suppress("MissingPermission") nm.notify(idFor(n.sessionId), b.build())
    }

    fun previewError(previewId: String, text: String) {
        if (!allowed()) return
        val b = NotificationCompat.Builder(ctx, Constants.CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_rc).setColor(0xFF5B8CFF.toInt())
            .setContentTitle("Preview error").setContentText(text).setAutoCancel(true)
        @Suppress("MissingPermission") nm.notify(("preview:" + previewId).hashCode(), b.build())
    }

    /** A daemon notice (schedules, boards, updates). One notification per topic and [ref], replaced on repeat. */
    fun notice(topic: String, ref: String?, t: NoticeText) {
        if (!allowed()) return
        val waits = topic == dev.remotecontrol.model.NoticeTopic.BROWSER // the agent stands still until the person comes
        val b = NotificationCompat.Builder(ctx, if (waits) Constants.CHANNEL_APPROVAL else Constants.CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_rc).setColor(0xFF5B8CFF.toInt())
            .setContentTitle(t.title).setContentText(t.text).setStyle(NotificationCompat.BigTextStyle().bigText(t.text))
            .setPriority(if (waits) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true).setContentIntent(openIntent(ref.takeIf { waits }))
        @Suppress("MissingPermission") nm.notify(("notice:$topic:${ref.orEmpty()}").hashCode(), b.build())
    }

    /** Replaces an approval notification whose answer couldn't be delivered. */
    fun failedAnswer(sessionId: String) {
        if (!allowed()) return
        val b = NotificationCompat.Builder(ctx, Constants.CHANNEL_APPROVAL)
            .setSmallIcon(R.drawable.ic_stat_rc).setColor(0xFF5B8CFF.toInt())
            .setContentTitle("Couldn't send your answer")
            .setContentText("Your computer isn't reachable. Tap to open and try again.")
            .setAutoCancel(true).setContentIntent(openIntent(sessionId))
        @Suppress("MissingPermission") nm.notify(idFor(sessionId), b.build())
    }

    fun live(count: Int) = NotificationCompat.Builder(ctx, Constants.CHANNEL_LIVE)
        .setSmallIcon(R.drawable.ic_stat_rc)
        .setContentTitle(if (count == 1) "Working on 1 task" else "Working on $count tasks")
        .setOngoing(true).setSilent(true).setPriority(NotificationCompat.PRIORITY_MIN)
        .setContentIntent(openIntent(null))
        .build()
}
