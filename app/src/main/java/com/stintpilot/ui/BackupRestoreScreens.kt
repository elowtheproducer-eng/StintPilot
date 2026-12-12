package com.stintpilot.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.BackupPreview
import com.stintpilot.strategy.ParseBackupResult
import com.stintpilot.strategy.ProfileBackup
import com.stintpilot.strategy.RestoreMode
import com.stintpilot.strategy.RestoreSelection
import com.stintpilot.util.StorageHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Section 10H Backup & Restore panel:
 * - Backup now (writes to Downloads/StintPilot/backups/ + Save-as picker)
 * - Auto-backup status
 * - List recent backups + Load from file picker
 * - Restore preview with diff count, per-section Replace/Merge, and Undo Last Restore
 */
@Composable
fun BackupRestorePanel(
    onChanged: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var statusMsg by remember { mutableStateOf("") }
    var backups by remember { mutableStateOf(ProfilePrefs.listBackups()) }
    var activePreview by remember { mutableStateOf<BackupPreview?>(null) }
    var previewTitle by remember { mutableStateOf("") }
    var confirmGlobalReset by remember { mutableStateOf<String?>(null) }

    var modeCore by remember { mutableStateOf(RestoreMode.REPLACE) }
    var modeTunables by remember { mutableStateOf(RestoreMode.REPLACE) }
    var modeBinds by remember { mutableStateOf(RestoreMode.REPLACE) }
    var includeLearned by remember { mutableStateOf(true) }
    var includePlans by remember { mutableStateOf(true) }

    val saveAsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = ProfilePrefs.exportBackupJson()
                        context.contentResolver.openOutputStream(uri)?.use {
                            it.write(json.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                }
                statusMsg = if (ok) "Exported backup to selected file." else "Failed to write backup file."
            }
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    }.getOrNull()
                }
                if (raw.isNullOrBlank()) {
                    statusMsg = "Could not read selected file."
                } else {
                    when (val res = ProfileBackup.parseAndPreview(raw, ProfilePrefs.tunables)) {
                        is ParseBackupResult.Ok -> {
                            activePreview = res.preview
                            previewTitle = uri.lastPathSegment ?: "Picked file"
                            statusMsg = "Preview ready (${res.preview.diffs.size} differences)."
                        }
                        is ParseBackupResult.Error -> statusMsg = res.message
                    }
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Backup & Restore", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "Auto-backups run before every reset, restore, or tuning reload (keeps last ${ProfilePrefs.tunables.snapshot.getInt("backup.auto_keep_count", 10)} + ${ProfilePrefs.tunables.snapshot.getInt("backup.auto_daily_days", 14)} daily).",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF8A94A3)
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    val fileName = ProfilePrefs.suggestedBackupFileName()
                    val route = withContext(Dispatchers.IO) {
                        val json = ProfilePrefs.exportBackupJson()
                        ProfilePrefs.takeAutoBackup("manual")
                        StorageHome.writeText(context, listOf(StorageHome.DIR_BACKUPS), fileName, "application/json", json)
                    }
                    backups = ProfilePrefs.listBackups()
                    statusMsg = "Saved $fileName via ${route.label}"
                }
            }) { Text("Backup Now") }

            OutlinedButton(onClick = {
                saveAsLauncher.launch(ProfilePrefs.suggestedBackupFileName())
            }) { Text("Save As...") }

            OutlinedButton(onClick = {
                openBackupLauncher.launch(arrayOf("application/json", "*/*"))
            }) { Text("Open Backup File") }

            if (!ProfilePrefs.lastPreRestoreBackupJson.isNullOrBlank()) {
                OutlinedButton(onClick = {
                    ProfilePrefs.undoLastRestoreAsync { ok, msg ->
                        statusMsg = msg
                        if (ok) onChanged()
                    }
                }) { Text("Undo Last Restore") }
            }
        }

        if (statusMsg.isNotEmpty()) {
            Text(statusMsg, color = Color(0xFF35D099), style = MaterialTheme.typography.bodySmall)
        }

        if (activePreview != null) {
            val prev = activePreview!!
            Surface(
                color = Color(0xFF1C232E),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Restore Preview: $previewTitle", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        "Schema v${prev.schema} • App ${prev.appVersion} • Created ${prev.createdAt.ifBlank { "unknown" }} • ${prev.diffs.size} diff(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF8A94A3)
                    )
                    if (prev.diffs.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            prev.diffs.take(12).forEach { d ->
                                Text(
                                    "${d.section}.${d.key}: ${d.currentValue} -> ${d.backupValue}",
                                    fontSize = 11.sp,
                                    color = Color(0xFFFFB020)
                                )
                            }
                            if (prev.diffs.size > 12) {
                                Text("...and ${prev.diffs.size - 12} more", fontSize = 11.sp, color = Color(0xFF8A94A3))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Profiles & Limits:", fontSize = 12.sp, modifier = Modifier.width(130.dp))
                        FilterChip(selected = modeCore == RestoreMode.REPLACE, onClick = { modeCore = RestoreMode.REPLACE }, label = { Text("Replace") })
                        FilterChip(selected = modeCore == RestoreMode.MERGE, onClick = { modeCore = RestoreMode.MERGE }, label = { Text("Merge") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Tunables & Modes:", fontSize = 12.sp, modifier = Modifier.width(130.dp))
                        FilterChip(selected = modeTunables == RestoreMode.REPLACE, onClick = { modeTunables = RestoreMode.REPLACE }, label = { Text("Replace") })
                        FilterChip(selected = modeTunables == RestoreMode.MERGE, onClick = { modeTunables = RestoreMode.MERGE }, label = { Text("Merge") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Controller Binds:", fontSize = 12.sp, modifier = Modifier.width(130.dp))
                        FilterChip(selected = modeBinds == RestoreMode.REPLACE, onClick = { modeBinds = RestoreMode.REPLACE }, label = { Text("Replace") })
                        FilterChip(selected = modeBinds == RestoreMode.MERGE, onClick = { modeBinds = RestoreMode.MERGE }, label = { Text("Merge") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeLearned, onCheckedChange = { includeLearned = it })
                            Text("Include learned data", fontSize = 12.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includePlans, onCheckedChange = { includePlans = it })
                            Text("Include race plans", fontSize = 12.sp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val sel = RestoreSelection(
                                assistLimits = modeCore,
                                profileOverrides = modeCore,
                                strategyLearning = if (includeLearned) modeCore else null,
                                controllerSettings = modeCore,
                                tunables = modeTunables,
                                bindings = modeBinds,
                                modeLevels = modeTunables,
                                setups = modeTunables,
                                favourites = modeTunables,
                                trackNames = modeTunables,
                                learned = if (includeLearned) modeTunables else null,
                                racePlans = if (includePlans) modeTunables else null
                            )
                            ProfilePrefs.restoreFromPreviewAsync(prev, sel) { ok, msg ->
                                statusMsg = msg
                                if (ok) {
                                    activePreview = null
                                    onChanged()
                                }
                            }
                        }) { Text("Apply Restore") }
                        OutlinedButton(onClick = { activePreview = null }) { Text("Cancel") }
                    }
                }
            }
        }

        Text("Recent Auto & Manual Backups", style = MaterialTheme.typography.titleSmall)
        if (backups.isEmpty()) {
            Text("No saved backups yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8A94A3))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                backups.take(15).forEach { (name, file) ->
                    BackupRow(name = name, file = file, onPreview = { raw ->
                        when (val res = ProfileBackup.parseAndPreview(raw, ProfilePrefs.tunables)) {
                            is ParseBackupResult.Ok -> {
                                activePreview = res.preview
                                previewTitle = name
                                statusMsg = "Previewing $name (${res.preview.diffs.size} diffs)"
                            }
                            is ParseBackupResult.Error -> statusMsg = res.message
                        }
                    })
                }
            }
        }

        HorizontalDivider(color = Color(0xFF26303D))
        Text("Resets (auto-backups run first)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirmGlobalReset = "learning" }) { Text("Reset Learning") }
            OutlinedButton(onClick = { confirmGlobalReset = "controller" }) { Text("Reset Controller") }
            OutlinedButton(onClick = { confirmGlobalReset = "all" }) { Text("Reset All", color = Color(0xFFFF4D4D)) }
        }

        confirmGlobalReset?.let { kind ->
            val title = when (kind) {
                "learning" -> "Reset Strategy Learning?"
                "controller" -> "Reset Controller & Presets?"
                else -> "Reset Everything?"
            }
            val desc = when (kind) {
                "learning" -> "Clears learned fuel/wear multipliers across all games. An auto-backup is saved first."
                "controller" -> "Resets controller tuning and steering presets to defaults. An auto-backup is saved first."
                else -> "Resets all profiles, limits, tunables, binds, and controller presets. An auto-backup is saved first."
            }
            AlertDialog(
                onDismissRequest = { confirmGlobalReset = null },
                title = { Text(title) },
                text = { Text(desc) },
                confirmButton = {
                    Button(onClick = {
                        confirmGlobalReset = null
                        val cb: (Boolean, String) -> Unit = { ok, m ->
                            statusMsg = m
                            if (ok) onChanged()
                        }
                        when (kind) {
                            "learning" -> ProfilePrefs.resetStrategyLearningAsync(cb)
                            "controller" -> ProfilePrefs.resetControllerSettingsAsync(cb)
                            else -> ProfilePrefs.resetEverythingAsync(cb)
                        }
                    }) { Text("Confirm") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmGlobalReset = null }) { Text("Cancel") }
                }
            )
        }
    }
}

@Composable
private fun BackupRow(name: String, file: File, onPreview: (String) -> Unit) {
    val kb = (file.length() / 1024L).coerceAtLeast(1L)
    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text("${kb} KB", fontSize = 11.sp, color = Color(0xFF8A94A3))
            }
            OutlinedButton(
                onClick = {
                    val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
                    if (raw.isNotEmpty()) onPreview(raw)
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) { Text("Preview / Restore", fontSize = 11.sp) }
        }
    }
}
