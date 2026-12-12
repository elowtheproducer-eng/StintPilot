package com.stintpilot.ui

import android.content.Intent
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
import com.stintpilot.strategy.RawCapturePolicy
import com.stintpilot.util.FolderCheckRouteResult
import com.stintpilot.util.RunFolderInfo
import com.stintpilot.util.StorageHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Section 10H Storage Manager:
 * - SAF Downloads/StintPilot folder grant & route badge
 * - Folder self-test (write, read, rename, list across all 3 routes)
 * - Free space & projected race log size
 * - Run folder list sorted by size, Export to .zip, Delete / Keep last N
 */
@Composable
fun StorageManagerPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf(StorageHome.activeRoute(context)) }
    var freeBytes by remember { mutableStateOf(StorageHome.freeSpaceBytes(context)) }
    var runs by remember { mutableStateOf(StorageHome.listRunFolders(context)) }
    var checkResults by remember { mutableStateOf<List<FolderCheckRouteResult>>(emptyList()) }
    var statusMsg by remember { mutableStateOf("") }

    val snap = ProfilePrefs.tunables.snapshot
    val rawPolicy = remember(snap) {
        runCatching { RawCapturePolicy.valueOf(snap.getString("log.raw_capture_policy", "AUTO")) }.getOrDefault(RawCapturePolicy.AUTO)
    }
    val fullMin = snap.getInt("log.full_capture_limit_min", 20)
    val rawCapMb = snap.getInt("log.raw_cap_mb", 300)
    val projected30m = StorageHome.projectedRaceBytes(30, rawPolicy, fullMin, rawCapMb)
    val projected60m = StorageHome.projectedRaceBytes(60, rawPolicy, fullMin, rawCapMb)

    val treeLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            StorageHome.saveTreeUri(context, uri)
            route = StorageHome.activeRoute(context)
            statusMsg = "Folder grant saved: ${route.label}"
        }
    }

    fun refresh() {
        route = StorageHome.activeRoute(context)
        freeBytes = StorageHome.freeSpaceBytes(context)
        runs = StorageHome.listRunFolders(context)
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Storage & Run Logs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Surface(color = Color(0xFF1C232E), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Active Route: ${route.label}", fontWeight = FontWeight.SemiBold, color = Color(0xFF35D099), fontSize = 13.sp)
                Text(
                    "Free space: ${freeBytes / (1024L * 1024L)} MB  •  Est. 30m race: ${projected30m / (1024L * 1024L)} MB  •  Est. 60m race: ${projected60m / (1024L * 1024L)} MB",
                    fontSize = 12.sp,
                    color = Color(0xFF8A94A3)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { treeLauncher.launch(null) }) { Text("Grant Downloads/StintPilot") }
                    OutlinedButton(onClick = {
                        scope.launch {
                            checkResults = withContext(Dispatchers.IO) { StorageHome.runFolderCheck(context) }
                            statusMsg = "Folder check completed."
                        }
                    }) { Text("Folder Check") }
                    if (StorageHome.persistedTreeUri(context) != null) {
                        TextButton(onClick = {
                            StorageHome.clearTreeUri(context)
                            refresh()
                            statusMsg = "Cleared SAF folder grant."
                        }) { Text("Clear Grant") }
                    }
                }
            }
        }

        if (checkResults.isNotEmpty()) {
            Surface(color = Color(0xFF131820), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Folder Self-Test Results", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    checkResults.forEach { r ->
                        val ok = r.writeOk && r.readOk
                        val color = if (ok) Color(0xFF35D099) else Color(0xFFFFB020)
                        Text(
                            "${r.route.name}: write=${r.writeOk} read=${r.readOk} rename=${r.renameOk} list=${r.listOk} — ${r.detail}",
                            fontSize = 11.sp,
                            color = color
                        )
                    }
                }
            }
        }

        if (statusMsg.isNotEmpty()) {
            Text(statusMsg, color = Color(0xFF35D099), style = MaterialTheme.typography.bodySmall)
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Saved Run Folders (${runs.size})", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(
                    enabled = runs.size > 5,
                    onClick = {
                        scope.launch {
                            val deleted = withContext(Dispatchers.IO) {
                                val byDate = runs.sortedByDescending { it.lastModifiedMs }
                                var n = 0
                                for (i in 5 until byDate.size) {
                                    if (StorageHome.deleteRunFolder(byDate[i])) n++
                                }
                                n
                            }
                            refresh()
                            statusMsg = "Deleted $deleted older run(s), kept last 5."
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) { Text("Keep Last 5", fontSize = 11.sp) }
                OutlinedButton(onClick = { refresh() }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                    Text("Refresh", fontSize = 11.sp)
                }
            }
        }

        if (runs.isEmpty()) {
            Text("No run folders found yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF8A94A3))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                runs.forEach { info ->
                    RunFolderRow(
                        info = info,
                        onExport = {
                            scope.launch {
                                val zip = withContext(Dispatchers.IO) { StorageHome.exportRunToZip(context, info.name) }
                                statusMsg = if (zip != null) "Exported ${zip.name} to exports/" else "Export failed"
                            }
                        },
                        onDelete = {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { StorageHome.deleteRunFolder(info) }
                                refresh()
                                statusMsg = if (ok) "Deleted ${info.name}" else "Could not delete ${info.name}"
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RunFolderRow(
    info: RunFolderInfo,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val mb = info.sizeBytes / (1024f * 1024f)
    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(info.name, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text(String.format(java.util.Locale.US, "%.2f MB • %s", mb, info.route.name), fontSize = 11.sp, color = Color(0xFF8A94A3))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = onExport, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("Export .zip", fontSize = 11.sp)
                }
                TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("Delete", fontSize = 11.sp, color = Color(0xFFFF4D4D))
                }
            }
        }
    }
}
