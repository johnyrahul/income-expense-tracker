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
import dev.expensetracker.ExpenseTrackerApp
import dev.expensetracker.MainActivity
import dev.expensetracker.R
import dev.expensetracker.ui.BudgetLine
import dev.expensetracker.ui.Budgets
import dev.expensetracker.ui.formatPaise
import kotlinx.coroutines.flow.first
import java.time.YearMonth

/**
 * Tells the user when a category reaches 80% of this month's limit and when it goes over, once
 * each per category per month. Checked after each Gmail sync and with the bill reminders.
 */
object BudgetReminder {
    private const val CHANNEL = "budgets"
    const val EXTRA_OPEN_BUDGET = "open_budget"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL, "Budget alerts", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "When a category gets close to or goes over its monthly limit"
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    suspend fun check(context: Context) {
        val app = context.applicationContext as ExpenseTrackerApp
        val settings = app.settings
        if (!settings.budgetAlertsEnabled) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val month = YearMonth.now()
        val b = Budgets.month(month, app.repository.month(month).first(), app.repository.budgets.first())
        // Keep only this month's keys; older months can't alert again.
        val sent = settings.budgetAlertsSent.filter { it.startsWith("$month|") }.toMutableSet()
        for ((line, alert) in Budgets.alertsToSend(b, sent)) {
            show(context, line, alert)
            sent += Budgets.alertKey(month, line.category, alert)
            // Going over also covers "close": no 80% alert after it.
            if (alert == Budgets.Alert.OVER) sent += Budgets.alertKey(month, line.category, Budgets.Alert.CLOSE)
        }
        settings.budgetAlertsSent = sent
    }

    private fun show(context: Context, line: BudgetLine, alert: Budgets.Alert) {
        val limit = line.limitPaise ?: return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_BUDGET, true)
        }
        val pi = PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val (title, text) = when (alert) {
            Budgets.Alert.OVER -> "${line.category} is over budget" to
                "${formatPaise(line.spentPaise)} spent of ${formatPaise(limit)}, ${formatPaise(line.overPaise)} over"
            Budgets.Alert.CLOSE -> "${line.category} is close to its limit" to
                "${formatPaise(line.spentPaise)} spent of ${formatPaise(limit)}, ${formatPaise(-line.overPaise)} left"
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle("Expense Tracker")
                    .setContentText("You have a budget alert")
                    .build(),
            )
            .build()
        NotificationManagerCompat.from(context).notify(("budget-" + line.category).hashCode(), n)
    }
}
