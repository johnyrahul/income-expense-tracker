package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.Ownership
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private val MONTH_FMT = DateTimeFormatter.ofPattern("MMMM yyyy")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SummaryScreen(
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    onOpen: (Long) -> Unit,
    onAdd: () -> Unit,
    onReview: () -> Unit,
    onSettings: () -> Unit,
    onAccounts: () -> Unit,
    onBudget: () -> Unit,
) {
    val summary by vm.summary.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val filter by vm.accountFilter.collectAsStateWithLifecycle()
    val reviewCount by vm.reviewCount.collectAsStateWithLifecycle()
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    val unreviewedAccounts by vm.unreviewedAccounts.collectAsStateWithLifecycle()
    val budget by vm.budget.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Expense Tracker") },
                actions = {
                    IconButton(onClick = onBudget) { Icon(Icons.Default.Savings, "Budget") }
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onAdd, modifier = Modifier.testTag("add"), icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add") })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item {
                MonthHeader(summary.month, vm::previousMonth, vm::nextMonth)
            }
            item {
                val all = listOf<Account?>(null) + accounts.filter { it.ownership != Ownership.NOT_MINE }
                Picker(
                    label = "Account",
                    selected = accounts.firstOrNull { it.id == filter },
                    options = all,
                    display = { it?.name ?: "All accounts" },
                    onSelect = { vm.setAccountFilter(it?.id) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            item { Totals(summary) }
            if (budget.lines.isNotEmpty()) {
                item { BudgetBanner(budget, onBudget) }
            }
            if (gmail.needsSignIn && gmail.email.isNotBlank()) {
                item { SignInBanner(onSettings) }
            }
            if (unreviewedAccounts > 0) {
                item { AccountsBanner(unreviewedAccounts, onAccounts) }
            }
            if (reviewCount > 0) {
                item { ReviewBanner(reviewCount, onReview) }
            }
            if (summary.byCategory.isNotEmpty()) {
                item { SectionTitle("Spending by category") }
                items(summary.byCategory, key = { "c-" + it.category }) { c ->
                    CategoryBar(c, summary.expensePaise)
                }
            }
            item { SectionTitle("Transactions") }
            if (summary.transactions.isEmpty()) {
                item {
                    Text(
                        "No transactions this month. Allow SMS access in Settings, or add one manually.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val byDay = summary.transactions.groupBy { it.txn.timestamp.toLocalDate() }
            byDay.forEach { (day, list) ->
                item(key = "d-$day") {
                    Text(
                        formatDay(day),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(list, key = { it.txn.id }) { TxnRow(it) { onOpen(it.txn.id) } }
            }
        }
    }
}

@Composable
internal fun MonthHeader(month: YearMonth, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrev) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous month") }
        Text(
            MONTH_FMT.format(month),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        IconButton(onClick = onNext, enabled = month < YearMonth.now()) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next month")
        }
    }
}

@Composable
private fun Totals(s: MonthSummary) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TotalCard("Income", s.incomePaise, IncomeColor, Modifier.weight(1f))
        TotalCard("Spent", s.expensePaise, ExpenseColor, Modifier.weight(1f))
        TotalCard("Net", s.netPaise, if (s.netPaise >= 0) IncomeColor else ExpenseColor, Modifier.weight(1f))
    }
}

@Composable
private fun TotalCard(label: String, paise: Long, color: Color, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                (if (paise < 0) "−" else "") + formatPaise(kotlin.math.abs(paise)),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ReviewBanner(count: Int, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Flag, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.padding(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (count == 1) "1 transaction needs your review" else "$count transactions need your review",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Text(
                    "I wasn't sure of the category. Tap to confirm or fix.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
        }
    }
}

@Composable
private fun BudgetBanner(b: BudgetMonth, onClick: () -> Unit) {
    val over = b.overCount
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (over > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Budget: ${formatPaise(b.spentInBudgetPaise)} of ${formatPaise(b.limitPaise)}",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                if (over == 0) "Within budget so far. Tap for details." else "Over budget on $over ${if (over == 1) "head" else "heads"}. Tap for details.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun AccountsBanner(count: Int, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onClick)
            .testTag("accountsBanner"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                if (count == 1) "1 account found in your messages" else "$count accounts found in your messages",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                "Tap to mark which ones are yours. Others are left out of your totals.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun SignInBanner(onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                "Gmail sign-in expired",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                "New bank emails aren't being read. Tap to sign in again in Settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Column {
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp))
    }
}

@Composable
private fun CategoryBar(c: CategoryTotal, total: Long) {
    val fraction = if (total > 0) c.totalPaise.toFloat() / total else 0f
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row {
            Text(c.category, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(formatPaise(c.totalPaise), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}
