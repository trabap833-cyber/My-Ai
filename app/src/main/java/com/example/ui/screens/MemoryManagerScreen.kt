package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.MemoryNote
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.EmeraldSuccess
import com.example.ui.theme.NeonCyan

private val MEMORY_CATEGORIES = listOf("Preference", "Language", "Project", "Personal")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryManagerScreen(
    customInstructions: String,
    memoryNotes: List<MemoryNote>,
    encryptLocalStorage: Boolean,
    cloudSyncEnabled: Boolean,
    pendingSyncCount: Int,
    onBack: () -> Unit,
    onSaveCustomInstructions: (String) -> Unit,
    onAddMemoryNote: (content: String, category: String) -> Unit,
    onDeleteMemoryNote: (String) -> Unit,
    onClearMemoryNotes: () -> Unit,
    onToggleEncryptLocalStorage: (Boolean) -> Unit,
    onToggleCloudSync: (Boolean) -> Unit,
    onFlushSyncNow: () -> Unit,
    onClearLocalOnlyChats: () -> Unit
) {
    BackHandler { onBack() }

    var instructionsDraft by remember(customInstructions) { mutableStateOf(customInstructions) }
    var noteDraft by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(MEMORY_CATEGORIES.first()) }
    var showClearNotesDialog by remember { mutableStateOf(false) }
    var showClearLocalChatsDialog by remember { mutableStateOf(false) }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Memory & Privacy Vault", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("memory_manager_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Custom Instructions Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Psychology, contentDescription = null, tint = ElectricBlue)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Custom Assistant Instructions",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tell MY AI how you prefer answers formatted across both Online Gemini and Offline Local LLM sessions.",
                            style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = instructionsDraft,
                            onValueChange = { instructionsDraft = it },
                            placeholder = {
                                Text("e.g. Always keep replies concise, use Roman Urdu when I write Roman Urdu, and explain Kotlin examples clearly.")
                            },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("custom_instructions_input")
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = { onSaveCustomInstructions(instructionsDraft.trim()) },
                            modifier = Modifier.testTag("save_custom_instructions_button")
                        ) {
                            Text("Save Instructions")
                        }
                    }
                }

                // Memory Notes Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Saved Memory Notes (${memoryNotes.size})",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            if (memoryNotes.isNotEmpty()) {
                                TextButton(onClick = { showClearNotesDialog = true }) {
                                    Text("Clear All", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        Text(
                            text = "Stored locally in Room (optionally AES-256 encrypted) and included in prompt context when helpful.",
                            style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MEMORY_CATEGORIES.forEach { category ->
                                FilterChip(
                                    selected = selectedCategory == category,
                                    onClick = { selectedCategory = category },
                                    label = { Text(category) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = noteDraft,
                                onValueChange = { noteDraft = it },
                                placeholder = { Text("Add a fact or preference to remember…") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("add_memory_note_input")
                            )
                            Button(
                                onClick = {
                                    if (noteDraft.isNotBlank()) {
                                        onAddMemoryNote(noteDraft.trim(), selectedCategory)
                                        noteDraft = ""
                                    }
                                },
                                enabled = noteDraft.isNotBlank(),
                                modifier = Modifier.testTag("add_memory_note_button")
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = "Save note")
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        if (memoryNotes.isEmpty()) {
                            Text(
                                text = "No memory notes yet. Add preferences, recurring projects, or preferred languages above.",
                                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                memoryNotes.forEach { note ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = note.category,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = NeonCyan,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                )
                                                Text(
                                                    text = note.content,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                            IconButton(onClick = { onDeleteMemoryNote(note.id) }) {
                                                Icon(
                                                    imageVector = Icons.Filled.DeleteOutline,
                                                    contentDescription = "Delete memory note",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Local Encryption & Cloud Sync Control Card
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Lock, contentDescription = null, tint = EmeraldSuccess)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Privacy Encryption & Cloud Sync",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("AES-256-GCM Local Encryption", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Encrypts newly stored offline messages and memory notes in Android app-private storage",
                                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                            Switch(
                                checked = encryptLocalStorage,
                                onCheckedChange = onToggleEncryptLocalStorage,
                                modifier = Modifier.testTag("encrypt_local_storage_switch")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Firebase Cloud Sync", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Offline-created chats remain strictly Local-Only unless you choose Sync to Cloud from the chat menu.",
                                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                                )
                            }
                            Switch(
                                checked = cloudSyncEnabled,
                                onCheckedChange = onToggleCloudSync,
                                modifier = Modifier.testTag("cloud_sync_switch")
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onFlushSyncNow,
                                modifier = Modifier.weight(1f).testTag("flush_cloud_sync_button")
                            ) {
                                Icon(Icons.Filled.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(if (pendingSyncCount > 0) "Sync ($pendingSyncCount)" else "Sync Queue")
                            }
                            OutlinedButton(
                                onClick = { showClearLocalChatsDialog = true },
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.weight(1f).testTag("clear_local_chats_button")
                            ) {
                                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Clear Local Chats")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showClearNotesDialog) {
        AlertDialog(
            onDismissRequest = { showClearNotesDialog = false },
            title = { Text("Clear All Memory Notes?") },
            text = { Text("All saved local memory notes will be permanently deleted from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearNotesDialog = false
                        onClearMemoryNotes()
                    }
                ) {
                    Text("Clear Notes", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearNotesDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showClearLocalChatsDialog) {
        AlertDialog(
            onDismissRequest = { showClearLocalChatsDialog = false },
            title = { Text("Delete Local-Only Offline Chats?") },
            text = { Text("This deletes conversations marked Local Only from your device. Cloud-synced chats remain untouched.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocalChatsDialog = false
                        onClearLocalOnlyChats()
                    }
                ) {
                    Text("Delete Local Chats", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLocalChatsDialog = false }) { Text("Cancel") }
            }
        )
    }
}
