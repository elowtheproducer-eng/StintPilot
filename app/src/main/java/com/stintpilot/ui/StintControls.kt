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
import com.stintpilot.assist.CarCategory
import com.stintpilot.audio.VoicePlayer
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.HudModel
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.telemetry.GameKind
import com.stintpilot.telemetry.NetInfo
import com.stintpilot.telemetry.TelemetryReceiver
import com.stintpilot.voice.*
import kotlinx.coroutines.*
import java.util.Locale

/** Top control bar: Reset Stint, Voice Builder, Game Profiles, Telemetry/Link status, Exit, and live voice callouts. */
@Composable
fun StintControls(
    hub: StintHub,
    linkStatus: String = "",
    rttMs: Float = 0f,
    telemetryReceiver: TelemetryReceiver? = null,
    logRecording: Boolean = false,
    logPath: String = "",
    onStartLog: (() -> Unit)? = null,
    onStopLog: (() -> Unit)? = null,
    onTelemetryPortChanged: ((Int, String) -> Unit)? = null,
    onSelfTest: (() -> Unit)? = null,
    onLeave: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("voice", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var profilesOpen by remember { mutableStateOf(false) }
    var telemetryOpen by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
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
            val now = mapOf(
                "tire_falloff_window" to (f.tireCliffLapsLeft <= HudModel.TIRE_CRITICAL_LAPS),
                "fuel_low" to (f.fuelLapsLeft <= HudModel.FUEL_CRITICAL_LAPS),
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
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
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
        OutlinedButton(onClick = { open = true }) { Text("Voice") }
        OutlinedButton(onClick = { profilesOpen = true }) { Text("Strategy") }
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
                    TtsProvider.values().forEach { p ->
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

    if (profilesOpen) {
        GameProfileDialog(
            hub = hub,
            onDismiss = { profilesOpen = false }
        )
    }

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
        SettingsAndProfilesDialog(
            hub = hub,
            logRecording = logRecording,
            logPath = logPath,
            onStartLog = onStartLog,
            onStopLog = onStopLog,
            onDismiss = { settingsOpen = false }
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

@Composable
private fun GameProfileDialog(hub: StintHub, onDismiss: () -> Unit) {
    val store = ProfilePrefs.store
    var selectedId by remember { mutableStateOf(GameProfiles.FORZA_MOTORSPORT.id) }
    var reloadTick by remember { mutableStateOf(0) }
    val eff = remember(selectedId, reloadTick) {
        synchronized(ProfilePrefs.lock) { store.effectiveProfileById(selectedId) }
    }
    var cliffText by remember(selectedId, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireCliffWear)) }
    var deadText by remember(selectedId, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireDeadWear)) }
    var priorText by remember(selectedId, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireCurvePrior)) }
    var reserveText by remember(selectedId, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.fuelReserve)) }
    var msg by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Game Profiles & Learned Modes") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GameProfiles.all.forEach { gp ->
                        TextButton(onClick = { selectedId = gp.id; msg = "" }) {
                            Text(if (gp.id == selectedId) "● ${gp.name}" else gp.name)
                        }
                    }
                }
                OutlinedTextField(cliffText, { cliffText = it }, label = { Text("Tire cliff wear (0.10..0.99)") }, singleLine = true)
                OutlinedTextField(deadText, { deadText = it }, label = { Text("Tire dead wear (cliff..1.00)") }, singleLine = true)
                OutlinedTextField(priorText, { priorText = it }, label = { Text("Tire curve prior (0..0.50)") }, singleLine = true)
                OutlinedTextField(reserveText, { reserveText = it }, label = { Text("Fuel reserve (0..0.25)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val c = cliffText.toFloatOrNull() ?: eff.tireCliffWear
                        val d = deadText.toFloatOrNull() ?: eff.tireDeadWear
                        val p = priorText.toFloatOrNull() ?: eff.tireCurvePrior
                        val r = reserveText.toFloatOrNull() ?: eff.fuelReserve
                        synchronized(ProfilePrefs.lock) {
                            store.setOverride(selectedId, c, d, p, r)
                        }
                        ProfilePrefs.save()
                        hub.profileReloadRequested = true
                        reloadTick++
                        msg = "Saved profile overrides."
                    }) { Text("Save") }
                    OutlinedButton(onClick = {
                        synchronized(ProfilePrefs.lock) {
                            store.clearOverride(selectedId)
                        }
                        ProfilePrefs.save()
                        hub.profileReloadRequested = true
                        reloadTick++
                        msg = "Reset to defaults."
                    }) { Text("Reset Defaults") }
                }
                Spacer(Modifier.height(4.dp))
                Text("Learned Mode Multipliers", style = MaterialTheme.typography.labelLarge)
                StrategyMode.values().forEach { m ->
                    var fm = m.fuelBurnMult
                    var wm = m.tireWearMult
                    var fs = 0
                    var ws = 0
                    synchronized(ProfilePrefs.lock) {
                        fm = store.learner.fuelMult(selectedId, m)
                        wm = store.learner.wearMult(selectedId, m)
                        fs = store.learner.fuelSampleCount(selectedId, m)
                        ws = store.learner.wearSampleCount(selectedId, m)
                    }
                    Text(
                        String.format(
                            Locale.US,
                            "%s: fuel=%.2fx (%d) wear=%.2fx (%d)",
                            m.label, fm, fs, wm, ws
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        synchronized(ProfilePrefs.lock) { store.learner.clearGame(selectedId) }
                        ProfilePrefs.saveAsync()
                        reloadTick++
                        msg = "Cleared learned multipliers."
                    }) { Text("Clear Learned Data") }
                    OutlinedButton(onClick = {
                        synchronized(ProfilePrefs.lock) { store.brakeCeiling.resetAll() }
                        ProfilePrefs.saveAsync()
                        reloadTick++
                        msg = "Reset brake learning."
                    }) { Text("Reset brake learning") }
                }
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
            }
        }
    )
}

@Composable
private fun SettingsAndProfilesDialog(
    hub: StintHub,
    logRecording: Boolean,
    logPath: String,
    onStartLog: (() -> Unit)?,
    onStopLog: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    var tick by remember { mutableStateOf(0) }
    val presets = remember(tick) { DriftSettings.presets }
    val active = remember(tick) { DriftSettings.activePreset() }
    var autoSwitch by remember(tick) { mutableStateOf(DriftSettings.autoSwitchProfiles) }
    var nameText by remember(active.id, tick) { mutableStateOf(active.name) }
    var boundKind by remember(active.id, tick) { mutableStateOf(active.gameKind) }
    var selectedMode by remember { mutableStateOf(hub.mode) }
    var statusMsg by remember { mutableStateOf("") }

    val assist = remember(tick) { DriftSettings.tuning.assist }
    var pedalStrength by remember(active.id, tick) { mutableStateOf(assist.pedalStrength) }
    var brakeScale by remember(active.id, tick) { mutableStateOf(assist.brakeAssistScale) }
    var throttleScale by remember(active.id, tick) { mutableStateOf(assist.throttleAssistScale) }

    var pushBrake by remember(active.id, tick) { mutableStateOf(assist.pushBrakePeak) }
    var pushThrottle by remember(active.id, tick) { mutableStateOf(assist.pushThrottlePeak) }
    var tireBrake by remember(active.id, tick) { mutableStateOf(assist.tireSaveBrakePeak) }
    var tireThrottle by remember(active.id, tick) { mutableStateOf(assist.tireSaveThrottlePeak) }
    var tireRamp by remember(active.id, tick) { mutableStateOf(assist.tireSaveThrottleRamp) }
    var fuelBrake by remember(active.id, tick) { mutableStateOf(assist.fuelSaveBrakePeak) }
    var fuelThrottle by remember(active.id, tick) { mutableStateOf(assist.fuelSaveThrottlePeak) }
    var fuelRamp by remember(active.id, tick) { mutableStateOf(assist.fuelSaveThrottleRamp) }
    var throttleInMax by remember(active.id, tick) { mutableStateOf(assist.throttleInputMax) }
    var brakeInMax by remember(active.id, tick) { mutableStateOf(assist.brakeInputMax) }
    var throttleOutMax by remember(active.id, tick) { mutableStateOf(assist.throttleOutputMax) }
    var brakeOutMax by remember(active.id, tick) { mutableStateOf(assist.brakeOutputMax) }
    var carCategory by remember(active.id, tick) { mutableStateOf(assist.carCategory) }
    var steeringAssist by remember(active.id, tick) { mutableStateOf(assist.steeringAssistEnabled) }

    var liveRawRt by remember { mutableStateOf(hub.liveRawRt) }
    var liveOutRt by remember { mutableStateOf(hub.liveOutRt) }
    var liveGameRt by remember { mutableStateOf(hub.liveGameRt) }
    var liveRawLt by remember { mutableStateOf(hub.liveRawLt) }
    var liveOutLt by remember { mutableStateOf(hub.liveOutLt) }
    var liveGameLt by remember { mutableStateOf(hub.liveGameLt) }
    LaunchedEffect(hub) {
        while (true) {
            liveRawRt = hub.liveRawRt; liveOutRt = hub.liveOutRt; liveGameRt = hub.liveGameRt
            liveRawLt = hub.liveRawLt; liveOutLt = hub.liveOutLt; liveGameLt = hub.liveGameLt
            delay(100)
        }
    }

    fun pushSlidersToSettings() {
        DriftSettings.updateActiveTuning { cur ->
            cur.copy(
                assist = cur.assist.copy(
                    pedalStrength = pedalStrength,
                    brakeAssistScale = brakeScale,
                    throttleAssistScale = throttleScale,
                    pushBrakePeak = pushBrake,
                    pushThrottlePeak = pushThrottle,
                    tireSaveBrakePeak = tireBrake,
                    tireSaveThrottlePeak = tireThrottle,
                    tireSaveThrottleRamp = tireRamp,
                    fuelSaveBrakePeak = fuelBrake,
                    fuelSaveThrottlePeak = fuelThrottle,
                    fuelSaveThrottleRamp = fuelRamp,
                    throttleInputMax = throttleInMax,
                    brakeInputMax = brakeInMax,
                    throttleOutputMax = throttleOutMax,
                    brakeOutputMax = brakeOutMax,
                    carCategory = carCategory,
                    steeringAssistEnabled = steeringAssist
                )
            )
        }
    }

    val gameChoices = listOf(
        GameKind.FORZA_MOTORSPORT to "Forza Motorsport",
        GameKind.FORZA_HORIZON to "Forza Horizon",
        GameKind.F1 to "EA F1",
        GameKind.DIRT to "DiRT / WRC / GRID",
        GameKind.UNKNOWN to "Any / Custom"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Settings, Profiles & Sliders") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // ---- 1. Session Logging ----
                Text("Session Logging", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (logRecording) "Recording: $logPath" else "Stopped (no active log)",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onStartLog?.invoke() },
                        enabled = onStartLog != null
                    ) { Text(if (logRecording) "Restart Log" else "Start Log") }
                    OutlinedButton(
                        onClick = { onStopLog?.invoke() },
                        enabled = logRecording && onStopLog != null
                    ) { Text("Stop Log") }
                }

                HorizontalDivider()

                // ---- 2. Per-Game Profiles ----
                Text("Game Profiles", style = MaterialTheme.typography.titleSmall)
                val detected = if (hub.activeGameKind == GameKind.UNKNOWN) "Waiting for UDP..."
                    else DriftSettings.gameKindLabel(hub.activeGameKind)
                val resolvedCat = CarCategory.resolve(carCategory, hub.activeGameKind)
                Text("Detected: $detected  |  Active: ${active.name}", style = MaterialTheme.typography.bodySmall)
                Text("Car Logic: ${resolvedCat.label}", style = MaterialTheme.typography.bodySmall)

                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-switch profile per game", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = autoSwitch, onCheckedChange = {
                        autoSwitch = it
                        DriftSettings.autoSwitchProfiles = it
                        DriftSettings.save()
                    })
                }

                // Profile selector
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        presets.chunked(2).forEach { rowPresets ->
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                rowPresets.forEach { p ->
                                    val sel = p.id == active.id
                                    FilterChip(
                                        selected = sel,
                                        onClick = {
                                            DriftSettings.selectPreset(p.id)
                                            tick++
                                            statusMsg = "Selected ${p.name}"
                                        },
                                        label = { Text(p.name, maxLines = 1) }
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = nameText,
                    onValueChange = { nameText = it },
                    label = { Text("Profile Name") },
                    singleLine = true
                )
                Text("Bind to Game:", style = MaterialTheme.typography.labelMedium)
                gameChoices.chunked(2).forEach { rowGames ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowGames.forEach { (kind, label) ->
                            FilterChip(
                                selected = boundKind == kind,
                                onClick = { boundKind = kind },
                                label = { Text(label, maxLines = 1) }
                            )
                        }
                    }
                }

                Text("Car Category Logic (remembers per profile):", style = MaterialTheme.typography.labelMedium)
                CarCategory.values().toList().chunked(2).forEach { rowCats ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowCats.forEach { cat ->
                            FilterChip(
                                selected = carCategory == cat,
                                onClick = {
                                    carCategory = cat
                                    pushSlidersToSettings()
                                    statusMsg = "Car logic: ${cat.label}"
                                },
                                label = { Text(cat.label, maxLines = 1) }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = {
                        DriftSettings.updateActivePreset(nameText, boundKind)
                        tick++
                        statusMsg = "Saved profile."
                    }) { Text("Save") }
                    OutlinedButton(onClick = {
                        val copyName = if (nameText.trim() == active.name) "${active.name} Copy" else nameText
                        val created = DriftSettings.copyActivePreset(copyName, boundKind)
                        tick++
                        statusMsg = "Copied to ${created.name}"
                    }) { Text("Copy") }
                    OutlinedButton(
                        enabled = presets.size > 1,
                        onClick = {
                            if (DriftSettings.deletePreset(active.id)) {
                                tick++
                                statusMsg = "Deleted profile."
                            }
                        }
                    ) { Text("Delete") }
                }
                if (statusMsg.isNotEmpty()) Text(statusMsg, style = MaterialTheme.typography.bodySmall)

                HorizontalDivider()

                // ---- 3. App & Mode Input Sliders ----
                Text("Input Assist Sliders", style = MaterialTheme.typography.titleSmall)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Steering Assist", style = MaterialTheme.typography.bodySmall)
                        Text(
                            if (steeringAssist) "Active (modifies stick)" else "OFF (100% raw stick passthrough)",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Switch(checked = steeringAssist, onCheckedChange = {
                        steeringAssist = it
                        pushSlidersToSettings()
                    })
                }
                SliderRow("Overall Assist Strength", pedalStrength, 0f..1f, "${(pedalStrength * 100).toInt()}%") {
                    pedalStrength = it; pushSlidersToSettings()
                }
                SliderRow("Brake Assist Strength", brakeScale, 0f..1.5f, "${(brakeScale * 100).toInt()}%") {
                    brakeScale = it; pushSlidersToSettings()
                }
                Text(
                    "Brake assist strength: how close to your learned lock point the app holds you.",
                    style = MaterialTheme.typography.labelSmall
                )
                SliderRow("TC / Spin Throttle Strength", throttleScale, 0f..1.5f, "${(throttleScale * 100).toInt()}%") {
                    throttleScale = it; pushSlidersToSettings()
                }

                Text("Mode Input Shaping", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    StrategyMode.values().forEach { m ->
                        FilterChip(
                            selected = selectedMode == m,
                            onClick = { selectedMode = m },
                            label = { Text(m.label) }
                        )
                    }
                }
                when (selectedMode) {
                    StrategyMode.PUSH -> {
                        SliderRow("Push Brake Peak", pushBrake, 0.50f..1.00f, "${(pushBrake * 100).toInt()}%") {
                            pushBrake = it; pushSlidersToSettings()
                        }
                        SliderRow("Push Throttle Peak", pushThrottle, 0.50f..1.00f, "${(pushThrottle * 100).toInt()}%") {
                            pushThrottle = it; pushSlidersToSettings()
                        }
                    }
                    StrategyMode.TIRE_SAVE -> {
                        SliderRow("Tire Save Brake Peak", tireBrake, 0.50f..1.00f, "${(tireBrake * 100).toInt()}%") {
                            tireBrake = it; pushSlidersToSettings()
                        }
                        SliderRow("Tire Save Throttle Peak", tireThrottle, 0.50f..1.00f, "${(tireThrottle * 100).toInt()}%") {
                            tireThrottle = it; pushSlidersToSettings()
                        }
                        SliderRow("Throttle Ramp (0=Instant)", tireRamp, 0f..10f,
                            if (tireRamp < 0.1f) "Instant" else String.format(Locale.US, "%.1f/s", tireRamp)) {
                            tireRamp = it; pushSlidersToSettings()
                        }
                    }
                    StrategyMode.FUEL_SAVE -> {
                        SliderRow("Fuel Save Brake Peak", fuelBrake, 0.50f..1.00f, "${(fuelBrake * 100).toInt()}%") {
                            fuelBrake = it; pushSlidersToSettings()
                        }
                        SliderRow("Fuel Save Throttle Peak", fuelThrottle, 0.50f..1.00f, "${(fuelThrottle * 100).toInt()}%") {
                            fuelThrottle = it; pushSlidersToSettings()
                        }
                        SliderRow("Throttle Ramp (0=Instant)", fuelRamp, 0f..10f,
                            if (fuelRamp < 0.1f) "Instant" else String.format(Locale.US, "%.1f/s", fuelRamp)) {
                            fuelRamp = it; pushSlidersToSettings()
                        }
                    }
                }

                HorizontalDivider()

                // ---- 4. Trigger Input & Output 100% Calibration ----
                Text("Trigger 100% Calibration", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Throttle: Pad ${(liveRawRt * 100).toInt()}% -> Xbox ${(liveOutRt * 100).toInt()}% -> Game ${(liveGameRt * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Brake: Pad ${(liveRawLt * 100).toInt()}% -> Xbox ${(liveOutLt * 100).toInt()}% -> Game ${(liveGameLt * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall
                )
                SliderRow("Throttle Input 100% Point", throttleInMax, 0.50f..1.00f, "${(throttleInMax * 100).toInt()}%") {
                    throttleInMax = it; pushSlidersToSettings()
                }
                SliderRow(
                    "Throttle Out (Game Sees at Full)",
                    throttleOutMax,
                    0.50f..1.00f,
                    String.format(Locale.US, "%d%% (%.2fx)", (throttleOutMax * 100).toInt(), 1f / throttleOutMax.coerceAtLeast(0.5f))
                ) {
                    throttleOutMax = it; pushSlidersToSettings()
                }
                SliderRow("Brake Input 100% Point", brakeInMax, 0.50f..1.00f, "${(brakeInMax * 100).toInt()}%") {
                    brakeInMax = it; pushSlidersToSettings()
                }
                SliderRow(
                    "Brake Out (Game Sees at Full)",
                    brakeOutMax,
                    0.50f..1.00f,
                    String.format(Locale.US, "%d%% (%.2fx)", (brakeOutMax * 100).toInt(), 1f / brakeOutMax.coerceAtLeast(0.5f))
                ) {
                    brakeOutMax = it; pushSlidersToSettings()
                }
            }
        }
    )
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(valueLabel, style = MaterialTheme.typography.bodySmall)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onValueChange, valueRange = range)
    }
}
