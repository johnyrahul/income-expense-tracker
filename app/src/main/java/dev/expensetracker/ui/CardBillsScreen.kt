package dev.expensetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.CardBill
import dev.expensetracker.parser.BillStatus
import dev.expensetracker.ui.theme.LocalMoneyColors
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private val DAY = DateTimeFormatter.ofPattern("d MMM")
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")

/**
 * Credit card bills: one row per statement with its total, due date and whether it's paid. Paid
 * is worked out from the payments made after the statement; the user can also mark it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CardBillsScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val bills by vm.cardBills.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<Long?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Card bills") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding).testTag("cardBillsList"),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val unpaid = bills.filter { !it.isSettled && it.total != null }
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        if (unpaid.isEmpty()) "All bills paid" else "${formatPaise(unpaid.sumOf { it.leftPaise })} to pay on ${unpaid.size} ${if (unpaid.size == 1) "card" else "cards"}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "From your cards' statement emails. A bill is paid when payments after its statement add up to the total: " +
                            "the card's payment-received email, or a payment through CRED or your bank. Bill payments aren't counted as spending.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
            }
            if (bills.isEmpty()) {
                item {
                    Text(
                        "No card statements found yet. They're read from Gmail as they arrive.",
                        modifier = Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            bills.groupBy { YearMonth.from(it.dueDate ?: it.statementDate) }.forEach { (month, list) ->
                item(key = "m-$month") {
                    Text(
                        "Due in " + MONTH.format(month),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                    )
                }
                items(list, key = { it.statement.id }) { bill -> BillRow(bill) { open = bill.statement.id } }
            }
        }
    }
    open?.let { id ->
        bills.firstOrNull { it.statement.id == id }?.let { bill ->
            BillDialog(vm, bill, onDismiss = { open = null }, onOpenPayment = { open = null; onOpen(it) })
        }
    }
}

@Composable
private fun BillRow(bill: CardBill, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp).testTag("billRow"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(bill.cardName, style = MaterialTheme.typography.bodyLarge)
            Text(
                listOfNotNull(
                    bill.dueDate?.let { "Due ${DAY.format(it)}" },
                    "Statement ${DAY.format(bill.statementDate)}",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                bill.total?.let { formatPaise(it) } ?: "Amount unknown",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            StatusChip(bill)
        }
    }
}

@Composable
private fun StatusChip(bill: CardBill) {
    val money = LocalMoneyColors.current
    val (text, color) = when (bill.status) {
        BillStatus.PAID -> "Paid" to money.income
        BillStatus.NOTHING_DUE -> "Nothing due" to money.income
        BillStatus.PARTLY_PAID -> "Partly paid · ${formatPaise(bill.leftPaise)} left" to money.warn
        BillStatus.UNPAID -> "Unpaid" to MaterialTheme.colorScheme.onSurfaceVariant
        BillStatus.OVERDUE -> (if (bill.paidPaise > 0) "Overdue · ${formatPaise(bill.leftPaise)} left" else "Overdue") to MaterialTheme.colorScheme.error
        BillStatus.AMOUNT_UNKNOWN -> "Statement out, amount unknown" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = color.copy(alpha = 0.14f), shape = MaterialTheme.shapes.extraSmall, modifier = Modifier.padding(top = 2.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (color == Color.Unspecified) MaterialTheme.colorScheme.onSurface else color,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun BillDialog(vm: MainViewModel, bill: CardBill, onDismiss: () -> Unit, onOpenPayment: (Long) -> Unit) {
    val s = bill.statement
    var amount by remember(s.id) { mutableStateOf(s.userTotalPaise?.let { (it / 100).toString() } ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(bill.cardName) },
        text = {
            Column(
                Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusChip(bill)
                Text("Statement: ${DAY.format(bill.statementDate)}" + (bill.dueDate?.let { " · Due: ${DAY.format(it)}" } ?: ""))
                if (s.totalDuePaise != null) {
                    Text("Total due: ${formatPaise(s.totalDuePaise)}", fontWeight = FontWeight.SemiBold)
                } else {
                    // The email didn't say (the amount is in the PDF): the user can enter it.
                    Text("The email doesn't give the amount (it's in the statement PDF). Enter it to track the bill:")
                    OutlinedTextField(
                        value = amount,
                        onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                        label = { Text("Total due (₹)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().testTag("billAmount"),
                    )
                    TextButton(onClick = { vm.setBillTotal(s.id, parseRupees(amount)) }, enabled = parseRupees(amount) != null) {
                        Text("Save amount")
                    }
                }
                if (bill.payments.isNotEmpty()) {
                    Text("Paid ${formatPaise(bill.paidPaise)}:", style = MaterialTheme.typography.titleSmall)
                    bill.payments.forEach { p ->
                        Text(
                            "${formatDay(p.txn.timestamp.toLocalDate())} · ${formatPaise(p.txn.amountPaise)} · " +
                                (p.txn.merchant.ifBlank { p.account?.name ?: "Payment" }) + " ›",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().clickable { onOpenPayment(p.txn.id) }.padding(vertical = 4.dp),
                        )
                    }
                } else if (!s.userPaid) {
                    Text(
                        "No payment found yet after this statement.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (s.userPaid) {
                    Text(
                        "You marked this bill paid.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (s.rawText.isNotBlank()) {
                    HorizontalDivider()
                    Text("Statement email", style = MaterialTheme.typography.titleSmall)
                    Text(s.rawText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            if (s.userPaid) {
                TextButton(onClick = { vm.setBillPaid(s.id, false) }) { Text("Undo mark as paid") }
            } else if (!bill.isSettled) {
                TextButton(onClick = { vm.setBillPaid(s.id, true) }, modifier = Modifier.testTag("markBillPaid")) { Text("Mark as paid") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** "Card bills: 3 paid · 2 due (₹45,000)" for the Overview, or null when the month has none. */
fun billsLine(bills: List<CardBill>, today: LocalDate = LocalDate.now()): String? {
    if (bills.isEmpty()) return null
    val paid = bills.count { it.isSettled }
    val due = bills.filter { !it.isSettled }
    val left = due.sumOf { it.leftPaise }
    return buildString {
        append("Card bills: $paid paid")
        if (due.isNotEmpty()) {
            append(" · ${due.size} due")
            if (left > 0) append(" (${formatPaise(left)})")
        }
    }
}
