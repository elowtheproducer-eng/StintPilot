package com.stintpilot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.*
import com.stintpilot.util.StorageHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Section 10C / 11F / 11G Test & Review Screen:
 * - One-thumb marker buttons with 5s / 10s / 30s lookback & Undo
 * - Review list for auto-markers & manual notes (Confirm / Edit / Remove)
 * - Session Setup Card
 * - Live detector readout + Assist-off-for-lap toggle
 * - Live RPM & lift nudges
 * - 11G Shift Audit panel (Freeze / Reset / Range)
 * - Randomized ConditionSchedule toggle
 * - 1-tap Export current run .zip
 */
@Composable
fun TestAndReviewDialog(
    hub: StintHub,
    markerStore: MarkerStore,
    conditionSchedule: ConditionSchedule,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var lookbackS by remember { mutableStateOf(ProfilePrefs.tunables.snapshot.getInt("markers.default_lookback_s", 10)) }
    var tick by remember { mutableStateOf(0) }
    var statusMsg by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            color = Color(0xFF0B0E14),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Test, Markers & Audit", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF35D099))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Markers & Live") })
                        FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Review (${markerStore.allMarkers().size})") })
                        FilterChip(selected = tab == 2, onClick = { tab = 2 }, label = { Text("Session Card & Schedule") })
                        FilterChip(selected = tab == 3, onClick = { tab = 3 }, label = { Text("11G Shift Audit") })
                    }
                    Button(onClick = onDismiss) { Text("Close") }
                }

                if (statusMsg.isNotEmpty()) {
                    Text(statusMsg, fontSize = 12.sp, color = Color(0xFF35D099))
                }

                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (tab) {
                        0 -> MarkersAndLiveTab(
                            hub = hub,
                            markerStore = markerStore,
                            lookbackS = lookbackS,
                            onLookbackChange = { lookbackS = it },
                            onStatus = { statusMsg = it; tick++ },
                            onExportLatest = {
                                scope.launch {
                                    val latest = withContext(Dispatchers.IO) {
                                        StorageHome.listRunFolders(context).maxByOrNull { it.lastModifiedMs }
                                    }
                                    if (latest == null) {
                                        statusMsg = "No run folder found to export."
                                    } else {
                                        val zip = withContext(Dispatchers.IO) { StorageHome.exportRunToZip(context, latest.name) }
                                        statusMsg = if (zip != null) "Exported ${zip.name}" else "Export failed."
                                    }
                                }
                            }
                        )
                        1 -> ReviewMarkersTab(markerStore = markerStore, tick = tick, onChanged = { tick++ })
                        2 -> SessionCardAndScheduleTab(markerStore = markerStore, conditionSchedule = conditionSchedule, onStatus = { statusMsg = it })
                        3 -> ShiftAuditTab(hub = hub, onStatus = { statusMsg = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkersAndLiveTab(
    hub: StintHub,
    markerStore: MarkerStore,
    lookbackS: Int,
    onLookbackChange: (Int) -> Unit,
    onStatus: (String) -> Unit,
    onExportLatest: () -> Unit
) {
    var assistOff by remember { mutableStateOf(hub.assistOffForLap) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Lookback:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
        listOf(5, 10, 30).forEach { s ->
            FilterChip(selected = lookbackS == s, onClick = { onLookbackChange(s) }, label = { Text("${s}s") })
        }
        Spacer(Modifier.weight(1f))
        OutlinedButton(onClick = {
            val removed = markerStore.undoLast()
            onStatus(if (removed != null) "Removed marker: ${removed.kind.label}" else "No markers to undo.")
        }) { Text("Undo Last Marker") }
        Button(onClick = onExportLatest) { Text("Export Run .zip") }
    }

    val manualKinds = remember { MarkerKind.entries.filter { !it.autoDetectedDefault } }
    manualKinds.chunked(4).forEach { rowKinds ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            rowKinds.forEach { kind ->
                Button(
                    onClick = {
                        val f = hub.forecast
                        markerStore.addMarker(
                            kind = kind,
                            wallMs = System.currentTimeMillis(),
                            sessionTimeS = 0f,
                            lookbackS = lookbackS,
                            lapNumber = f.lap,
                            lapDistanceM = 0f
                        )
                        onStatus("Marked ${kind.label} (-${lookbackS}s, Lap ${f.lap})")
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(kind.label, fontSize = 11.sp, maxLines = 1) }
            }
        }
    }

    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Live Controls & Nudges", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Assist OFF for this lap", fontSize = 12.sp)
                Switch(checked = assistOff, onCheckedChange = {
                    assistOff = it
                    hub.assistOffForLap = it
                })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val cur = ProfilePrefs.tunables.snapshot.getInt("autoshift.rpm_offset", 0)
                    ProfilePrefs.tunables.setValue("autoshift.rpm_offset", cur - 50, "nudge", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus("Shift offset: ${cur - 50} rpm")
                }) { Text("Shift -50 RPM") }
                OutlinedButton(onClick = {
                    val cur = ProfilePrefs.tunables.snapshot.getInt("autoshift.rpm_offset", 0)
                    ProfilePrefs.tunables.setValue("autoshift.rpm_offset", cur + 50, "nudge", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus("Shift offset: ${cur + 50} rpm")
                }) { Text("Shift +50 RPM") }
                val liftStep = ProfilePrefs.tunables.snapshot.getFloat("fuel.lift_nudge_step_m", 10f)
                OutlinedButton(onClick = {
                    val cur = ProfilePrefs.tunables.snapshot.getFloat("fuel.lift_manual_m", 0f)
                    val next = (cur - liftStep).coerceIn(0f, 200f)
                    ProfilePrefs.tunables.setValue("fuel.lift_manual_m", next, "nudge", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus(String.format(Locale.US, "Manual lift: %.0fm", next))
                }) { Text("Lift -${liftStep.toInt()}m") }
                OutlinedButton(onClick = {
                    val cur = ProfilePrefs.tunables.snapshot.getFloat("fuel.lift_manual_m", 0f)
                    val next = (cur + liftStep).coerceIn(0f, 200f)
                    ProfilePrefs.tunables.setValue("fuel.lift_manual_m", next, "nudge", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus(String.format(Locale.US, "Manual lift: %.0fm", next))
                }) { Text("Lift +${liftStep.toInt()}m") }
            }
            Text("Live Detector: ${hub.liveDetectorSummary.ifBlank { "waiting for telemetry" }}", fontSize = 11.sp, color = Color(0xFF8A94A3))
            if (hub.fuelSaveStatusText.isNotBlank()) {
                Text("Fuel Save: ${hub.fuelSaveStatusText}", fontSize = 11.sp, color = Color(0xFF35D099))
            }
        }
    }
}

@Composable
private fun ReviewMarkersTab(markerStore: MarkerStore, tick: Int, onChanged: () -> Unit) {
    val list = remember(tick) { markerStore.allMarkers().asReversed() }
    if (list.isEmpty()) {
        Text("No markers recorded in this session yet.", color = Color(0xFF8A94A3), fontSize = 12.sp)
        return
    }
    list.forEach { m ->
        var noteText by remember(m.id, tick) { mutableStateOf(m.note) }
        Surface(color = Color(0xFF131820), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${m.kind.label} • Lap ${m.lapNumber} • -${m.lookbackS}s ${if (m.confirmed) "✓" else "(unconfirmed)"}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (m.confirmed) Color(0xFF35D099) else Color(0xFFFFB020)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!m.confirmed) {
                            OutlinedButton(onClick = { markerStore.confirmMarker(m.id); onChanged() }) { Text("Confirm", fontSize = 11.sp) }
                        }
                        TextButton(onClick = { markerStore.removeMarker(m.id); onChanged() }) { Text("Remove", fontSize = 11.sp, color = Color(0xFFFF4D4D)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it },
                        label = { Text("Note") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = { markerStore.updateMarker(m.id, note = noteText); onChanged() }) { Text("Save", fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
private fun SessionCardAndScheduleTab(
    markerStore: MarkerStore,
    conditionSchedule: ConditionSchedule,
    onStatus: (String) -> Unit
) {
    val cur = markerStore.setupCard
    var purpose by remember { mutableStateOf(cur.runPurpose) }
    var compound by remember { mutableStateOf(cur.manualCompound) }
    var totalLapsText by remember { mutableStateOf(if (cur.manualTotalLaps > 0) cur.manualTotalLaps.toString() else "") }
    var wearSetting by remember { mutableStateOf(cur.gameTireWearSetting) }
    var fuelSetting by remember { mutableStateOf(cur.gameFuelBurnSetting) }
    var aiDiff by remember { mutableStateOf(cur.aiDifficulty) }
    var notes by remember { mutableStateOf(cur.trackConditionsNote) }
    var schedEnabled by remember { mutableStateOf(conditionSchedule.enabled) }
    var schedTick by remember { mutableStateOf(0) }
    val entries = remember(schedTick) { conditionSchedule.entries() }

    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Session Setup Card", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(purpose, { purpose = it }, label = { Text("Purpose (Race/Test/Soak)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(compound, { compound = it }, label = { Text("Manual Compound") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(totalLapsText, { totalLapsText = it }, label = { Text("Manual Laps") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(wearSetting, { wearSetting = it }, label = { Text("Tire Wear Setting") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(fuelSetting, { fuelSetting = it }, label = { Text("Fuel Burn Setting") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(aiDiff, { aiDiff = it }, label = { Text("AI Difficulty") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(notes, { notes = it }, label = { Text("Track Conditions & Notes") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = {
                markerStore.setupCard = cur.copy(
                    runPurpose = purpose.ifBlank { "Race" },
                    manualCompound = compound,
                    manualTotalLaps = totalLapsText.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                    gameTireWearSetting = wearSetting.ifBlank { "Standard" },
                    gameFuelBurnSetting = fuelSetting.ifBlank { "Standard" },
                    aiDifficulty = aiDiff,
                    trackConditionsNote = notes
                )
                onStatus("Updated session setup card.")
            }) { Text("Save Session Card") }
        }
    }

    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Randomized Condition Schedule (10C)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Switch(checked = schedEnabled, onCheckedChange = {
                    schedEnabled = it
                    conditionSchedule.enabled = it
                    if (it && conditionSchedule.entries().isEmpty()) {
                        conditionSchedule.generate(seed = System.currentTimeMillis())
                        schedTick++
                    }
                    onStatus(if (it) "Condition schedule enabled." else "Condition schedule paused.")
                })
            }
            Button(onClick = {
                conditionSchedule.generate(seed = System.currentTimeMillis())
                schedTick++
                onStatus("Generated ${conditionSchedule.entries().size} randomized lap conditions.")
            }) { Text("Generate Balanced Schedule") }
            entries.take(16).forEachIndexed { idx, cond ->
                Text(
                    "Lap ${idx + 2}: ${cond.label} (${cond.mode.name} ${cond.level.symbol}, assist=${if (cond.assistEnabled) "ON" else "OFF"})",
                    fontSize = 12.sp,
                    color = Color(0xFF8A94A3)
                )
            }
        }
    }
}

@Composable
private fun ShiftAuditTab(hub: StintHub, onStatus: (String) -> Unit) {
    val snap = ProfilePrefs.tunables.snapshot
    var frozen by remember { mutableStateOf(snap.getBool("autoshift.audit_frozen", false)) }

    Surface(color = Color(0xFF131820), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("11G Shift Timing Self-Audit", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF35D099))
            Text(HudModel.autoShiftSummaryLine(hub), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (hub.autoShiftLastAdjustReason.isNotBlank()) {
                Text("Last adjustment: ${hub.autoShiftLastAdjustReason}", fontSize = 12.sp, color = Color(0xFFFFB020))
            }
            if (hub.autoShiftLastDecision.isNotBlank()) {
                Text("Last shift decision: ${hub.autoShiftLastDecision}", fontSize = 11.sp, color = Color(0xFF8A94A3))
            }
            if (hub.autoShiftMacroTimelineText.isNotBlank()) {
                Text("Macro: ${hub.autoShiftMacroTimelineText}", fontSize = 11.sp, color = Color(0xFF8A94A3))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Freeze audit offset", fontSize = 12.sp)
                Switch(checked = frozen, onCheckedChange = {
                    frozen = it
                    ProfilePrefs.tunables.setValue("autoshift.audit_frozen", it, "screen", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus(if (it) "Shift audit frozen." else "Shift audit active.")
                })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    ProfilePrefs.tunables.resetKey("autoshift.rpm_offset", "reset", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    onStatus("Reset upshift offset to 0 rpm.")
                }) { Text("Reset Offset") }
            }
        }
    }
}
