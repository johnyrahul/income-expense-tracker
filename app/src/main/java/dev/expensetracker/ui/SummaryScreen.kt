package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.Ownership
import dev.expensetracker.parser.Bucket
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
    onOverviewList: (OverviewList) -> Unit,
) {
    val summary by vm.summary.collectAsStateWithLifecycle()
    val overview by vm.overview.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val filter by vm.accountFilter.collectAsStateWithLifecycle()
    val reviewCount by vm.reviewCount.collectAsStateWithLifecycle()
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    val unreviewedAccounts by vm.unreviewedAccounts.collectAsStateWithLifecycle()
    val budget by vm.budget.collectAsStateWithLifecycle()
    // Two tabs: the month's spending, and the credit card bills paid (kept apart: the card spends
    // they pay for were counted when they were made).
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Expense Tracker")
                        gmailSyncLine(gmail)?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("gmailSyncLine"),
                            )
                        }
                    }
                },
                actions = {
                    if (gmail.canSync) {
                        if (gmail.activity != null) {
                            CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
                        } else {
                            IconButton(onClick = vm::syncGmail, modifier = Modifier.testTag("syncGmail")) {
                                Icon(Icons.Default.Refresh, "Sync Gmail now")
                            }
                        }
                    }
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
            if (gmail.activity != null) {
                item {
                    // Live Gmail sync progress: a bar once the number of emails is known.
                    if (gmail.total > 0) {
                        LinearProgressIndicator(
                            progress = { gmail.done.toFloat() / gmail.total },
                            modifier = Modifier.fillMaxWidth().testTag("syncProgress"),
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("syncProgress"))
                    }
                }
            }
            item {
                TabRow(selectedTabIndex = tab) {
                    Tab(tab == 0, onClick = { tab = 0 }, text = { Text("Expenses") }, modifier = Modifier.testTag("tabExpenses"))
                    Tab(tab == 1, onClick = { tab = 1 }, text = { Text("Card bills") }, modifier = Modifier.testTag("tabCardBills"))
                }
            }
            item {
                MonthHeader(summary.month, vm::previousMonth, vm::nextMonth)
            }
            if (tab == 1) {
                cardBills(overview, onOpen)
                return@LazyColumn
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
            item { Totals(overview, onOverviewList) }
            if (overview.totals.movedCount > 0) {
                item {
                    OverviewLine("Self transfers & lending: ${overview.totals.movedCount} ${period(overview.month)}", "movedLine") {
                        onOverviewList(OverviewList.MOVED)
                    }
                }
            }
            if (budget.lines.isNotEmpty()) {
                item { BudgetBanner(budget, onBudget) }
            }
            if (gmail.anyNeedsSignIn) {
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
            val spending = summary.transactions.filter { overview.buckets[it.txn.id] != Bucket.CARD_BILL }
            if (spending.isEmpty()) {
                item {
                    Text(
                        "No transactions this month. Connect Gmail in Settings, or add one manually.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val byDay = spending.groupBy { it.txn.timestamp.toLocalDate() }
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

/** The Card bills tab: the month's credit card bill payments, by day, with their total. */
private fun androidx.compose.foundation.lazy.LazyListScope.cardBills(overview: Overview, onOpen: (Long) -> Unit) {
    val bills = overview.list(OverviewList.CARD_BILLS).sortedByDescending { it.txn.timestamp }
    item {
        Column(Modifier.padding(16.dp).testTag("cardBillsTotal")) {
            val n = overview.totals.cardBillCount
            Text(
                "${formatPaise(overview.totals.cardBillPaise)} paid" + if (n > 0) " ($n ${if (n == 1) "bill" else "bills"})" else "",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Credit card bills paid ${period(overview.month)}, and the cards' payment-received alerts. " +
                    "Not counted as spending: the card spends they pay for already are.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
    }
    if (bills.isEmpty()) {
        item {
            Text("No card bills paid this month.", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    bills.groupBy { it.txn.timestamp.toLocalDate() }.forEach { (day, list) ->
        item(key = "cb-$day") {
            Text(
                formatDay(day),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
            )
        }
        items(list, key = { "cb-" + it.txn.id }) { TxnRow(it) { onOpen(it.txn.id) } }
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
private fun Totals(o: Overview, onOpen: (OverviewList) -> Unit) {
    val t = o.totals
    val vs = compareLabel(o)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TotalCard(
                "Income", t.incomePaise, IncomeColor, o.incomeChange, vs, upIsGood = true,
                modifier = Modifier.weight(1f).testTag("cardIncome"), onClick = { onOpen(OverviewList.INCOME) },
            )
            TotalCard(
                "Spent", t.spentPaise, ExpenseColor, o.spentChange, vs, upIsGood = false,
                modifier = Modifier.weight(1f).testTag("cardSpent"), onClick = { onOpen(OverviewList.SPENT) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TotalCard(
                "Invested", t.investedPaise, InvestedColor, o.investedChange, vs, upIsGood = true,
                modifier = Modifier.weight(1f).testTag("cardInvested"), onClick = { onOpen(OverviewList.INVESTED) },
            )
            TotalCard(
                "Left over", t.leftOverPaise, if (t.leftOverPaise >= 0) IncomeColor else ExpenseColor, o.leftOverChange, vs,
                upIsGood = true, modifier = Modifier.weight(1f), onClick = null,
            )
        }
        o.salaryDueDay?.let { day ->
            Text(
                "No salary yet this month. It usually arrives around the ${dev.expensetracker.parser.MonthOverview.ordinal(day)}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "vs Nov", or "vs 1–5 Nov" while the month is still in progress. */
private fun compareLabel(o: Overview): String {
    val short = o.previous.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
    val today = java.time.LocalDate.now()
    val inProgress = YearMonth.from(today) == o.month && today.dayOfMonth < o.month.lengthOfMonth()
    if (!inProgress) return "vs $short"
    val lastDay = minOf(today.dayOfMonth, o.previous.lengthOfMonth())
    return if (lastDay == 1) "vs 1 $short" else "vs 1–$lastDay $short"
}

@Composable
private fun TotalCard(
    label: String,
    paise: Long,
    color: Color,
    change: Int?,
    vs: String,
    upIsGood: Boolean,
    modifier: Modifier,
    onClick: (() -> Unit)?,
) {
    Card(if (onClick != null) modifier.clickable(onClick = onClick) else modifier) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (onClick != null) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight, null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.height(16.dp),
                    )
                }
            }
            Text(
                (if (paise < 0) "−" else "") + formatPaise(kotlin.math.abs(paise)),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
            if (change != null) {
                val good = if (change == 0) null else (change > 0) == upIsGood
                Text(
                    (if (change > 0) "▲ " else if (change < 0) "▼ " else "") + "${kotlin.math.abs(change)}% $vs",
                    style = MaterialTheme.typography.labelSmall,
                    color = when (good) {
                        true -> IncomeColor
                        false -> ExpenseColor
                        null -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                )
            } else {
                Text(" ", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun period(month: YearMonth) =
    if (month == YearMonth.now()) "this month" else "in " + month.month.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())

/** A tappable line under the totals that opens one overview list. */
@Composable
private fun OverviewLine(text: String, tag: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
                "Gmail login failed",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                "New bank emails aren't being read. Tap to enter a new app password in Settings.",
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

/** Under the title: when Gmail was last checked, or that it's being checked now. */
private fun gmailSyncLine(g: MainViewModel.GmailUi): String? = when {
    !g.canSync -> null
    g.activity != null -> g.activity
    g.lastCheckAt > 0 -> "Gmail synced ${formatWhen(g.lastCheckAt)}"
    else -> "Gmail not synced yet"
}
