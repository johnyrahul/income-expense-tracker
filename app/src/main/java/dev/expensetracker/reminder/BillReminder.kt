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
import dev.expensetracker.data.CardBill
import dev.expensetracker.data.CardBillBuilder
import dev.expensetracker.ui.formatPaise
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/** Checks unpaid card bills a few times a day and reminds 3 days before and on the due day. */
class BillReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        BillReminder.check(applicationContext)
        // Manual and cash entries count towards budgets too.
        runCatching { BudgetReminder.check(applicationContext) }
        return Result.success()
    }
}

object BillReminder {
    private const val CHANNEL = "card-bills"
    private const val WORK = "card-bill-reminder"
    const val EXTRA_OPEN_BILLS = "open_card_bills"
    private val DAY = DateTimeFormatter.ofPattern("d MMM")

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Card bill reminders", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "Reminds you of unpaid credit card bills before they're due"
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<BillReminderWorker>(6, TimeUnit.HOURS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Sends the reminders that are due; each bill gets each one at most once. */
    suspend fun check(context: Context) {
        val app = context.applicationContext as ExpenseTrackerApp
        if (!app.settings.billRemindersEnabled) return
        val repo = app.repository
        val today = LocalDate.now()
        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(CardBillBuilder.PAYMENT_LOOKBACK_DAYS)
        val bills = CardBillBuilder.build(repo.getStatements(), repo.getCardPayments(since), repo.getAllAccounts(), today)
        for (bill in bills) {
            val due = bill.dueDate ?: continue
            if (bill.isSettled || due.isBefore(today.minusDays(1))) continue
            val s = bill.statement
            when {
                !today.isBefore(due) && !s.notifiedDue -> {
                    if (show(context, bill, "${bill.cardName} bill is due today")) repo.markStatementNotified(s.id, before = false)
                }
                !today.isBefore(due.minusDays(3)) && today.isBefore(due) && !s.notifiedBefore -> {
                    if (show(context, bill, "${bill.cardName} bill is due on ${DAY.format(due)}")) repo.markStatementNotified(s.id, before = true)
                }
            }
        }
    }

    private fun show(context: Context, bill: CardBill, title: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_BILLS, true)
        }
        val pi = PendingIntent.getActivity(context, 2, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = when {
            bill.total == null -> "Statement is out. Tap to see it."
            bill.paidPaise > 0 -> "${formatPaise(bill.leftPaise)} left to pay of ${formatPaise(bill.total!!)}"
            else -> "${formatPaise(bill.total!!)} to pay"
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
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
        NotificationManagerCompat.from(context).notify(2000 + bill.statement.id.toInt(), n)
        return true
    }
}
