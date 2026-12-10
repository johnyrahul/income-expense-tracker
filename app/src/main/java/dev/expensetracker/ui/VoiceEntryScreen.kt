package dev.expensetracker.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.expensetracker.ai.OnDeviceSpeech
import dev.expensetracker.ai.VoiceEntry

/** Whether voice entry can be offered: on-device speech and the on-device AI both exist here. */
@Composable
fun voiceShown(vm: MainViewModel): Boolean {
    val context = LocalContext.current
    return aiShown(vm) && remember { OnDeviceSpeech.isAvailable(context) }
}

/**
 * Say your cash spends ("200 for vegetables and 50 for auto"). Speech is turned into text on the
 * phone, the phone's AI splits it into entries, and nothing is saved until you check them and tap Save.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceEntryScreen(vm: MainViewModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val state by vm.voice.collectAsStateWithLifecycle()
    val speech = remember { OnDeviceSpeech(context) }
    var listening by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var modelMissing by remember { mutableStateOf(false) }
    val entries = remember { mutableStateListOf<EditableEntry>() }
    DisposableEffect(Unit) { onDispose { speech.stop(); vm.clearVoice() } }
    LaunchedEffect(state.entries) {
        entries.clear()
        state.entries?.forEach { entries.add(EditableEntry.of(it)) }
    }

    fun listen() {
        error = null
        partial = ""
        speech.start(object : OnDeviceSpeech.Listener {
            override fun onPartial(text: String) { partial = text }
            override fun onResult(text: String) { partial = text; vm.understandVoice(text) }
            override fun onError(message: String, needsModel: Boolean) {
                error = message
                modelMissing = needsModel
            }
            override fun onListening(on: Boolean) { listening = on }
        })
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else error = "Voice entry needs microphone permission."
    }
    fun mic() {
        if (listening) {
            speech.stop(); listening = false
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            listen()
        } else {
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Say your cash spends") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().screenContent(padding).verticalScroll(rememberScrollState()).padding(16.dp).testTag("voiceScreen"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "For example: \"200 for vegetables and 50 for auto\". Your voice is recognised on this phone only.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledIconButton(onClick = { mic() }, modifier = Modifier.size(72.dp).testTag("voiceMic")) {
                Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, if (listening) "Stop" else "Speak", Modifier.size(36.dp))
            }
            Text(if (listening) "Listening…" else "Tap the mic and speak", style = MaterialTheme.typography.labelLarge)
            val heard = partial.ifBlank { state.heard }
            if (heard.isNotBlank()) Text("“$heard”", style = MaterialTheme.typography.titleMedium)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (modelMissing) {
                OutlinedButton(onClick = {
                    error = if (speech.downloadModel()) "Downloading the offline speech model. Try again in a few minutes."
                    else "Download it in the phone's settings: search for \"offline speech recognition\"."
                    modelMissing = false
                }) { Text("Download the offline speech model") }
            }
            if (state.busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("  Splitting it into entries…")
                }
            }
            if (state.entries != null) {
                if (entries.isEmpty()) {
                    Text("I couldn't find any amounts in that. Try again, saying the rupees as numbers.")
                }
                entries.forEachIndexed { i, e -> EntryCard(e, onChange = { entries[i] = it }, onRemove = { entries.removeAt(i) }) }
                val valid = entries.mapNotNull { it.toEntry() }
                if (entries.isNotEmpty()) {
                    Text(
                        "Saved as cash spends for today. Check them first: nothing is saved until you tap Save.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { vm.saveVoiceEntries(valid); onDone() },
                        enabled = valid.size == entries.size,
                        modifier = Modifier.fillMaxWidth().testTag("voiceSave"),
                    ) { Text("Save ${entries.size} ${if (entries.size == 1) "entry" else "entries"}") }
                }
                TextButton(onClick = { vm.clearVoice(); partial = "" }) { Text("Start again") }
            }
        }
    }
}

/** An entry as the user edits it (amount as typed). */
private data class EditableEntry(val amount: String, val category: String, val note: String) {
    fun toEntry(): VoiceEntry? = parseRupees(amount)?.takeIf { it > 0 }?.let { VoiceEntry(it, category, note.trim()) }

    companion object {
        fun of(e: VoiceEntry) = EditableEntry(
            if (e.amountPaise % 100 == 0L) (e.amountPaise / 100).toString() else "%.2f".format(e.amountPaise / 100.0),
            e.category,
            e.note,
        )
    }
}

@Composable
private fun EntryCard(e: EditableEntry, onChange: (EditableEntry) -> Unit, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = e.amount,
                    onValueChange = { v -> onChange(e.copy(amount = v.filter { it.isDigit() || it == '.' || it == ',' })) },
                    label = { Text("Amount (₹)") },
                    singleLine = true,
                    isError = e.toEntry() == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Remove") }
            }
            Picker("Category", e.category, categoriesFor(false, e.category), { it }, { onChange(e.copy(category = it)) })
            OutlinedTextField(
                value = e.note,
                onValueChange = { onChange(e.copy(note = it)) },
                label = { Text("What for") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
