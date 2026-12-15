package sk.libreta.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Reminds the driver on their phone to end a shift that has been running for [Shift.OVERDUE_MINUTES], then twice more.
 * The driver screen schedules it whenever it sees an open shift and cancels it when there is none. The start is kept on
 * the phone, because Android forgets alarms when the phone restarts.
 */
class ShiftReminder : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val start = prefs(context).getString(KEY_START, null)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: return
        schedule(context, start) // the next one
        if (intent.action != null) return // the phone restarted or the app was updated, not the alarm
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Pripomienky smien", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, StartActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_truck)
            .setContentTitle("Nezabudol si ukončiť smenu?")
            .setContentText("Smena beží už ${Duration.between(start, LocalDateTime.now()).toHours()} hodín. Ukonči ju v Librete.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "shift_reminders"
        private const val NOTIFICATION_ID = 1

        private fun pending(context: Context) = PendingIntent.getBroadcast(
            context, 0, Intent(context, ShiftReminder::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        private const val KEY_START = "start"
        private const val TIMES = 3
        private const val REPEAT_MINUTES = 2 * 60L

        private fun prefs(context: Context) = context.getSharedPreferences("reminder", Context.MODE_PRIVATE)

        /** When to remind next of a shift started at [start]; null after the last time. */
        fun next(start: LocalDateTime, now: LocalDateTime): LocalDateTime? =
            (0 until TIMES).map { start.plusMinutes(Shift.OVERDUE_MINUTES + it * REPEAT_MINUTES) }.firstOrNull { it.isAfter(now) }

        fun schedule(context: Context, start: LocalDateTime) {
            prefs(context).edit().putString(KEY_START, start.toString()).apply()
            val alarms = context.getSystemService(AlarmManager::class.java)
            val at = next(start, LocalDateTime.now()) ?: return alarms.cancel(pending(context))
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pending(context))
        }

        fun cancel(context: Context) {
            prefs(context).edit().clear().apply()
            context.getSystemService(AlarmManager::class.java).cancel(pending(context))
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }
}
