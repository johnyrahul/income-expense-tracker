package dev.expensetracker.ui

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.parser.Categorizer
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

private val MONTH_SHORT = DateTimeFormatter.ofPattern("MMM yyyy")

/** Monthly limits per category, and this month's spending against them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BudgetScreen(vm: MainViewModel, onBack: () -> Unit) {
    val budget by vm.budget.collectAsStateWithLifecycle()
    val history by vm.budgetHistory.collectAsStateWithLifecycle()
    // Which head is being edited: a category name, "" for a new one, null for none.
    var editing by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Budget") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = "" },
                modifier = Modifier.testTag("addBudget"),
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text("Add budget") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { MonthHeader(budget.month, vm::previousMonth, vm::nextMonth) }
            item { BudgetTotals(budget) }
            if (budget.lines.isEmpty()) {
                item {
                    Hint("Set a monthly limit for the things you spend on, like Fuel, Shopping or Groceries. The app then shows each month where you went over and where you stayed within the limit.")
                }
            }
            items(budget.lines, key = { "b-" + it.category }) { line ->
                BudgetRow(line) { editing = line.category }
            }
            if (budget.unbudgeted.isNotEmpty()) {
                item { Text("Spent without a budget", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
                item { Hint("Tap one to set a limit for it.") }
                items(budget.unbudgeted, key = { "u-" + it.category }) { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { editing = c.category }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(c.category, Modifier.weight(1f))
                        Text(formatPaise(c.totalPaise))
                    }
                }
            }
            if (history.any { it.lines.isNotEmpty() }) {
                item { Text("Last 6 months", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
                items(history.reversed(), key = { "h-" + it.month }) { m ->
                    HistoryRow(m) { vm.showMonth(m.month) }
                }
            }
        }
    }

    editing?.let { category ->
        val line = budget.lines.firstOrNull { it.category == category }
        BudgetDialog(
            month = budget.month,
            initialCategory = category.ifEmpty { null },
            line = line,
            taken = budget.lines.map { it.category }.toSet(),
            onSave = { c, amount, onlyThisMonth -> vm.setBudget(c, amount, onlyThisMonth); editing = null },
            onDelete = line?.let { { vm.deleteBudget(it); editing = null } },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun BudgetTotals(b: BudgetMonth) {
    if (b.lines.isEmpty()) return
    val over = b.overCount
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (over > 0) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Spent ${formatPaise(b.spentInBudgetPaise)} of ${formatPaise(b.limitPaise)} budgeted",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                when (over) {
                    0 -> "Within budget on all ${b.lines.size} heads."
                    1 -> "Over budget on 1 of ${b.lines.size} heads."
                    else -> "Over budget on $over of ${b.lines.size} heads."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun BudgetRow(line: BudgetLine, onClick: () -> Unit) {
    val limit = line.limitPaise ?: 0
    val fraction = if (limit > 0) (line.spentPaise.toFloat() / limit).coerceIn(0f, 1f) else 1f
    val over = line.isOver
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(line.category, style = MaterialTheme.typography.titleSmall)
                    if (line.oneMonthOnly) Hint("This month only")
                }
                Text("${formatPaise(line.spentPaise)} / ${formatPaise(limit)}", fontWeight = FontWeight.SemiBold)
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
                color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Text(
                if (over) "${formatPaise(line.overPaise)} over budget" else "${formatPaise(-line.overPaise)} left",
                style = MaterialTheme.typography.bodySmall,
                color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HistoryRow(m: BudgetMonth, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(m.month.format(MONTH_SHORT))
            Hint("${formatPaise(m.spentInBudgetPaise)} of ${formatPaise(m.limitPaise)}")
        }
        Text(
            when {
                m.lines.isEmpty() -> "No budget"
                m.overCount == 0 -> "Within budget"
                else -> "${m.overCount} over"
            },
            color = if (m.overCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun BudgetDialog(
    month: java.time.YearMonth,
    initialCategory: String?,
    line: BudgetLine?,
    taken: Set<String>,
    onSave: (String, Long, Boolean) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val options = categoriesFor(false).filter { it !in Categorizer.NON_SPEND_CATEGORIES && (it !in taken || it == initialCategory) }
    var category by remember { mutableStateOf(initialCategory ?: options.firstOrNull().orEmpty()) }
    var amount by remember { mutableStateOf(line?.limitPaise?.let { BigDecimal(it).movePointLeft(2).stripTrailingZeros().toPlainString() }.orEmpty()) }
    var onlyThisMonth by remember { mutableStateOf(line?.oneMonthOnly ?: false) }
    val paise = parseRupees(amount)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (line == null) "Set a budget" else "Edit budget") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (line == null && initialCategory == null) {
                    Picker(label = "Category", selected = category, options = options, display = { it }, onSelect = { category = it })
                } else {
                    Text(category, style = MaterialTheme.typography.titleMedium)
                }
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                    label = { Text("Monthly limit (₹)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    isError = amount.isNotEmpty() && paise == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = onlyThisMonth, onCheckedChange = { onlyThisMonth = it })
                    Text("Only for ${month.format(MONTH_SHORT)}", style = MaterialTheme.typography.bodyMedium)
                }
                Hint(if (onlyThisMonth) "Other months keep their usual limit." else "Applies to every month, unless a month has its own limit.")
                if (onDelete != null) TextButton(onClick = onDelete) { Text("Remove this budget", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { paise?.let { onSave(category, it, onlyThisMonth) } }, enabled = paise != null && category.isNotBlank()) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
