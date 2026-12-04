package dev.expensetracker.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.data.Account
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, snackbar: SnackbarHostState, onBack: () -> Unit) {
    val context = LocalContext.current
    val busy by vm.busy.collectAsStateWithLifecycle()
    val accounts by vm.accounts.collectAsStateWithLifecycle()
    var smsGranted by remember { mutableStateOf(vm.hasSmsPermission()) }

    val smsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        smsGranted = result[Manifest.permission.READ_SMS] == true
        if (smsGranted) vm.scanSms()
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let(vm::exportCsv)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importCsv)
    }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            Section("Bank SMS")
            Hint("Reads bank and card alerts from your SMS inbox (last 6 months on first scan), and new ones as they arrive. Personal chats from phone numbers are skipped. Nothing leaves your phone.")
            if (smsGranted) {
                OutlinedButton(onClick = vm::scanSms, enabled = !busy) { Text("Scan SMS inbox now") }
            } else {
                Button(onClick = {
                    smsPermission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                }) { Text("Allow SMS access") }
            }

            HorizontalDivider()
            Section("Gmail")
            GmailSection(vm, busy, context)

            HorizontalDivider()
            Section("Daily cash reminder")
            ReminderSection(vm) {
                if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }

            HorizontalDivider()
            Section("Accounts and cards")
            Hint("Created automatically from your alerts. Tap one to rename it.")
            accounts.forEach { AccountRow(it, vm) }
            if (accounts.isEmpty()) Hint("None yet.")

            HorizontalDivider()
            Section("Backup (CSV)")
            Hint("Export everything to a CSV file (opens in Excel or Google Sheets). Import it on another phone to move your data. Importing twice won't create duplicates.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    exportLauncher.launch("expenses-${LocalDate.now()}.csv")
                }, enabled = !busy) { Text("Export CSV") }
                OutlinedButton(onClick = {
                    importLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"))
                }, enabled = !busy) { Text("Import CSV") }
            }
        }
    }
}

@Composable
private fun GmailSection(vm: MainViewModel, busy: Boolean, context: android.content.Context) {
    var address by remember { mutableStateOf(vm.settings.gmailAddress) }
    var password by remember { mutableStateOf("") }
    var connected by remember { mutableStateOf(vm.settings.gmailConfigured) }
    if (connected && vm.settings.gmailConfigured) {
        Text("Connected as ${vm.settings.gmailAddress}")
        val status = vm.settings.lastEmailStatus
        if (status.isNotBlank()) Hint("Last check: $status")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::syncGmail, enabled = !busy) { Text("Check Gmail now") }
            TextButton(onClick = { vm.disconnectGmail(); connected = false }) { Text("Disconnect") }
        }
        Hint("New alerts are also fetched automatically every few hours.")
    } else {
        Hint("Your phone connects directly to Gmail (read-only) with an app password. Your normal Google password is never used or stored.")
        Hint("1. Turn on 2-Step Verification for your Google account.\n2. Create an app password (name it \"Expense Tracker\").\n3. Paste the 16-letter password below.")
        TextButton(onClick = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://myaccount.google.com/apppasswords")))
        }) { Text("Open Google app passwords page") }
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Gmail address") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("App password") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { vm.saveGmail(address, password) { ok -> if (ok) { connected = true; password = "" } } },
            enabled = !busy && address.contains("@") && password.replace(" ", "").length >= 16,
        ) { Text("Connect Gmail") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderSection(vm: MainViewModel, requestNotifications: () -> Unit) {
    var enabled by remember { mutableStateOf(vm.settings.reminderEnabled) }
    var minute by remember { mutableIntStateOf(vm.settings.reminderMinuteOfDay) }
    var picking by remember { mutableStateOf(false) }
    val timeText = LocalTime.of(minute / 60, minute % 60).format(DateTimeFormatter.ofPattern("h:mm a"))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Ask me about cash spends every day")
            Hint("At $timeText. Tap the notification to add a cash entry.")
        }
        Switch(checked = enabled, onCheckedChange = {
            enabled = it
            vm.setReminder(it, minute)
            if (it) requestNotifications()
        })
    }
    if (enabled) {
        OutlinedButton(onClick = { picking = true }) { Text("Change time ($timeText)") }
    }
    if (picking) {
        val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = false)
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    minute = state.hour * 60 + state.minute
                    vm.setReminder(enabled, minute)
                    picking = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
            text = { TimePicker(state = state) },
        )
    }
}

@Composable
private fun AccountRow(account: Account, vm: MainViewModel) {
    var editing by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { editing = true }.padding(vertical = 4.dp)) {
        Text(account.name)
        Hint(accountKindLabel(account.kind))
    }
    if (editing) {
        var name by remember { mutableStateOf(account.name) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Rename") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    if (name.isNotBlank()) vm.renameAccount(account, name.trim())
                    editing = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
