package dev.expensetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.AiCheck
import dev.expensetracker.data.TransactionRepository
import dev.expensetracker.data.TxnWithAccount

/** The human-in-the-loop queue: transactions whose category was a guess. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val items by vm.needsReview.collectAsStateWithLifecycle()
    val aiChecks by vm.aiChecks.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Needs review (${items.size})") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            Text("All caught up. Nothing to review.", modifier = Modifier.padding(padding).padding(16.dp))
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().screenContent(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    "Pick the right category. \"Same for this merchant\" remembers it, so future payments to them won't ask again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp, 8.dp),
                )
            }
            items(items, key = { it.txn.id }) { ReviewCard(it, aiChecks[it.txn.id], vm, onOpen) }
        }
    }
}

@Composable
private fun ReviewCard(item: TxnWithAccount, check: AiCheck?, vm: MainViewModel, onOpen: (Long) -> Unit) {
    val t = item.txn
    var category by remember(t.id) { mutableStateOf(t.category) }
    var rememberIt by remember(t.id) { mutableStateOf(t.merchant.isNotBlank()) }
    var description by remember(t.id) { mutableStateOf(t.note) }
    var saveAsCategory by remember(t.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        t.merchant.ifBlank { "Unknown payee" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOfNotNull(formatDateTime(t.timestamp), item.account?.name).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    (if (t.isIncome) "+" else "−") + formatPaise(t.amountPaise),
                    fontWeight = FontWeight.SemiBold,
                    color = amountColor(t.isIncome),
                )
            }
            MessageBox(t.rawText, TransactionRepository.senderOf(t.sourceKey), t.timestamp)
            if (check?.held == true) {
                HeldOfferBox(check, { vm.keepAsReal(t.id) }, { vm.delete(t.id) })
                TextButton(onClick = { onOpen(t.id) }) { Text("Details") }
                return@Column
            }
            check?.category?.let { suggested ->
                if (suggested != t.category) {
                    AiCategoryHint(suggested, check.reason, { vm.acceptAiCategory(t.id, suggested) }, { vm.dismissAi(t.id) })
                }
            }
            CategoryChooser(t.isIncome, item.account?.kind, category) { category = it }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("What was it for? (optional)") },
                placeholder = { Text("e.g. local shop, plumber, school fees") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (description.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = saveAsCategory, onCheckedChange = { saveAsCategory = it })
                    Text("Save \"${description.trim()}\" as a new category", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (t.merchant.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberIt, onCheckedChange = { rememberIt = it })
                    Text("Same for this merchant", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onOpen(t.id) }) { Text("Details") }
                Row(Modifier.weight(1f)) {}
                FilledTonalButton(onClick = { vm.confirmReview(t, category, rememberIt, description, saveAsCategory) }) { Text("Confirm") }
            }
        }
    }
}
