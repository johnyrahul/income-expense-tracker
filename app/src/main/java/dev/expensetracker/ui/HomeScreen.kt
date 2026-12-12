package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Savings
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import dev.expensetracker.ui.theme.LocalMoneyColors
import dev.expensetracker.ui.theme.categoryColor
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
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.Card
import androidx.compose.material3.Surface
import androidx.compose.ui.text.style.TextOverflow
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

/**
 * The main screen: one selected month shared by four bottom tabs (Overview, Categories,
 * Transactions, Budget). Settings and Accounts open from the gear.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainViewModel,
    snackbar: SnackbarHostState,
    onOpen: (Long) -> Unit,
    onAdd: () -> Unit,
    onReview: () -> Unit,
    onSettings: () -> Unit,
    onCardBills: () -> Unit = {},
    onAsk: () -> Unit = {},
) {
    val tab by vm.tab.collectAsStateWithLifecycle()
    val month by vm.month.collectAsStateWithLifecycle()
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    // Back from another tab returns to Overview before leaving the app.
    BackHandler(enabled = tab != HomeTab.OVERVIEW) { vm.showTab(HomeTab.OVERVIEW) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            when (tab) {
                                HomeTab.OVERVIEW -> "Expense Tracker"
                                HomeTab.CATEGORIES -> "Spending by category"
                                HomeTab.TRANSACTIONS -> "Transactions"
                                HomeTab.BUDGET -> "Budget"
                            },
                        )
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
                    IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == HomeTab.OVERVIEW,
                    onClick = { vm.showTab(HomeTab.OVERVIEW) },
                    icon = { Icon(Icons.Default.Home, null) },
                    label = { Text("Overview") },
                    modifier = Modifier.testTag("tabOverview"),
                )
                NavigationBarItem(
                    selected = tab == HomeTab.CATEGORIES,
                    onClick = { vm.showTab(HomeTab.CATEGORIES) },
                    icon = { Icon(Icons.Default.PieChart, null) },
                    label = { Text("Categories") },
                    modifier = Modifier.testTag("tabCategories"),
                )
                NavigationBarItem(
                    selected = tab == HomeTab.TRANSACTIONS,
                    onClick = { vm.showTab(HomeTab.TRANSACTIONS) },
                    icon = { Icon(Icons.AutoMirrored.Filled.List, null) },
                    label = { Text("Transactions") },
                    modifier = Modifier.testTag("tabTransactions"),
                )
                NavigationBarItem(
                    selected = tab == HomeTab.BUDGET,
                    onClick = { vm.showTab(HomeTab.BUDGET) },
                    icon = { Icon(Icons.Default.Savings, null) },
                    label = { Text("Budget") },
                    modifier = Modifier.testTag("tabBudget"),
                )
            }
        },
        floatingActionButton = {
            if (tab == HomeTab.TRANSACTIONS) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    modifier = Modifier.testTag("add"),
                    icon = { Icon(Icons.Default.Add, null) },
                    text = { Text("Add") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().screenContent(padding)) {
            if (gmail.activity != null) {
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
            MonthHeader(month, vm::previousMonth, vm::nextMonth)
            when (tab) {
                HomeTab.OVERVIEW -> OverviewTab(vm, onSettings, onCardBills, onAsk)
                HomeTab.CATEGORIES -> CategoriesTab(vm)
                HomeTab.TRANSACTIONS -> TransactionsTab(vm, onOpen, onReview)
                HomeTab.BUDGET -> BudgetTab(vm)
            }
        }
    }
}

@Composable
private fun OverviewTab(vm: MainViewModel, onSettings: () -> Unit, onCardBills: () -> Unit, onAsk: () -> Unit) {
    val monthBills by vm.monthBills.collectAsStateWithLifecycle()
    val summary by vm.summary.collectAsStateWithLifecycle()
    val overview by vm.overview.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    val filter by vm.accountFilter.collectAsStateWithLifecycle()
    val reviewCount by vm.reviewCount.collectAsStateWithLifecycle()
    val gmail by vm.gmail.collectAsStateWithLifecycle()
    val budget by vm.budget.collectAsStateWithLifecycle()
    val showAsk = aiShown(vm)

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("overviewTab"),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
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
        item { Totals(overview) { vm.openTransactions(it) } }
        if (showAsk) item { AskBox(onAsk) }
        val moved = overview.totals.movedCount + overview.totals.cardBillCount
        if (moved > 0) {
            item {
                OverviewLine("Transfers & card bills: $moved ${period(overview.month)}", "transfersLine") {
                    vm.openTransactions(TxnFilter.TRANSFERS)
                }
            }
        }
        billsLine(monthBills)?.let { line ->
            item { OverviewLine(line, "cardBillsLine", onCardBills) }
        }
        if (gmail.anyNeedsSignIn) {
            item { SignInBanner(onSettings) }
        }
        if (reviewCount > 0) {
            item { ReviewBanner(reviewCount, period(overview.month)) { vm.openTransactions(TxnFilter.REVIEW) } }
        }
        if (budget.lines.isNotEmpty()) {
            item { BudgetBanner(budget) { vm.showBudgetHistory(false); vm.showTab(HomeTab.BUDGET) } }
        }
        val byAccount = overview.spentByAccount
        if (!byAccount.isEmpty) {
            item { SpentByAccountCard(byAccount, vm) }
        }
        val byPlatform = overview.investedByPlatform
        if (byPlatform.isNotEmpty()) {
            item { InvestedByPlatformCard(byPlatform, overview.totals.investedPaise, vm) }
        }
        if (summary.byCategory.isNotEmpty()) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Top spending", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.showTab(HomeTab.CATEGORIES) }, modifier = Modifier.testTag("seeAllCategories")) {
                        Text("See all")
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    summary.byCategory.take(3).forEachIndexed { i, c ->
                        if (i > 0) HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.openTransactions(TxnFilter.SPENT, c.category) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(categoryColor(c.category)))
                            Spacer(Modifier.width(10.dp))
                            Text(c.category, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(formatPaise(c.totalPaise), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        } else if (overview.transactions.isEmpty()) {
            item {
                Text(
                    "No transactions this month. Connect Gmail in Settings, or add one from the Transactions tab.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Every spending category of the month, with its share and budget status. */
@Composable
private fun CategoriesTab(vm: MainViewModel) {
    val summary by vm.summary.collectAsStateWithLifecycle()
    val budget by vm.budget.collectAsStateWithLifecycle()
    val cats = summary.byCategory
    val total = cats.sumOf { it.totalPaise }
    val biggest = cats.maxOfOrNull { it.totalPaise } ?: 0

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("categoriesTab"),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("categoriesTotal")) {
                Text(
                    if (summary.month == YearMonth.now()) "Spent this month" else "Spent in ${MONTH_FMT.format(summary.month)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(formatPaise(total), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                if (total > 0) {
                    // One strip split by category share; small ones merge into the last colour.
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp).height(10.dp).clip(RoundedCornerShape(5.dp))) {
                        cats.forEachIndexed { i, c ->
                            val share = c.totalPaise.toFloat() / total
                            if (share > 0f) Box(Modifier.weight(share).fillMaxHeight().background(categoryColor(c.category)))
                        }
                    }
                }
            }
        }
        if (cats.isEmpty()) {
            item {
                Text("No spending this month.", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        itemsIndexed(cats, key = { _, c -> "cat-" + c.category }) { i, c ->
            val line = budget.lines.firstOrNull { it.category == c.category }
            val limit = line?.limitPaise
            val over = limit != null && c.totalPaise > limit
            val note = when {
                limit == null -> "${if (total > 0) (c.totalPaise * 100 / total) else 0}% of spending"
                over -> "Over budget by ${formatPaise(c.totalPaise - limit)} (budget ${formatPaise(limit)})"
                else -> "${formatPaise(limit - c.totalPaise)} left of ${formatPaise(limit)} budget"
            }
            Column(
                Modifier.fillMaxWidth().clickable { vm.openTransactions(TxnFilter.SPENT, c.category) }
                    .padding(horizontal = 16.dp, vertical = 10.dp).testTag("categoryRow$i"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(categoryColor(c.category)))
                    Spacer(Modifier.width(10.dp))
                    Text(c.category, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(formatPaise(c.totalPaise), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                }
                Box(
                    Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    val fraction = if (biggest > 0) c.totalPaise.toFloat() / biggest else 0f
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(categoryColor(c.category)))
                }
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (over) LocalMoneyColors.current.warn else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            HorizontalDivider()
        }
        // Budgets for categories with no spending yet this month.
        val unspent = budget.lines.filter { l -> l.limitPaise != null && cats.none { it.category == l.category } }
        if (unspent.isNotEmpty()) {
            item {
                Text(
                    "Nothing spent yet: " + unspent.joinToString { "${it.category} (budget ${formatPaise(it.limitPaise!!)})" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

/** Search, filter chips and the filtered transactions, grouped by day. */
@Composable
private fun TransactionsTab(vm: MainViewModel, onOpen: (Long) -> Unit, onReview: () -> Unit) {
    val view by vm.transactions.collectAsStateWithLifecycle()
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("txnList"),
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        item {
            OutlinedTextField(
                value = view.query,
                onValueChange = vm::setTxnQuery,
                placeholder = { Text("Search payee, amount, note") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (view.query.isNotEmpty()) {
                        IconButton(onClick = { vm.setTxnQuery("") }) { Icon(Icons.Default.Close, "Clear search") }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("txnSearch"),
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TxnFilter.entries.forEach { f ->
                    FilterChip(
                        selected = view.filter == f,
                        onClick = { vm.setTxnFilter(f) },
                        label = { Text(f.label) },
                        modifier = Modifier.testTag(f.tag),
                    )
                }
            }
        }
        if (view.filter == TxnFilter.SPENT) {
            item {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Paid with", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PaidWith.entries.forEach { p ->
                        FilterChip(
                            selected = view.paidWith == p && view.account == null,
                            onClick = { vm.setPaidWith(p) },
                            label = { Text(p.label) },
                            modifier = Modifier.testTag(p.tag),
                        )
                    }
                }
            }
        }
        view.account?.let { a ->
            item {
                InputChip(
                    selected = true,
                    onClick = vm::clearTxnAccount,
                    label = { Text("Paid with: ${a.name}") },
                    trailingIcon = { Icon(Icons.Default.Close, "Remove account filter", Modifier.size(16.dp)) },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("accountChip"),
                )
            }
        }
        view.platform?.let { p ->
            item {
                InputChip(
                    selected = true,
                    onClick = vm::clearTxnPlatform,
                    label = { Text("Platform: $p") },
                    trailingIcon = { Icon(Icons.Default.Close, "Remove platform filter", Modifier.size(16.dp)) },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("platformChip"),
                )
            }
        }
        view.category?.let { c ->
            item {
                InputChip(
                    selected = true,
                    onClick = { vm.setTxnCategory(null) },
                    label = { Text("Category: $c") },
                    trailingIcon = { Icon(Icons.Default.Close, "Remove category filter", Modifier.size(16.dp)) },
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("categoryChip"),
                )
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("txnSummary")) {
                val n = view.items.size
                val count = "$n ${if (n == 1) "transaction" else "transactions"}"
                val money = when {
                    view.filter == TxnFilter.SPENT || view.filter == TxnFilter.INVESTED -> formatPaise(view.outPaise)
                    view.filter == TxnFilter.INCOME -> formatPaise(view.inPaise)
                    view.inPaise == 0L -> "${formatPaise(view.outPaise)} out"
                    view.outPaise == 0L -> "${formatPaise(view.inPaise)} in"
                    else -> "${formatPaise(view.outPaise)} out · ${formatPaise(view.inPaise)} in"
                }
                Text("$count, $money", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                filterNote(view)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (view.filter == TxnFilter.REVIEW && view.items.isNotEmpty()) {
                    TextButton(onClick = onReview, modifier = Modifier.testTag("reviewOneByOne")) { Text("Review them one by one") }
                }
            }
            HorizontalDivider()
        }
        if (view.items.isEmpty()) {
            item {
                Text(
                    if (view.filter == TxnFilter.REVIEW) "All caught up. Nothing to review." else "Nothing here this month.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        view.items.groupBy { it.txn.timestamp.toLocalDate() }.forEach { (day, list) ->
            item(key = "d-$day") {
                Text(
                    formatDay(day),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            items(list, key = { it.txn.id }) { TxnRow(it, showPaidWith = view.filter == TxnFilter.SPENT) { onOpen(it.txn.id) } }
        }
    }
}

/** What a filter counts, so the totals match the Overview cards. */
private fun filterNote(v: TxnListView): String? = when (v.filter) {
    TxnFilter.SPENT -> when {
        v.category != null || v.query.isNotBlank() -> null
        v.paidWith != PaidWith.ALL || v.account != null -> "After refunds and cashback."
        else -> "After refunds and cashback. Investments are under Invested."
    }
    TxnFilter.INCOME -> "Salary, dividends and interest, plus credits you tagged yourself. Other money received is under Transfers; refunds and cashback reduce Spent."
    TxnFilter.INVESTED -> "Investments, plus money put into accounts you marked as savings."
    TxnFilter.TRANSFERS -> "Between your own accounts, money lent or paid back, credit card bills, and money received that isn't salary or a dividend. Not counted as income or spending."
    TxnFilter.REVIEW -> "Only the month shown above. Tap one to set its category."
    TxnFilter.ALL -> null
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
private fun Totals(o: Overview, onOpen: (TxnFilter) -> Unit) {
    val t = o.totals
    val vs = compareLabel(o)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TotalCard(
                "Income", t.incomePaise, IncomeColor, o.incomeChange, vs, upIsGood = true,
                modifier = Modifier.weight(1f).testTag("cardIncome"), onClick = { onOpen(TxnFilter.INCOME) },
            )
            TotalCard(
                "Spent", t.spentPaise, ExpenseColor, o.spentChange, vs, upIsGood = false,
                modifier = Modifier.weight(1f).testTag("cardSpent"), onClick = { onOpen(TxnFilter.SPENT) },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TotalCard(
                "Invested", t.investedPaise, InvestedColor, o.investedChange, vs, upIsGood = true,
                modifier = Modifier.weight(1f).testTag("cardInvested"), onClick = { onOpen(TxnFilter.INVESTED) },
            )
            // Until this month's salary arrives, left over would only be a misleading negative.
            val waiting = o.salaryDueDay != null
            TotalCard(
                "Left over", t.leftOverPaise, if (t.leftOverPaise >= 0) IncomeColor else ExpenseColor, o.leftOverChange, vs,
                upIsGood = true, modifier = Modifier.weight(1f).testTag("cardLeftOver"), onClick = null,
                valueText = if (waiting) "—" else null,
                note = if (waiting) "Shown once salary arrives" else null,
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
internal fun compareLabel(o: Overview): String {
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
    valueText: String? = null,
    note: String? = null,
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
                valueText ?: ((if (paise < 0) "−" else "") + formatPaise(kotlin.math.abs(paise))),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (valueText != null) MaterialTheme.colorScheme.onSurfaceVariant else color,
                maxLines = 1,
            )
            if (note != null) {
                Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            } else if (change != null) {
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
private fun ReviewBanner(count: Int, period: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable(onClick = onClick)
            .testTag("reviewBanner"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Flag, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.padding(6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (count == 1) "1 transaction $period needs your review" else "$count transactions $period need your review",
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = onClick).testTag("budgetBanner"),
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
                if (over == 0) "Within budget so far. Tap for details." else "Over budget in $over ${if (over == 1) "category" else "categories"}. Tap for details.",
                style = MaterialTheme.typography.bodySmall,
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

/** Under the title: when Gmail was last checked, or that it's being checked now. */
private fun gmailSyncLine(g: MainViewModel.GmailUi): String? = when {
    !g.canSync -> null
    g.activity != null -> g.activity
    g.lastCheckAt > 0 -> "Gmail synced ${formatWhen(g.lastCheckAt)}"
    else -> "Gmail not synced yet"
}

/** The Overview's "Spent by card & account": credit cards, then bank accounts, then the rest. */
@Composable
private fun SpentByAccountCard(s: SpendByAccount, vm: MainViewModel) {
    val total = s.totalPaise
    val max = (s.cards + s.banks + s.other).maxOf { it.paise }
    val money = LocalMoneyColors.current
    BreakdownCard("Spent by card & account", total, ExpenseColor, "spentByAccount") {
        if (s.cards.isNotEmpty()) {
            GroupHeader("Credit cards", s.cardsPaise, total, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer) {
                vm.openSpentPaidWith(PaidWith.CARD)
            }
            s.cards.forEach { l -> BreakdownLine(l.name, l.paise, max, MaterialTheme.colorScheme.tertiary) { vm.openSpentFor(l) } }
        }
        if (s.banks.isNotEmpty()) {
            GroupHeader("Bank accounts", s.banksPaise, total, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer) {
                vm.openSpentPaidWith(PaidWith.BANK)
            }
            s.banks.forEach { l -> BreakdownLine(l.name, l.paise, max, MaterialTheme.colorScheme.primary) { vm.openSpentFor(l) } }
        }
        if (s.other.isNotEmpty()) {
            if (s.cards.isNotEmpty() || s.banks.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 4.dp))
            s.other.forEach { l ->
                BreakdownLine(l.name, l.paise, max, money.spend.copy(alpha = 0.5f), onClick = l.accountId?.let { { vm.openSpentFor(l) } })
            }
        }
    }
}

/** The Overview's "Invested by platform" (Paytm Money, Groww, …, a savings account, or direct). */
@Composable
private fun InvestedByPlatformCard(lines: List<LabelTotal>, total: Long, vm: MainViewModel) {
    val max = lines.maxOf { it.paise }
    BreakdownCard("Invested by platform", total, InvestedColor, "investedByPlatform") {
        lines.forEach { l -> BreakdownLine(l.name, l.paise, max, InvestedColor) { vm.openInvestedOn(l.name) } }
    }
}

@Composable
private fun BreakdownCard(title: String, total: Long, totalColor: Color, tag: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(formatPaise(total), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = totalColor)
            }
            content()
        }
    }
}

@Composable
private fun GroupHeader(label: String, paise: Long, total: Long, bg: Color, fg: Color, onClick: () -> Unit) {
    val pct = if (total > 0) Math.round(paise * 100.0 / total) else 0L
    Surface(color = bg, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = fg, modifier = Modifier.weight(1f))
            Text("${formatPaise(paise)} · $pct%", style = MaterialTheme.typography.labelLarge, color = fg)
        }
    }
}

@Composable
private fun BreakdownLine(name: String, paise: Long, max: Long, barColor: Color, onClick: (() -> Unit)?) {
    val m = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Column(m.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(formatPaise(paise), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(barColor.copy(alpha = 0.15f))) {
            val f = if (max > 0) (paise.toFloat() / max).coerceIn(0.02f, 1f) else 0f
            Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(barColor))
        }
    }
}
