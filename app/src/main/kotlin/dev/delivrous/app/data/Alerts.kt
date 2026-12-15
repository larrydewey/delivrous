package dev.delivrous.app.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.delivrous.app.MainActivity
import dev.delivrous.app.R

/**
 * The one grouped notification after a background check: what updated, what
 * is ready, and what needs the user. Nothing is posted without the
 * notification permission, and apps whose alerts are off are left out.
 */
class Alerts(private val context: Context) {
    fun post(updated: List<String>, ready: List<String>, needsYou: List<String>) {
        if (updated.isEmpty() && ready.isEmpty() && needsYou.isEmpty()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.alerts_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.alerts_channel_help)
            },
        )
        val r = context.resources
        val title = when {
            needsYou.isNotEmpty() -> r.getQuantityString(R.plurals.alerts_needs_you, needsYou.size, needsYou.size)
            updated.isNotEmpty() -> r.getQuantityString(R.plurals.alerts_updated, updated.size, updated.size)
            else -> r.getQuantityString(R.plurals.alerts_ready, ready.size, ready.size)
        }
        val lines = buildList {
            if (needsYou.isNotEmpty()) add(context.getString(R.string.alerts_needs_you_line, needsYou.joinToString()))
            if (updated.isNotEmpty()) add(context.getString(R.string.alerts_updated_line, updated.joinToString()))
            if (ready.isNotEmpty()) add(context.getString(R.string.alerts_ready_line, ready.joinToString()))
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_UPDATES).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(ID, n)
    }

    companion object {
        const val CHANNEL = "updates"
        private const val ID = 1
    }
}
