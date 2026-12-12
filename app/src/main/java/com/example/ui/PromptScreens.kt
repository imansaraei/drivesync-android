package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.RadioButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.LaunchedEffect
import com.example.ai.GeminiNotesEngine
import com.example.ai.MeetingNotes
import com.example.data.model.Prompt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptLibraryScreen(
    viewModel: VoiceNotesViewModel,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val prompts by viewModel.prompts.collectAsState()
    val defaultPrompt by viewModel.defaultPrompt.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Prompt library") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { onOpen("new") },
                icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                text = { Text("New prompt") },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    "Each recording is transcribed once; prompts then turn the transcript into notes. Choose which " +
                        "prompt new recordings use. To run another prompt on a recording, open it and tap " +
                        "“Prompts and folders…”, or open a prompt and run it on many recordings at once.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item { TranscriptionRulesCard() }
            items(prompts, key = { it.id }) { p ->
                val isDefault = p.id == defaultPrompt?.id
                Card(onClick = { onOpen(p.id.toString()) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                p.name, style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (p.isBuiltIn) Badge("Built-in")
                            if (isDefault) {
                                Spacer(Modifier.width(6.dp))
                                Badge("Default", highlight = true)
                            }
                        }
                        Text(
                            p.text, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        if (!isDefault) {
                            TextButton(onClick = { viewModel.setDefaultPrompt(p) }) { Text("Use for new recordings") }
                        }
                    }
                }
            }
        }
    }
}

/**
 * [arg] is "new", a prompt id, or "copy:<id>" (duplicate a prompt, e.g. a read-only built-in, to edit it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptEditorScreen(
    viewModel: VoiceNotesViewModel,
    snackbar: SnackbarHostState,
    arg: String,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val prompts by viewModel.prompts.collectAsState()
    val defaultPrompt by viewModel.defaultPrompt.collectAsState()
    val copyOf = arg.removePrefix("copy:").takeIf { arg.startsWith("copy:") }?.toLongOrNull()
    val editId = arg.toLongOrNull()
    val source = prompts.firstOrNull { it.id == (copyOf ?: editId) }

    // Wait for the library to load before seeding the form.
    if ((copyOf != null || editId != null) && source == null) {
        Scaffold(topBar = { TopAppBar(title = { Text("Prompt") }, navigationIcon = { BackButton(onBack) }) }) {
            Spacer(Modifier.fillMaxSize().padding(it))
        }
        return
    }

    val existing = if (editId != null) source else null
    val readOnly = existing?.isBuiltIn == true
    var name by rememberSaveable(arg) {
        mutableStateOf(existing?.name ?: source?.let { "${it.name} (copy)" } ?: "")
    }
    var text by rememberSaveable(arg) { mutableStateOf(source?.text ?: "") }
    var makeDefault by rememberSaveable(arg) { mutableStateOf(existing != null && existing.id == defaultPrompt?.id) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "New prompt" else if (readOnly) existing.name else "Edit prompt") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (readOnly) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Built-in template (read-only). Duplicate it to make your own version.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium) {
                    SelectionContainer {
                        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }
                RunOnRecordingsButton(viewModel, existing!!)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onOpen("copy:${existing.id}") }) { Text("Duplicate & edit") }
                    if (existing!!.id != defaultPrompt?.id) {
                        OutlinedButton(onClick = { viewModel.setDefaultPrompt(existing) }) { Text("Use for new recordings") }
                    }
                }
            } else {
                Text(
                    "Sent to Gemini with the audio. Your prompt decides everything, including the sections: list " +
                        "the headings you want (e.g. ## Summary, ## Action items, ## Transcript). The app only asks " +
                        "Gemini to start with a “# Title” line, used to name the Doc.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text("Prompt") },
                    placeholder = {
                        Text(
                            "e.g. Write in Persian with these sections: ## Context, ## What was agreed, " +
                                "## Open questions, ## Next steps (with owners), ## Transcript (with timestamps)."
                        )
                    },
                    minLines = 10, maxLines = 30,
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = makeDefault, onCheckedChange = { makeDefault = it })
                    Text("Use for new recordings")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val base = existing ?: Prompt(name = "", text = "")
                            viewModel.savePrompt(base.copy(name = name, text = text), makeDefault) { onBack() }
                        },
                        enabled = text.isNotBlank(),
                    ) { Text("Save") }
                    if (existing != null) {
                        OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
                    }
                }
            }
            if (!readOnly && existing != null) {
                HorizontalDivider()
                Text(
                    "Runs the saved version of this prompt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                RunOnRecordingsButton(viewModel, existing)
            }
            Spacer(Modifier.size(24.dp))
        }
    }

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${existing.name}”?") },
            text = {
                Text(
                    if (existing.id == defaultPrompt?.id) "New recordings will go back to the built-in Meeting notes prompt."
                    else "Existing notes made with it are not affected."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; viewModel.deletePrompt(existing); onBack() }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
}

@Composable
internal fun Badge(label: String, highlight: Boolean = false) {
    Surface(
        color = if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

/** The fixed transcription instructions, shown read-only so it's clear what the first step does. */
@Composable
private fun TranscriptionRulesCard() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Transcription", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Badge("Fixed")
            }
            Text(
                "Verbatim, never translated; Persian stays in Persian script, English in English, mixed speech as spoken.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
            if (expanded) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    SelectionContainer {
                        Text(
                            GeminiNotesEngine.TRANSCRIPTION_PROMPT,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

private enum class RunRange(val label: String, val days: Long?) {
    WEEK("Last 7 days", 7), MONTH("Last 30 days", 30), ALL("All recordings", null), CUSTOM("Custom dates…", null)
}

/** Runs a prompt on every recording in a period, after showing how many that is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RunOnRecordingsButton(viewModel: VoiceNotesViewModel, prompt: Prompt) {
    var open by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf(RunRange.WEEK) }
    var pickingDates by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var count by remember { mutableStateOf<Int?>(null) }

    fun bounds(): Pair<Long, Long>? {
        val now = System.currentTimeMillis() / 1000
        return when (range) {
            RunRange.ALL -> 0L to now
            RunRange.CUSTOM -> custom
            else -> (now - range.days!! * 86_400) to now
        }
    }

    OutlinedButton(onClick = { open = true }) { Text("Run on existing recordings…") }

    if (open) {
        LaunchedEffect(range, custom) {
            count = bounds()?.let { (from, to) -> viewModel.countInRange(from, to) }
        }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text("Run “${prompt.name}”") },
            text = {
                Column {
                    RunRange.entries.forEach { r ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = r == range,
                                    onClick = { range = r; if (r == RunRange.CUSTOM) pickingDates = true },
                                    role = Role.RadioButton,
                                )
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = r == range, onClick = null)
                            Text(
                                if (r == RunRange.CUSTOM && custom != null) {
                                    "${MeetingNotes.formatDate(custom!!.first * 1000).substringBefore(",")} – " +
                                        MeetingNotes.formatDate(custom!!.second * 1000).substringBefore(",")
                                } else r.label,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    Text(
                        when (val n = count) {
                            null -> "Pick the dates."
                            0 -> "No recordings in this period."
                            else -> "$n recording(s). Each gets a new “… - ${prompt.name}” file and Doc " +
                                "(earlier ones are kept). They run one at a time; each uses one Gemini request."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        bounds()?.let { (from, to) -> viewModel.runPromptOnRange(prompt, from, to) }
                        open = false
                    },
                    enabled = (count ?: 0) > 0,
                ) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        )
    }

    if (pickingDates) {
        val state = rememberDateRangePickerState()
        DatePickerDialog(
            onDismissRequest = { pickingDates = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val start = state.selectedStartDateMillis
                        val end = state.selectedEndDateMillis ?: start
                        if (start != null && end != null) {
                            // Picker dates are UTC midnights; include the whole end day.
                            custom = start / 1000 to (end / 1000 + 86_399)
                        }
                        pickingDates = false
                    },
                    enabled = state.selectedStartDateMillis != null,
                ) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickingDates = false }) { Text("Cancel") } },
        ) {
            DateRangePicker(state = state, modifier = Modifier.weight(1f))
        }
    }
}
