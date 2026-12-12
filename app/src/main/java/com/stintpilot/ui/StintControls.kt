package com.stintpilot.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.stintpilot.audio.VoicePlayer
import com.stintpilot.input.PhysicalPad
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.ConditionSchedule
import com.stintpilot.strategy.HudModel
import com.stintpilot.strategy.MarkerStore
import com.stintpilot.strategy.StintHub
import com.stintpilot.telemetry.NetInfo
import com.stintpilot.telemetry.TelemetryReceiver
import com.stintpilot.voice.*
import kotlinx.coroutines.*

/** Top control bar: Reset Stint, Settings (10G), Test & Markers (10C/11G), Voice, UDP, Link status, Exit. */
@Composable
fun StintControls(
    hub: StintHub,
    linkStatus: String = "",
    rttMs: Float = 0f,
    telemetryReceiver: TelemetryReceiver? = null,
    physicalPad: PhysicalPad? = null,
    markerStore: MarkerStore = remember { MarkerStore() },
    conditionSchedule: ConditionSchedule = remember { ConditionSchedule() },
    onTestOutputPulse: ((Int) -> Unit)? = null,
    onTelemetryPortChanged: ((Int, String) -> Unit)? = null,
    onSelfTest: (() -> Unit)? = null,
    onLeave: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("voice", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var telemetryOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var testOpen by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)) }
    var provider by remember { mutableStateOf(TtsProvider.valueOf(prefs.getString("provider", "SPEECHIFY")!!)) }
    var key by remember { mutableStateOf(prefs.getString("key_${provider.name}", "")!!) }
    var voice by remember { mutableStateOf(prefs.getString("voice_${provider.name}", provider.defaultVoice)!!) }
    var files by remember { mutableStateOf(emptyMap<String, Uri>()) }
    var status by remember { mutableStateOf("Choose a voice bank folder.") }
    var busy by remember { mutableStateOf(false) }

    val voicePlayer = remember(context) { VoicePlayer(context) }
    DisposableEffect(voicePlayer) {
        onDispose { voicePlayer.release() }
    }

    fun bank() = VoiceBank(context, Uri.parse(folder))
    fun play(id: String) {
        val uri = files[id] ?: return
        voicePlayer.play(uri)
    }

    // Scan on load and on folder change; open the dialog if lines are missing.
    LaunchedEffect(folder) {
        if (folder == null) return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { bank().scan() } }.onSuccess {
            files = it
            val missing = VoiceLines.all.size - it.size
            status = if (missing == 0) "Voice bank complete." else "$missing line(s) missing."
            if (missing > 0) open = true
        }.onFailure { status = "Cannot read folder, choose it again." }
    }

    // Each callout fires once, and re-arms when its condition clears.
    val latest by rememberUpdatedState(files)
    LaunchedEffect(Unit) {
        val active = HashSet<String>()
        while (true) {
            val f = hub.forecast
            val snap = ProfilePrefs.tunables.snapshot
            val tireCrit = snap.getFloat("hud.tire_crit_laps", HudModel.TIRE_CRITICAL_LAPS)
            val fuelCrit = snap.getFloat("hud.fuel_crit_laps", HudModel.FUEL_CRITICAL_LAPS)
            val now = mapOf(
                "tire_falloff_window" to (f.tireCliffLapsLeft <= tireCrit),
                "fuel_low" to (f.fuelLapsLeft <= fuelCrit),
                "box_this_lap" to HudModel.boxNow(f),
                "telemetry_late" to hub.assistsPausedLate
            )
            for ((id, on) in now) {
                if (!on) active.remove(id)
                else if (id in latest && active.add(id)) { play(id); delay(2500) }
            }
            delay(500)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            prefs.edit().putString("folder", uri.toString()).apply()
            files = emptyMap()
            folder = uri.toString()
        }
    }

    fun build(all: Boolean) {
        if (folder == null || key.isBlank()) { status = "Folder and API key are required."; return }
        prefs.edit().putString("provider", provider.name).putString("key_${provider.name}", key.trim())
            .putString("voice_${provider.name}", voice.trim()).apply()
        busy = true
        scope.launch {
            runCatching {
                val have = withContext(Dispatchers.IO) { bank().scan() }
                val todo = VoiceLines.all.filterKeys { all || it !in have }
                var n = 0
                for ((id, text) in todo) {
                    status = "Generating ${++n}/${todo.size}"
                    withContext(Dispatchers.IO) {
                        bank().save(id, provider.synthesize(key.trim(), voice.trim(), text), have[id])
                    }
                }
                files = withContext(Dispatchers.IO) { bank().scan() }
                status = "Done: ${files.size}/${VoiceLines.all.size} lines."
            }.onFailure { status = "Failed: ${it.message}" }
            busy = false
        }
    }

    Row(
        modifier.padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(onClick = { hub.resetRequested = true; play("stint_reset") }) { Text("RESET STINT") }
        OutlinedButton(onClick = { settingsOpen = true }) { Text("Settings") }
        OutlinedButton(onClick = { testOpen = true }) { Text("Test & Markers") }
        OutlinedButton(onClick = { open = true }) { Text("Voice") }
        if (telemetryReceiver != null) {
            OutlinedButton(onClick = { telemetryOpen = true }) {
                val pps = telemetryReceiver.packetsPerSec
                Text(if (pps > 0) "UDP ${pps}Hz" else "UDP")
            }
        }
        if (linkStatus.isNotEmpty()) {
            val rttText = if (rttMs > 0f) " ${rttMs.toInt()}ms" else ""
            Text("$linkStatus$rttText", style = MaterialTheme.typography.labelMedium)
        }
        if (onLeave != null) {
            TextButton(onClick = onLeave) { Text("Exit") }
        }
    }

    if (open) AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        title = { Text("Voice Builder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row {
                    TtsProvider.entries.forEach { p ->
                        TextButton(enabled = !busy, onClick = {
                            provider = p
                            key = prefs.getString("key_${p.name}", "")!!
                            voice = prefs.getString("voice_${p.name}", p.defaultVoice)!!
                        }) { Text(if (p == provider) "● ${p.label}" else p.label) }
                    }
                }
                OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(voice, { voice = it }, label = { Text("Voice ID") }, singleLine = true)
                TextButton(enabled = !busy, onClick = { picker.launch(null) }) { Text("Choose bank folder") }
                Text(status)
                Button(enabled = !busy, onClick = { build(false) }) { Text("Build Voice Bank (missing only)") }
                OutlinedButton(enabled = !busy, onClick = { build(true) }) { Text("Rebuild Voice Bank (all)") }
            }
        }
    )

    if (telemetryOpen && telemetryReceiver != null) {
        TelemetryDialog(
            hub = hub,
            receiver = telemetryReceiver,
            onPortChanged = { port, ip -> onTelemetryPortChanged?.invoke(port, ip) },
            onSelfTest = { onSelfTest?.invoke() },
            onDismiss = { telemetryOpen = false }
        )
    }

    if (settingsOpen) {
        SettingsScreen(
            hub = hub,
            physicalPad = physicalPad,
            onTestOutputPulse = onTestOutputPulse,
            onDismiss = { settingsOpen = false }
        )
    }

    if (testOpen) {
        TestAndReviewDialog(
            hub = hub,
            markerStore = markerStore,
            conditionSchedule = conditionSchedule,
            onDismiss = { testOpen = false }
        )
    }
}

@Composable
private fun TelemetryDialog(
    hub: StintHub,
    receiver: TelemetryReceiver,
    onPortChanged: (Int, String) -> Unit,
    onSelfTest: () -> Unit,
    onDismiss: () -> Unit
) {
    val init = DriftSettings.tuning.assist
    var portText by remember { mutableStateOf(init.telemetryPort.toString()) }
    var ipText by remember { mutableStateOf(init.telemetryBindIp) }
    val nets = remember { NetInfo.candidates() }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("UDP Data Out") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("State: ${receiver.state.name} (${receiver.packetsPerSec} pkt/s)", style = MaterialTheme.typography.bodySmall)
                val udpInfo = HudModel.udpSetupSummary(
                    receiver.lastExternalSender,
                    receiver.lastSenderBroadcast,
                    receiver.packetsPerSec,
                    hub.latencyMs,
                    hub.queueGrowthMs
                )
                Text(udpInfo.line, style = MaterialTheme.typography.bodySmall)
                if (udpInfo.broadcastHint != null) {
                    Text(udpInfo.broadcastHint, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (receiver.errorMessage.isNotBlank()) {
                    Text("Error: ${receiver.errorMessage}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (nets.isNotEmpty()) {
                    Text("Phone IPs: ${nets.joinToString { "${it.kind.label}=${it.ip}" }}", style = MaterialTheme.typography.bodySmall)
                }
                if (receiver.selfTestResult.isNotBlank()) {
                    Text("Self-test: ${receiver.selfTestResult}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it },
                    label = { Text("UDP Port (default 20440)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedTextField(
                    value = ipText,
                    onValueChange = { ipText = it },
                    label = { Text("Bind IP (blank = all)") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val p = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: 20440
                        val ip = ipText.trim()
                        val cur = DriftSettings.tuning
                        DriftSettings.tuning = cur.copy(assist = cur.assist.copy(telemetryPort = p, telemetryBindIp = ip))
                        DriftSettings.save()
                        onPortChanged(p, ip)
                    }) { Text("Apply") }
                    OutlinedButton(onClick = onSelfTest) { Text("Self-Test") }
                }
            }
        }
    )
}
