package dev.expensetracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.ui.theme.LocalMoneyColors
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private val MONTH_LONG = DateTimeFormatter.ofPattern("MMMM yyyy")
private val MONTH_ABBR = DateTimeFormatter.ofPattern("MMM")
private val CLOSE_YELLOW = Color(0xFFD4A017)

/** The Budget tab: limits per category for the selected month, and the last 6 months. */
@Composable
fun BudgetTab(vm: MainViewModel) {
    val budget by vm.budget.collectAsStateWithLifecycle()
    val history by vm.budgetHistory.collectAsStateWithLifecycle()
    val showHistory by vm.budgetHistoryView.collectAsStateWithLifecycle()
    // The category whose limit is being edited; "" to pick one; null when the sheet is closed.
    var editing by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("budgetTab"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !showHistory, onClick = { vm.showBudgetHistory(false) },
                    shape = SegmentedButtonDefaults.itemShape(0, 2), modifier = Modifier.testTag("budgetThisMonth"),
                ) { Text("This month") }
                SegmentedButton(
                    selected = showHistory, onClick = { vm.showBudgetHistory(true) },
                    shape = SegmentedButtonDefaults.itemShape(1, 2), modifier = Modifier.testTag("budgetLast6"),
                ) { Text("Last 6 months") }
            }
        }
        if (!showHistory) {
            thisMonth(budget, onEdit = { editing = it })
        } else {
            lastSixMonths(history, vm)
        }
    }

    editing?.let { category ->
        val line = budget.lines.firstOrNull { it.category == category }
        BudgetSheet(
            month = budget.month,
            category = category.ifEmpty { null },
            line = line,
            taken = budget.lines.map { it.category }.toSet(),
            average = { c -> Budgets.averageBefore(history, budget.month, c) },
            onSave = { c, amount, onlyThisMonth -> vm.setBudget(c, amount, onlyThisMonth); editing = null },
            onRemove = line?.let { { vm.deleteBudget(it); editing = null } },
            onDismiss = { editing = null },
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.thisMonth(b: BudgetMonth, onEdit: (String) -> Unit) {
    val pace = Budgets.pace(b.month, LocalDate.now())
    if (b.lines.isEmpty()) {
        item {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No limits yet", style = MaterialTheme.typography.titleMedium)
                    Hint("Set a monthly limit for the things you spend on, like Food, Shopping or Fuel. This tab then shows how each one is going, and where you went over in past months.")
                    Button(onClick = { onEdit("") }, modifier = Modifier.testTag("addBudget")) { Text("Set a limit") }
                }
            }
        }
    } else {
        item { BudgetSummary(b, pace) }
        item { SectionTitle("Category limits") }
        itemsIndexed(b.lines, key = { _, l -> "b-" + l.category }) { i, line ->
            BudgetRow(line, pace, Modifier.testTag("budgetRow$i")) { onEdit(line.category) }
        }
        item {
            TextButton(onClick = { onEdit("") }, modifier = Modifier.testTag("addBudget")) { Text("Set a limit for another category") }
        }
    }
    if (b.unbudgeted.isNotEmpty()) {
        item { SectionTitle("No limit set") }
        itemsIndexed(b.unbudgeted, key = { _, c -> "u-" + c.category }) { i, c ->
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.category, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${formatPaise(c.totalPaise)} spent", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { onEdit(c.category) }, modifier = Modifier.testTag("setLimit$i")) { Text("Set limit") }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, start = 4.dp))
}

@Composable
private fun statusColor(s: BudgetStatus): Color = when (s) {
    BudgetStatus.OVER -> LocalMoneyColors.current.warn
    BudgetStatus.CLOSE -> CLOSE_YELLOW
    BudgetStatus.ON_TRACK -> LocalMoneyColors.current.income
}

/** A bar filled to [fraction], with a tick where an even pace through the month would be. */
@Composable
private fun PaceBar(fraction: Float, pace: Float, color: Color, height: Dp) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val tick = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.fillMaxWidth().height(height + 6.dp)) {
        val h = height.toPx()
        val top = 3.dp.toPx()
        val r = CornerRadius(h / 2, h / 2)
        drawRoundRect(track, Offset(0f, top), Size(size.width, h), r)
        val w = size.width * fraction.coerceIn(0f, 1f)
        if (w > 0f) drawRoundRect(color, Offset(0f, top), Size(w, h), r)
        if (pace in 0.01f..0.99f) {
            val x = size.width * pace
            drawRect(tick, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
        }
    }
}

@Composable
private fun BudgetSummary(b: BudgetMonth, pace: Float) {
    val now = LocalDate.now()
    Card(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("budgetSummary")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                Text("Spent of budgeted categories", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (YearMonth.from(now) == b.month) {
                    Text("Day ${now.dayOfMonth} of ${b.month.lengthOfMonth()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(formatPaise(b.spentInBudgetPaise), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(" of ${formatPaise(b.limitPaise)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val total = Budgets.status(b.spentInBudgetPaise, b.limitPaise)
            PaceBar(if (b.limitPaise > 0) b.spentInBudgetPaise.toFloat() / b.limitPaise else 0f, pace, statusColor(total), 10.dp)
            Text(
                buildList {
                    add("${b.overCount} over")
                    add("${b.closeCount} close to limit")
                    add("${b.onTrackCount} on track")
                }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            if (pace in 0.01f..0.99f) Hint("The tick shows where you'd be at an even pace through the month.")
        }
    }
}

@Composable
private fun BudgetRow(line: BudgetLine, pace: Float, modifier: Modifier, onClick: () -> Unit) {
    val limit = line.limitPaise ?: 0
    val color = statusColor(line.status)
    Card(modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(line.category, style = MaterialTheme.typography.titleSmall)
                    if (line.oneMonthOnly) Hint("This month only")
                }
                Surface(shape = RoundedCornerShape(10.dp), color = color.copy(alpha = 0.16f)) {
                    Text(
                        line.status.label,
                        Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (line.status == BudgetStatus.ON_TRACK) MaterialTheme.colorScheme.onSurface else color,
                    )
                }
            }
            PaceBar(if (limit > 0) line.spentPaise.toFloat() / limit else 1f, pace, color, 8.dp)
            Row {
                Text("${formatPaise(line.spentPaise)} of ${formatPaise(limit)}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (line.isOver) "${formatPaise(line.overPaise)} over" else "${formatPaise(-line.overPaise)} left",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (line.isOver) LocalMoneyColors.current.warn else LocalMoneyColors.current.income,
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.lastSixMonths(history: List<BudgetMonth>, vm: MainViewModel) {
    val rows = Budgets.historyRows(history)
    if (rows.isEmpty()) {
        item { Hint("Set a limit for a category on This month, and its last 6 months show here.") }
        return
    }
    item {
        Hint("Spent against the limit, in ₹ thousands. Orange is over the limit, green is under. Tap a cell to see those transactions.")
    }
    item { HistoryTable(history.map { it.month }, rows, vm) }
    if (history.lastOrNull()?.month == YearMonth.now()) {
        item { Hint("${YearMonth.now().format(MONTH_ABBR)} is month to date.") }
    }
    val overs = Budgets.overspends(history)
    item { SectionTitle("Where you overspent") }
    if (overs.isEmpty()) {
        item { Hint("No category went over its limit in these months.") }
    }
    itemsIndexed(overs, key = { _, o -> "o-${o.category}-${o.month}" }) { i, o ->
        Row(
            Modifier.fillMaxWidth().clickable { vm.openBudgetCell(o.category, o.month) }.padding(horizontal = 4.dp, vertical = 10.dp)
                .testTag("overspent$i"),
        ) {
            Text("${o.category} · ${o.month.format(MONTH_ABBR)}", Modifier.weight(1f))
            Text("${formatPaise(o.overPaise)} over", fontWeight = FontWeight.SemiBold, color = LocalMoneyColors.current.warn)
        }
    }
}

@Composable
private fun HistoryTable(months: List<YearMonth>, rows: List<BudgetHistoryRow>, vm: MainViewModel) {
    val warn = LocalMoneyColors.current.warn
    val under = LocalMoneyColors.current.income
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth().testTag("budgetTable")) {
        Column(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            Row {
                Text("", Modifier.width(112.dp))
                months.forEach { m ->
                    Text(m.format(MONTH_ABBR), Modifier.width(54.dp).padding(vertical = 8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = muted)
                }
            }
            rows.forEachIndexed { r, row ->
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.category, Modifier.width(112.dp).padding(horizontal = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    row.cells.forEachIndexed { c, cell ->
                        val thousands = BigDecimal(cell.spentPaise).movePointLeft(5).setScale(1, java.math.RoundingMode.HALF_UP).toPlainString()
                        Text(
                            thousands,
                            Modifier.width(54.dp)
                                .background(if (cell.isOver) warn.copy(alpha = 0.15f) else Color.Transparent)
                                .clickable { vm.openBudgetCell(row.category, cell.month) }
                                .padding(vertical = 12.dp)
                                .testTag("budgetCell${r}_$c"),
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                cell.limitPaise == null -> muted
                                cell.isOver -> warn
                                else -> under
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun BudgetSheet(
    month: YearMonth,
    category: String?,
    line: BudgetLine?,
    taken: Set<String>,
    average: (String) -> Long?,
    onSave: (String, Long, Boolean) -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val options = categoriesFor(false).filter { it !in Categorizer.NON_SPEND_CATEGORIES && (it !in taken || it == category) }
    var picked by remember { mutableStateOf(category ?: options.firstOrNull().orEmpty()) }
    var amount by remember { mutableStateOf(line?.limitPaise?.let { BigDecimal(it).movePointLeft(2).stripTrailingZeros().toPlainString() }.orEmpty()) }
    var onlyThisMonth by remember { mutableStateOf(line?.oneMonthOnly ?: false) }
    val paise = parseRupees(amount)?.takeIf { it > 0 }
    val keyboard = LocalSoftwareKeyboardController.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // The sheet is its own window, so it exposes its test tags itself (for the smoke test).
        Column(
            Modifier.semantics { testTagsAsResourceId = true }.padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (category == null) {
                Text("Set a limit", style = MaterialTheme.typography.titleLarge)
                Picker(label = "Category", selected = picked, options = options, display = { it }, onSelect = { picked = it })
            } else {
                Text("$category limit", style = MaterialTheme.typography.titleLarge)
            }
            OutlinedTextField(
                value = amount,
                onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                label = { Text("Monthly limit (₹)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
                singleLine = true,
                isError = amount.isNotEmpty() && paise == null,
                modifier = Modifier.fillMaxWidth().testTag("budgetAmount"),
            )
            Column(Modifier.selectableGroup()) {
                listOf(false to "Every month", true to "Only ${month.format(MONTH_LONG)}").forEach { (only, label) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = onlyThisMonth == only, onClick = { onlyThisMonth = only }, role = Role.RadioButton)
                            .padding(vertical = 4.dp).testTag(if (only) "budgetOnlyMonth" else "budgetEveryMonth"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = onlyThisMonth == only, onClick = null)
                        Text(label, Modifier.padding(start = 12.dp))
                    }
                }
            }
            Hint(if (onlyThisMonth) "Other months keep their usual limit." else "Applies to every month, unless a month has its own limit.")
            average(picked)?.let { Hint("Average spend over the last 3 months: ${formatPaise(it)}") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onRemove != null) {
                    TextButton(onClick = onRemove, modifier = Modifier.testTag("removeBudget")) {
                        Text("Remove limit", color = LocalMoneyColors.current.warn)
                    }
                }
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Button(
                        onClick = { paise?.let { onSave(picked, it, onlyThisMonth) } },
                        enabled = paise != null && picked.isNotBlank(),
                        modifier = Modifier.testTag("saveBudget"),
                    ) { Text("Save") }
                }
            }
        }
    }
}
