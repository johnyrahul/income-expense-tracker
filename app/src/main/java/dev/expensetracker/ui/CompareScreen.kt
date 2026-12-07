package dev.expensetracker.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.TxnWithAccount

/**
 * Compares the transactions imported from SMS (before SMS reading was turned off) with what
 * Gmail found, month by month: in both, only in SMS (Gmail missed or hasn't got them), and only
 * in Gmail (SMS missed them). Tap a group to see its transactions; tap one to open it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompareScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val compare by vm.sourceCompare.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableStateOf(CompareGroup.SMS_ONLY) }
    val stoppedAt = vm.settings.smsStoppedAt
    val items = compare.list(selected)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SMS vs Gmail") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding).testTag("compareList"),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item { MonthHeader(compare.month, vm::previousMonth, vm::nextMonth) }
            item {
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Hint(
                        "Your SMS transactions are kept. Gmail alerts for the same payment are matched to them, so each payment is counted once.",
                    )
                    if (stoppedAt > 0) {
                        Hint("SMS reading stopped on ${formatDay(stoppedAt.toLocalDate())}. After that, everything comes from Gmail.")
                    }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompareGroup.entries.forEach { g ->
                        GroupCard(g, compare.list(g), g == selected, Modifier.weight(1f)) { selected = g }
                    }
                }
            }
            item { Summary(compare) }
            if (compare.byAccount.isNotEmpty()) {
                item { AccountTable(compare.byAccount) }
            }
            item {
                HorizontalDivider()
                Text(
                    "${selected.title}: ${items.size}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
                )
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Hint(
                        when (selected) {
                            CompareGroup.BOTH -> "SMS and Gmail both reported these."
                            CompareGroup.SMS_ONLY -> "Only an SMS reported these. Gmail missed them, or your bank doesn't email for them."
                            CompareGroup.GMAIL_ONLY -> "Only Gmail reported these: SMS missed them (or they're after SMS was turned off)."
                        },
                    )
                }
            }
            if (items.isEmpty()) {
                item {
                    Text(
                        "None this month.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(items, key = { it.txn.id }) { TxnRow(it) { onOpen(it.txn.id) } }
        }
    }
}

@Composable
private fun GroupCard(group: CompareGroup, items: List<TxnWithAccount>, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Card(
        modifier = modifier.clickable(onClick = onClick).testTag("compare_${group.name}"),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Text(group.title, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            Text("${items.size}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(
                formatPaise(items.sumOf { it.txn.amountPaise }),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

/** One line on what the month says about Gmail vs SMS. */
@Composable
private fun Summary(c: SourceCompare) {
    val both = c.list(CompareGroup.BOTH).size
    val smsOnly = c.list(CompareGroup.SMS_ONLY).size
    val gmailOnly = c.list(CompareGroup.GMAIL_ONLY).size
    val smsTotal = both + smsOnly
    val text = when {
        smsTotal == 0 && gmailOnly == 0 -> "No SMS or Gmail transactions this month."
        smsTotal == 0 -> "No SMS data this month; Gmail found $gmailOnly."
        else -> "Gmail found $both of the $smsTotal SMS transactions" +
            (if (gmailOnly > 0) ", plus $gmailOnly that SMS missed." else ".")
    }
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun AccountTable(rows: List<AccountCompare>) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("By account", style = MaterialTheme.typography.titleSmall)
        Row {
            Text("", Modifier.weight(2f))
            listOf("Both", "SMS only", "Gmail only").forEach {
                Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
            }
        }
        rows.forEach { r ->
            Row {
                Text(r.name, Modifier.weight(2f), style = MaterialTheme.typography.bodySmall, maxLines = 1)
                CompareGroup.entries.forEach { g ->
                    val n = r.counts[g] ?: 0
                    Text(
                        if (n == 0) "–" else "$n",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.End,
                        color = if (g != CompareGroup.BOTH && n > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
