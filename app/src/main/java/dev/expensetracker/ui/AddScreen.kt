package dev.expensetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import dev.expensetracker.data.AccountKinds
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Manual entry, mainly for cash. Opened from the daily reminder with Cash preselected. With
 * [editId] it edits a manual entry added earlier, starting from its saved values.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddScreen(vm: MainViewModel, onDone: () -> Unit, editId: Long? = null, onVoice: () -> Unit = {}) {
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    // The entry being edited, once loaded (null while adding a new one).
    val editing by remember(editId) {
        if (editId == null) kotlinx.coroutines.flow.flowOf(null) else vm.observe(editId)
    }.collectAsStateWithLifecycle(initialValue = null)
    var loaded by remember { mutableStateOf(editId == null) }
    var isIncome by remember { mutableStateOf(false) }
    var amount by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Food & Dining") }
    var description by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    // null = Cash (created on first use).
    var account by remember { mutableStateOf<Account?>(null) }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var pickDate by remember { mutableStateOf(false) }
    val amountPaise = parseRupees(amount)
    // Fill the form from the saved entry once, when it loads.
    androidx.compose.runtime.LaunchedEffect(editing) {
        val e = editing ?: return@LaunchedEffect
        if (loaded) return@LaunchedEffect
        val t = e.txn
        isIncome = t.isIncome
        amount = paiseToInput(t.amountPaise)
        category = t.category
        description = t.merchant
        note = t.note
        account = e.account?.takeIf { it.kind != AccountKinds.CASH }
        date = Instant.ofEpochMilli(t.timestamp).atZone(ZoneId.systemDefault()).toLocalDate()
        loaded = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (editId == null) "Add transaction" else "Edit transaction") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    // Say cash spends instead of typing them (on-device speech + AI only).
                    if (editId == null && voiceShown(vm)) {
                        IconButton(onClick = onVoice, modifier = androidx.compose.ui.Modifier.testTag("addVoice")) {
                            Icon(Icons.Default.Mic, "Say your cash spends")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().screenContent(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !isIncome,
                    onClick = { isIncome = false; category = "Food & Dining" },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Expense") }
                SegmentedButton(
                    selected = isIncome,
                    onClick = { isIncome = true; category = "Other" },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Income") }
            }
            OutlinedTextField(
                value = amount,
                onValueChange = { amount = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                label = { Text("Amount (₹)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                singleLine = true,
                isError = amount.isNotEmpty() && amountPaise == null,
                modifier = Modifier.fillMaxWidth(),
            )
            Picker("Category", category, categoriesFor(isIncome), { it }, { category = it })
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("What was it for? (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            val options = listOf<Account?>(null) + accounts.filter { it.kind != AccountKinds.CASH }
            Picker("Paid from / to", account, options, { it?.name ?: "Cash" }, { account = it })
            OutlinedButton(onClick = { pickDate = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Date: ${formatDay(date)}")
            }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("Note (optional)") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    val zone = ZoneId.systemDefault()
                    val old = editing?.txn
                    val oldDate = old?.let { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
                    // An edit that keeps the day keeps the time it was entered at.
                    val ts = if (old != null && oldDate == date) {
                        old.timestamp
                    } else {
                        val time = if (date == LocalDate.now()) LocalTime.now() else LocalTime.NOON
                        date.atTime(time).atZone(zone).toInstant().toEpochMilli()
                    }
                    if (old != null) {
                        vm.updateManual(old, amountPaise!!, isIncome, category, description.trim(), note.trim(), account?.id, ts)
                    } else {
                        vm.addManual(amountPaise!!, isIncome, category, description.trim(), note.trim(), account?.id, ts)
                    }
                    onDone()
                },
                enabled = amountPaise != null && loaded,
                modifier = Modifier.fillMaxWidth().testTag("saveManual"),
            ) { Text("Save") }
        }
    }

    if (pickDate) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { pickDate = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let {
                        val picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                        if (!picked.isAfter(LocalDate.now())) date = picked
                    }
                    pickDate = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickDate = false }) { Text("Cancel") } },
        ) { DatePicker(state = state) }
    }
}

/** "1250" for ₹1,250.00, "99.50" for ₹99.50: how an amount is typed in the form. */
private fun paiseToInput(paise: Long): String =
    if (paise % 100 == 0L) (paise / 100).toString() else "%d.%02d".format(paise / 100, paise % 100)
