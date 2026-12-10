package dev.expensetracker.reminder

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
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.MainActivity
import dev.expensetracker.R
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit

/** Daily "Any cash spends today?" notification. Tapping it opens the add-entry screen with Cash selected. */
class CashReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as ExpenseTrackerApp
        if (app.settings.reminderEnabled) CashReminder.show(applicationContext)
        return Result.success()
    }
}

object CashReminder {
    private const val CHANNEL = "cash-reminder"
    private const val WORK = "cash-reminder"
    const val EXTRA_ADD_CASH = "add_cash"
    /** Opens voice entry ("Speak" on the reminder). */
    const val EXTRA_VOICE = "voice_entry"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Daily cash reminder", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "Asks once a day if you spent any cash"
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    /**
     * Schedules the daily reminder at the time in settings. At app start ([replace] false) a
     * reminder already scheduled is kept; [replace] is for a change of time.
     */
    fun schedule(context: Context, replace: Boolean = false) {
        val app = context.applicationContext as ExpenseTrackerApp
        val wm = WorkManager.getInstance(context)
        if (!app.settings.reminderEnabled) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val minute = app.settings.reminderMinuteOfDay
        val target = LocalTime.of(minute / 60, minute % 60)
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(target)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val delay = Duration.between(now, next).toMillis()
        val req = PeriodicWorkRequestBuilder<CashReminderWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        val policy = if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
        wm.enqueueUniquePeriodicWork(WORK, policy, req)
    }

    fun show(context: Context) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ADD_CASH, true)
        }
        val pi = PendingIntent.getActivity(context, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Any cash spends today?")
            .setContentText("Tap to add cash expenses so your monthly total stays complete.")
            .setContentIntent(pi)
            .apply {
                // "Speak" opens voice entry, where the phone recognises speech offline.
                if (dev.expensetracker.ai.OnDeviceSpeech.isAvailable(context) &&
                    dev.expensetracker.ai.OnDeviceModel.status.value != dev.expensetracker.ai.AiStatus.UNAVAILABLE
                ) {
                    val voice = Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(EXTRA_VOICE, true)
                    }
                    val vpi = PendingIntent.getActivity(context, 2, voice, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    addAction(0, "Speak", vpi)
                }
            }
            .setAutoCancel(true)
            // On the lock screen, show only that there's a reminder, not the amounts.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("Expense Tracker")
                    .setContentText("You have a reminder")
                    .build(),
            )
            .build()
        NotificationManagerCompat.from(context).notify(1001, n)
    }
}
