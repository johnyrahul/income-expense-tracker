package dev.expensetracker.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Every Gmail sync runs here, as WorkManager work with a network constraint: Android gives running
 * jobs network access even when the screen is off, while the app's own process is cut off from
 * the network once it is in the background. Syncs started from the app (open, button, Connect)
 * are expedited and, where allowed, shown as a "Syncing Gmail" notification so a long first sync
 * isn't stopped halfway.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val app = applicationContext as ExpenseTrackerApp
        if (!app.settings.gmailCanSync) return@coroutineScope Result.success()
        // A sync already running reads every account asked for meanwhile, so a second one would
        // only wait for it (holding a wake lock) and then find nothing to do.
        if (GmailImporter.isSyncing && GmailImporter.queued.value.isEmpty()) return@coroutineScope Result.success()
        // The 2-hourly run skips itself when a sync (e.g. on app open) ran a short while ago.
        if (inputData.getBoolean(KEY_PERIODIC, false) &&
            System.currentTimeMillis() - app.settings.lastEmailCheckAt < RECENT_SYNC_MS
        ) {
            Log.i(TAG, "periodic sync skipped: Gmail was checked less than an hour ago")
            return@coroutineScope Result.success()
        }
        // Keep the notification's progress up to date. Starting a foreground service isn't
        // allowed from every state (e.g. a periodic run in the background); then the job runs
        // without one.
        val updates = launch {
            var shown = -1
            GmailImporter.progress.collect { p ->
                if (p == null) return@collect
                val step = if (p.total > 0) p.done * 20 / p.total else -1
                if (step != shown || shown == -1) {
                    shown = step
                    runCatching { setForeground(foregroundInfo(p)) }
                        .onFailure { Log.i(TAG, "no foreground notification: ${it.javaClass.simpleName}") }
                }
            }
        }
        val r = try {
            app.gmailImporter.sync()
        } finally {
            updates.cancel()
        }
        // A new statement may already be close to its due date.
        runCatching { dev.expensetracker.reminder.BillReminder.check(applicationContext) }
        // New spending may take a category close to or over its budget.
        runCatching { dev.expensetracker.reminder.BudgetReminder.check(applicationContext) }
        // A rejected password needs the user; the app shows a banner instead of retrying.
        if (r.error != null && !r.needsSignIn && runAttemptCount < 2) Result.retry() else Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(GmailImporter.Progress("Connecting to Gmail…"))

    private fun foregroundInfo(p: GmailImporter.Progress): ForegroundInfo {
        createChannel(applicationContext)
        val text = if (p.total > 0) "${p.stage}: ${"%,d".format(p.done)} of ${"%,d".format(p.total)}" else p.stage
        val n: Notification = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Syncing Gmail")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(p.total, p.done, p.total == 0)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, n)
        }
    }

    companion object {
        private const val TAG = "ExpenseTracker.Gmail"
        private const val PERIODIC = "sync-periodic"
        private const val NOW = "sync-now"
        private const val CHANNEL = "gmail-sync"
        private const val NOTIFICATION_ID = 2001
        private const val KEY_PERIODIC = "periodic"
        private val RECENT_SYNC_MS = TimeUnit.HOURS.toMillis(1)

        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(2, TimeUnit.HOURS)
                .setConstraints(network)
                .setInputData(androidx.work.workDataOf(KEY_PERIODIC to true))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** Syncs Gmail now (once there is a network). A sync already queued or running is kept. */
        fun runNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(network)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
        }

        private fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(CHANNEL, "Gmail sync", NotificationManager.IMPORTANCE_LOW)
                ch.description = "Shown while bank alert emails are being read"
                context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
            }
        }
    }
}
