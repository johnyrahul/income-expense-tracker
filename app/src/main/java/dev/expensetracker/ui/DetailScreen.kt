package dev.expensetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.expensetracker.data.Sources
import dev.expensetracker.parser.Categorizer
import dev.expensetracker.parser.MonthOverview

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(vm: MainViewModel, id: Long, onBack: () -> Unit, onEdit: (Long) -> Unit = {}) {
    val item by remember(id) { vm.observe(id) }.collectAsState(initial = null)
    val matchedEmail by remember(id) { vm.observeMatchedEmailText(id) }.collectAsState(initial = "")
    val aiCheck by remember(id) { vm.observeAiCheck(id) }.collectAsState(initial = null)
    val showAi = aiShown(vm)
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Transaction") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    // Entries you added yourself can be edited; ones from alerts keep their amounts.
                    if (item?.txn?.source == Sources.MANUAL) {
                        IconButton(onClick = { onEdit(id) }, modifier = Modifier.testTag("editManual")) {
                            Icon(Icons.Default.Edit, "Edit")
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                },
            )
        },
    ) { padding ->
        val current = item ?: return@Scaffold
        val t = current.txn
        var note by remember(t.id) { mutableStateOf(t.note) }
        var rememberMerchant by remember(t.id) { mutableStateOf(false) }

        Column(
            modifier = Modifier.fillMaxSize().screenContent(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                (if (t.isIncome) "+" else "−") + formatPaise(t.amountPaise),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.SemiBold,
                color = amountColor(t.isIncome),
            )
            var renaming by remember(t.id) { mutableStateOf(false) }
            var payee by remember(t.id, t.merchant) { mutableStateOf(t.merchant) }
            if (renaming) {
                OutlinedTextField(
                    value = payee,
                    onValueChange = { payee = it },
                    label = { Text("Payee") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("payeeField"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { vm.renameMerchant(t, payee); renaming = false },
                        enabled = payee.isNotBlank(),
                        modifier = Modifier.testTag("savePayee"),
                    ) { Text("Save") }
                    TextButton(onClick = { payee = t.merchant; renaming = false }) { Text("Cancel") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.merchant.ifBlank { "Unknown payee" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = { renaming = true }, modifier = Modifier.testTag("renamePayee")) {
                        Icon(Icons.Default.Edit, "Rename payee")
                    }
                }
            }
            if (t.isIncome && !MonthOverview.countsAsIncome(true, t.category, t.userSet) && t.category != MonthOverview.REFUND &&
                t.category !in Categorizer.NON_SPEND_CATEGORIES
            ) {
                Text(
                    if (t.userSet) "Not counted as income: ${t.category} is money moving, not earnings. Pick another category if it was income."
                    else "Not counted as income yet: only salary, dividends and interest are counted on their own. Pick its category below to count it as income.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (t.category in Categorizer.NON_SPEND_CATEGORIES) {
                Text(
                    if (t.category == Categorizer.LENDING) {
                        "Not counted in income or spending: money lent, or paid back."
                    } else {
                        "Not counted in income or spending: money moving between your own accounts."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Ask AI works on any alert transaction, old ones too. A held offer shows its answer
            // even when the toggle is off, so it can always be released.
            if (t.source != Sources.MANUAL && (showAi || aiCheck?.held == true)) {
                AskAiSection(vm, t, aiCheck, onDeleted = onBack)
            }

            CategoryChooser(
                isIncome = t.isIncome,
                accountKind = current.account?.kind,
                category = t.category,
                label = if (t.needsReview) "Category (needs review)" else "Category",
            ) { vm.setCategory(t.id, it, rememberMerchant) }
            if (t.merchant.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberMerchant, onCheckedChange = { rememberMerchant = it })
                    Text("Use this category for all future \"${t.merchant}\" payments", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (t.needsReview) {
                OutlinedButton(onClick = { vm.setCategory(t.id, t.category, rememberMerchant) }) {
                    Text("Category is correct")
                }
            }

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Field("Date", formatDateTime(t.timestamp))
                    Field("Type", if (t.isIncome) "Income" else "Expense")
                    Field("Account", current.account?.let { "${it.name} (${accountKindLabel(it.kind)})" } ?: "Unknown")
                    Field("Mode", t.mode)
                    Field("Source", t.source.lowercase().replaceFirstChar { it.uppercase() })
                    if (t.reference.isNotBlank()) Field("Reference", t.reference)
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note") },
                modifier = Modifier.fillMaxWidth(),
            )
            if (note != t.note) {
                TextButton(onClick = { vm.saveNote(t, note) }) { Text("Save note") }
            }

            // Email first: when Gmail reported the same payment as an SMS, show the email's
            // text (more detail), with the SMS below it.
            val emailText = if (t.source == Sources.EMAIL) t.rawText else matchedEmail
            if (emailText.isNotBlank()) {
                HorizontalDivider()
                Text("Email", style = MaterialTheme.typography.titleSmall)
                SelectionContainer {
                    Text(emailText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("emailText"))
                }
            }
            if (t.rawText.isNotBlank() && t.source != Sources.EMAIL) {
                HorizontalDivider()
                Text(
                    if (t.source == Sources.SMS) "SMS" else "Original message",
                    style = MaterialTheme.typography.titleSmall,
                )
                SelectionContainer {
                    Text(t.rawText, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this transaction?") },
            text = { Text("It will be removed from your totals. A re-scan won't bring it back.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.delete(id); onBack() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Field(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.35f))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.65f))
    }
}
