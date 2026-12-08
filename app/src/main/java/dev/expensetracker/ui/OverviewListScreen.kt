package dev.expensetracker.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.parser.Bucket
import java.time.format.DateTimeFormatter

private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")

/**
 * The month's transactions behind one overview card, newest first, with the count and total.
 * It follows the overview live, so a transaction recategorised from here leaves the list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewListScreen(vm: MainViewModel, kind: OverviewList, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val overview by vm.overview.collectAsStateWithLifecycle()
    val items = overview.list(kind).sortedByDescending { it.txn.timestamp }
    val total = when (kind) {
        OverviewList.INCOME -> overview.totals.incomePaise
        OverviewList.SPENT -> overview.totals.spentPaise
        OverviewList.INVESTED -> overview.totals.investedPaise
        OverviewList.MOVED -> items.filter { !it.txn.isIncome }.sumOf { it.txn.amountPaise }
        OverviewList.CARD_BILLS -> overview.totals.cardBillPaise
    }
    val refunds = if (kind == OverviewList.SPENT) {
        items.filter { overview.buckets[it.txn.id] == Bucket.REFUND }.sumOf { it.txn.amountPaise }
    } else {
        0L
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(kind.title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding).testTag("overviewList"),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(MONTH.format(overview.month), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        if (kind == OverviewList.MOVED) "${items.size} transactions, ${formatPaise(total)} moved"
                        else if (kind == OverviewList.CARD_BILLS) "${overview.totals.cardBillCount} ${if (overview.totals.cardBillCount == 1) "bill" else "bills"}, ${formatPaise(total)} paid"
                        else "${items.size} ${if (items.size == 1) "transaction" else "transactions"}, ${formatPaise(total)}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val note = when {
                        kind == OverviewList.SPENT && refunds > 0 -> "After ${formatPaise(refunds)} of refunds and cashback. Investments are counted under Invested."
                        kind == OverviewList.SPENT -> "Investments are counted under Invested, not here."
                        kind == OverviewList.INVESTED -> "Investments, plus money put into accounts you marked as savings."
                        kind == OverviewList.MOVED -> "Money moving between your own accounts, and money lent or paid back. Not counted as income or spending. Tap one to fix it if it's marked wrongly."
                        kind == OverviewList.CARD_BILLS -> "Credit card bills paid from your bank accounts, and the cards' payment-received alerts. Not counted as spending: the card spends already are."
                        else -> "Refunds and cashback are not counted here; they reduce Spent."
                    }
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
            if (items.isEmpty()) {
                item {
                    Text(
                        "Nothing here this month.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(items, key = { it.txn.id }) { TxnRow(it) { onOpen(it.txn.id) } }
        }
    }
}
