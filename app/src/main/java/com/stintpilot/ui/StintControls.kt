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
import com.stintpilot.assist.AssistLimitSet
import com.stintpilot.input.RumbleOutput
import com.stintpilot.input.TestRumblePart
import com.stintpilot.assist.CarCategory
import com.stintpilot.audio.VoicePlayer
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.BackupPreview
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.ParseBackupResult
import com.stintpilot.strategy.ProfileBackup
import com.stintpilot.strategy.RestoreMode
import com.stintpilot.strategy.RestoreSelection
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
    rumbleOutput: RumbleOutput? = null,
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
            rumbleOutput = rumbleOutput,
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
                GameProfiles.all.chunked(2).forEach { rowGames ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        rowGames.forEach { gp ->
                            FilterChip(
                                selected = gp.id == selectedId,
                                onClick = { selectedId = gp.id; msg = "" },
                                label = { Text(gp.name, maxLines = 1) }
                            )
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
                }
                Spacer(Modifier.height(6.dp))
                val gameKind = eff.kind
                Text(HudModel.ASSIST_LIMITS_TITLE, style = MaterialTheme.typography.labelLarge)
                Text(HudModel.gameUnitsHelpText(gameKind), style = MaterialTheme.typography.bodySmall)
                var limCat by remember(selectedId) { mutableStateOf(CarCategory.resolve(CarCategory.AUTO, gameKind)) }
                val lim = remember(selectedId, limCat, reloadTick) {
                    synchronized(ProfilePrefs.lock) { store.assistLimits.get(gameKind, limCat) }
                }
                var maxPEn by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.brakeMaxPressureEnabled) }
                var maxP by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.brakeMaxPressure)) }
                var lockEn by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.lockEnabled) }
                var lockRatio by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.lockWheelSpeedRatio)) }
                var lockMs by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.lockConfirmMs.toString()) }
                var bLift by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.brakeLiftStrength)) }
                var bRel by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.1f", lim.brakeReleasePerSec)) }
                var wsEn by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.wheelspinEnabled) }
                var wsTh by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.wheelspinSlipThreshold)) }
                var wsMs by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.wheelspinConfirmMs.toString()) }
                var latEn by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.lateralEnabled) }
                var latLow by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.0f", lim.lateralLimitLow)) }
                var latMid by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.0f", lim.lateralLimitMid)) }
                var latHigh by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.0f", lim.lateralLimitHigh)) }
                var spinEn by remember(selectedId, limCat, reloadTick) { mutableStateOf(lim.spinCatchEnabled) }
                var spinBeta by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.spinCatchBetaThreshold)) }
                var tCut by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.throttleCutStrength)) }
                var tRel by remember(selectedId, limCat, reloadTick) { mutableStateOf(String.format(Locale.US, "%.1f", lim.throttleReleasePerSec)) }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CarCategory.values().forEach { c ->
                        TextButton(onClick = { limCat = c }) {
                            Text(if (c == limCat) "● ${c.name}" else c.name)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = maxPEn, onCheckedChange = { maxPEn = it })
                    Text(HudModel.LABEL_BRAKE_MAX_PRESSURE, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(maxP, { maxP = it }, label = { Text(HudModel.LABEL_BRAKE_MAX_PRESSURE) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = lockEn, onCheckedChange = { lockEn = it })
                    Text(HudModel.LABEL_LOCK_RATIO, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(lockRatio, { lockRatio = it }, label = { Text(HudModel.LABEL_LOCK_RATIO) }, singleLine = true)
                OutlinedTextField(lockMs, { lockMs = it }, label = { Text(HudModel.LABEL_LOCK_CONFIRM_MS) }, singleLine = true)
                OutlinedTextField(bLift, { bLift = it }, label = { Text(HudModel.LABEL_BRAKE_LIFT_STRENGTH) }, singleLine = true)
                OutlinedTextField(bRel, { bRel = it }, label = { Text(HudModel.LABEL_BRAKE_RELEASE_RATE) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = wsEn, onCheckedChange = { wsEn = it })
                    Text(HudModel.LABEL_WHEELSPIN_THRESH, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(wsTh, { wsTh = it }, label = { Text(HudModel.LABEL_WHEELSPIN_THRESH) }, singleLine = true)
                OutlinedTextField(wsMs, { wsMs = it }, label = { Text(HudModel.LABEL_WHEELSPIN_CONFIRM_MS) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = latEn, onCheckedChange = { latEn = it })
                    Text(HudModel.LABEL_LATERAL_LIMITS, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(latLow, { latLow = it }, label = { Text("Low") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(latMid, { latMid = it }, label = { Text("Mid") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(latHigh, { latHigh = it }, label = { Text("High") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = spinEn, onCheckedChange = { spinEn = it })
                    Text(HudModel.LABEL_SPIN_CATCH_BETA, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(spinBeta, { spinBeta = it }, label = { Text(HudModel.LABEL_SPIN_CATCH_BETA) }, singleLine = true)
                OutlinedTextField(tCut, { tCut = it }, label = { Text(HudModel.LABEL_THROTTLE_CUT_STRENGTH) }, singleLine = true)
                OutlinedTextField(tRel, { tRel = it }, label = { Text(HudModel.LABEL_THROTTLE_RELEASE_RATE) }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val edited = AssistLimitSet(
                            brakeMaxPressureEnabled = maxPEn,
                            brakeMaxPressure = maxP.toFloatOrNull() ?: lim.brakeMaxPressure,
                            lockEnabled = lockEn,
                            lockWheelSpeedRatio = lockRatio.toFloatOrNull() ?: lim.lockWheelSpeedRatio,
                            lockConfirmMs = lockMs.toIntOrNull() ?: lim.lockConfirmMs,
                            brakeLiftStrength = bLift.toFloatOrNull() ?: lim.brakeLiftStrength,
                            brakeReleasePerSec = bRel.toFloatOrNull() ?: lim.brakeReleasePerSec,
                            wheelspinEnabled = wsEn,
                            wheelspinSlipThreshold = wsTh.toFloatOrNull() ?: lim.wheelspinSlipThreshold,
                            wheelspinConfirmMs = wsMs.toIntOrNull() ?: lim.wheelspinConfirmMs,
                            lateralEnabled = latEn,
                            lateralLimitLow = latLow.toFloatOrNull() ?: lim.lateralLimitLow,
                            lateralLimitMid = latMid.toFloatOrNull() ?: lim.lateralLimitMid,
                            lateralLimitHigh = latHigh.toFloatOrNull() ?: lim.lateralLimitHigh,
                            spinCatchEnabled = spinEn,
                            spinCatchBetaThreshold = spinBeta.toFloatOrNull() ?: lim.spinCatchBetaThreshold,
                            throttleCutStrength = tCut.toFloatOrNull() ?: lim.throttleCutStrength,
                            throttleReleasePerSec = tRel.toFloatOrNull() ?: lim.throttleReleasePerSec
                        )
                        synchronized(ProfilePrefs.lock) {
                            store.assistLimits.set(gameKind, limCat, edited)
                        }
                        ProfilePrefs.saveAsync()
                        reloadTick++
                        msg = "Saved static assist limits."
                    }) { Text("Save Limits") }
                    var confirmResetAction by remember { mutableStateOf<String?>(null) }
                    OutlinedButton(onClick = { confirmResetAction = "limits" }) { Text("Reset Limits") }
                    OutlinedButton(onClick = { confirmResetAction = "game" }) { Text("Reset Game") }
                    if (confirmResetAction != null) {
                        val isAll = confirmResetAction == "game"
                        AlertDialog(
                            onDismissRequest = { confirmResetAction = null },
                            title = { Text(if (isAll) "Reset ${eff.name} Entirely?" else "Reset ${eff.name} Limits?") },
                            text = { Text("An automatic backup will be saved first.") },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmResetAction = null
                                    if (isAll) {
                                        ProfilePrefs.resetGameAllAsync(gameKind) { ok, m ->
                                            hub.profileReloadRequested = true
                                            reloadTick++
                                            msg = m
                                        }
                                    } else {
                                        ProfilePrefs.resetGameLimitsAsync(gameKind) { ok, m ->
                                            reloadTick++
                                            msg = m
                                        }
                                    }
                                }) { Text("Confirm") }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmResetAction = null }) { Text("Cancel") }
                            }
                        )
                    }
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
    rumbleOutput: RumbleOutput?,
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
                        val newName = if (nameText.isBlank() || nameText.trim() == active.name) {
                            "Profile ${presets.size + 1}"
                        } else {
                            nameText
                        }
                        val created = DriftSettings.copyActivePreset(newName, boundKind)
                        tick++
                        statusMsg = "Added ${created.name}"
                    }) { Text("+ New") }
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

                Divider(Modifier.padding(vertical = 4.dp))
                Text("Controller Rumble & Stick Inversion", style = MaterialTheme.typography.labelLarge)
                val ctx = LocalContext.current
                val scope = rememberCoroutineScope()
                var curTuning by remember(active.id, tick) { mutableStateOf(DriftSettings.tuning) }
                LaunchedEffect(rumbleOutput) { rumbleOutput?.refreshDiagnostics() }
                val motorCount = rumbleOutput?.lastMotorCount ?: 2
                val oneMotorOnly = rumbleOutput != null && motorCount == 1
                if (rumbleOutput != null) {
                    Text(
                        "Pad: ${rumbleOutput.lastDeviceName} • motors=$motorCount • hasVibrator=${rumbleOutput.lastHasVibrator}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (oneMotorOnly) {
                        Text(
                            "1-motor controller: left/right cannot be separated; mirror disabled",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                fun editTuning(fn: (com.stintpilot.settings.DriftTuning) -> com.stintpilot.settings.DriftTuning) {
                    DriftSettings.updateActiveTuning(fn)
                    curTuning = DriftSettings.tuning
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = curTuning.rumbleEnabled, onCheckedChange = { v -> editTuning { it.copy(rumbleEnabled = v) } })
                    Text("Rumble Master", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    Checkbox(checked = curTuning.rumbleBodyEnabled, onCheckedChange = { v -> editTuning { it.copy(rumbleBodyEnabled = v) } })
                    Text("Body", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    Checkbox(checked = curTuning.rumbleTriggerEnabled, onCheckedChange = { v -> editTuning { it.copy(rumbleTriggerEnabled = v) } })
                    Text("Trigger", style = MaterialTheme.typography.bodySmall)
                }
                SliderRow("Body Strength", curTuning.rumbleBodyStrength, 0f..1f, "${(curTuning.rumbleBodyStrength * 100).toInt()}%") { v ->
                    editTuning { it.copy(rumbleBodyStrength = v) }
                }
                SliderRow("Trigger Strength", curTuning.rumbleTriggerStrength, 0f..1f, "${(curTuning.rumbleTriggerStrength * 100).toInt()}%") { v ->
                    editTuning { it.copy(rumbleTriggerStrength = v) }
                }
                SliderRow("Trigger Pulse Width", curTuning.rumbleTriggerPulseMs.toFloat(), 20f..120f, "${curTuning.rumbleTriggerPulseMs} ms") { v ->
                    editTuning { it.copy(rumbleTriggerPulseMs = v.toInt().coerceIn(20, 120)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = curTuning.rumbleMirror,
                        enabled = !oneMotorOnly,
                        onCheckedChange = { v -> editTuning { it.copy(rumbleMirror = v) } }
                    )
                    Text("Mirror Left / Right Rumble", style = MaterialTheme.typography.bodySmall)
                }
                if (rumbleOutput != null) {
                    Text("Test rumble", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(onClick = { rumbleOutput.testRumble(TestRumblePart.LEFT_BODY) }) { Text("L Body") }
                        OutlinedButton(onClick = { rumbleOutput.testRumble(TestRumblePart.RIGHT_BODY) }) { Text("R Body") }
                        OutlinedButton(onClick = { rumbleOutput.testRumble(TestRumblePart.LEFT_TRIGGER) }) { Text("L Trig") }
                        OutlinedButton(onClick = { rumbleOutput.testRumble(TestRumblePart.RIGHT_TRIGGER) }) { Text("R Trig") }
                    }
                }
                Text("Stick Inversion (raw axis before assist & console; 'Invert Steering Output' flips assist output only)", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = curTuning.invertLeftX, onCheckedChange = { v -> editTuning { it.copy(invertLeftX = v) } })
                    Text("L-X", style = MaterialTheme.typography.bodySmall)
                    Checkbox(checked = curTuning.invertLeftY, onCheckedChange = { v -> editTuning { it.copy(invertLeftY = v) } })
                    Text("L-Y", style = MaterialTheme.typography.bodySmall)
                    Checkbox(checked = curTuning.invertRightX, onCheckedChange = { v -> editTuning { it.copy(invertRightX = v) } })
                    Text("R-X", style = MaterialTheme.typography.bodySmall)
                    Checkbox(checked = curTuning.invertRightY, onCheckedChange = { v -> editTuning { it.copy(invertRightY = v) } })
                    Text("R-Y", style = MaterialTheme.typography.bodySmall)
                }

                Divider(Modifier.padding(vertical = 4.dp))
                Text("Backup, Restore & Reset", style = MaterialTheme.typography.labelLarge)
                var pendingPreview by remember { mutableStateOf<BackupPreview?>(null) }
                var confirmGlobalReset by remember { mutableStateOf<String?>(null) }

                val exportLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument("application/json")
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    scope.launch(Dispatchers.IO) {
                        val res = runCatching {
                            val json = ProfilePrefs.exportBackupJson()
                            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                                out.write(json.toByteArray(Charsets.UTF_8))
                            } ?: error("Cannot open output stream")
                        }
                        withContext(Dispatchers.Main) {
                            statusMsg = if (res.isSuccess) "Backup exported." else "Export failed: ${res.exceptionOrNull()?.message}"
                        }
                    }
                }

                val importLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    scope.launch(Dispatchers.IO) {
                        val raw = runCatching {
                            ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                                ?: error("Cannot open file")
                        }
                        withContext(Dispatchers.Main) {
                            if (raw.isFailure) {
                                statusMsg = "Read failed: ${raw.exceptionOrNull()?.message}"
                            } else {
                                when (val parsed = ProfileBackup.parseAndPreview(raw.getOrThrow())) {
                                    is ParseBackupResult.Error -> statusMsg = parsed.message
                                    is ParseBackupResult.Ok -> pendingPreview = parsed.preview
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { exportLauncher.launch(ProfilePrefs.suggestedBackupFileName()) }) {
                        Text("Export Backup")
                    }
                    OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                        Text("Restore Backup")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { confirmGlobalReset = "learning" }) { Text("Reset Learning") }
                    OutlinedButton(onClick = { confirmGlobalReset = "controller" }) { Text("Reset Controller") }
                    OutlinedButton(onClick = { confirmGlobalReset = "all" }) { Text("Reset All") }
                }

                val pv = pendingPreview
                if (pv != null) {
                    var limMode by remember(pv) { mutableStateOf<RestoreMode?>(RestoreMode.REPLACE) }
                    var ovMode by remember(pv) { mutableStateOf<RestoreMode?>(RestoreMode.REPLACE) }
                    var lrMode by remember(pv) { mutableStateOf<RestoreMode?>(RestoreMode.REPLACE) }
                    var ctrlMode by remember(pv) { mutableStateOf<RestoreMode?>(RestoreMode.REPLACE) }
                    AlertDialog(
                        onDismissRequest = { pendingPreview = null },
                        title = { Text("Restore Backup (v${pv.schema})") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("App: ${pv.appVersion} • Created: ${pv.createdAt.ifBlank { "-" }}", style = MaterialTheme.typography.bodySmall)
                                Text("Games: ${pv.games.joinToString(", ").ifEmpty { "none" }}", style = MaterialTheme.typography.bodySmall)
                                Text("Sections: ${pv.sections.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                                RestoreModeRow("Assist Limits", limMode) { limMode = it }
                                RestoreModeRow("Profile Overrides", ovMode) { ovMode = it }
                                RestoreModeRow("Strategy Learning", lrMode) { lrMode = it }
                                RestoreModeRow("Controller Settings", ctrlMode) { ctrlMode = it }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val sel = RestoreSelection(limMode, ovMode, lrMode, ctrlMode)
                                pendingPreview = null
                                ProfilePrefs.restoreFromPreviewAsync(pv, sel) { ok, m ->
                                    hub.profileReloadRequested = true
                                    tick++
                                    statusMsg = m
                                }
                            }) { Text("Restore") }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingPreview = null }) { Text("Cancel") }
                        }
                    )
                }

                if (confirmGlobalReset != null) {
                    val kind = confirmGlobalReset!!
                    val title = when (kind) {
                        "learning" -> "Reset Strategy Learning?"
                        "controller" -> "Reset Controller Settings?"
                        else -> "Reset Everything?"
                    }
                    AlertDialog(
                        onDismissRequest = { confirmGlobalReset = null },
                        title = { Text(title) },
                        text = { Text("An automatic backup will be saved first.") },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmGlobalReset = null
                                val cb: (Boolean, String) -> Unit = { ok, m ->
                                    hub.profileReloadRequested = true
                                    tick++
                                    statusMsg = m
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
    )
}

@Composable
private fun RestoreModeRow(label: String, mode: RestoreMode?, onChange: (RestoreMode?) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            TextButton(onClick = { onChange(RestoreMode.REPLACE) }) { Text(if (mode == RestoreMode.REPLACE) "● Replace" else "Replace") }
            TextButton(onClick = { onChange(RestoreMode.MERGE) }) { Text(if (mode == RestoreMode.MERGE) "● Merge" else "Merge") }
            TextButton(onClick = { onChange(null) }) { Text(if (mode == null) "● Skip" else "Skip") }
        }
    }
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
