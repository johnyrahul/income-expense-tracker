package dev.expensetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.ai.MoneyQuestion

/** Overview's entry point: "Ask about your money". */
@Composable
fun AskBox(onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("askBox"),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 12.dp)) {
                Text("Ask about your money", fontWeight = FontWeight.SemiBold)
                Text(
                    "e.g. \"How much did I spend on food last month?\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Questions in plain words. The phone's own AI turns the question into a filter; the app finds the
 * transactions and works out every number. Nothing leaves the phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AskScreen(vm: MainViewModel, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val state by vm.ask.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf(state.question) }
    var showRows by remember(state.result) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun submit(q: String = text) {
        text = q
        keyboard?.hide()
        vm.askQuestion(q)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ask about your money") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().screenContent(padding).testTag("askScreen"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Your question") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    trailingIcon = {
                        IconButton(onClick = { submit() }, enabled = text.isNotBlank() && !state.busy, modifier = Modifier.testTag("askSend")) {
                            Icon(Icons.AutoMirrored.Filled.Send, "Ask")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("askField"),
                )
            }
            when {
                state.busy -> item {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("  Working it out on this phone…")
                    }
                }
                state.unavailable -> item {
                    Note("The on-device AI isn't available right now. Check Settings › Smart suggestions, or try again in a minute.")
                }
                state.notUnderstood -> item {
                    Note("Sorry, I couldn't read that as a question about your money. Try one of these:")
                }
                state.answer != null -> {
                    item {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("askAnswer")) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(state.answer!!, style = MaterialTheme.typography.titleMedium)
                                state.result?.lines?.forEach { (label, paise) ->
                                    Row {
                                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                        Text(formatPaise(paise), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    }
                                }
                                Text(
                                    "Worked out by the app from your transactions. The AI only read your question.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (state.rows.isNotEmpty()) {
                        item {
                            TextButton(
                                onClick = { showRows = !showRows },
                                modifier = Modifier.padding(horizontal = 8.dp).testTag("askSeeTransactions"),
                            ) { Text(if (showRows) "Hide the transactions" else "See the ${state.rows.size} transactions ›") }
                        }
                        if (showRows) items(state.rows, key = { it.txn.id }) { TxnRow(it, showPaidWith = true) { onOpen(it.txn.id) } }
                    }
                }
            }
            if (state.answer == null && !state.busy) {
                item {
                    Text(
                        if (state.notUnderstood) "" else "Try asking",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                items(MoneyQuestion.EXAMPLES) { q ->
                    AssistChip(onClick = { submit(q) }, label = { Text(q) }, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}
