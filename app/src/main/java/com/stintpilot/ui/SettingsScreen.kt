package com.stintpilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.stintpilot.assist.CarCategory
import com.stintpilot.input.PhysicalPad
import com.stintpilot.telemetry.GameKind
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.*
import java.util.Locale

private enum class SettingsRailItem(val label: String, val group: TunableGroup? = null) {
    FAVOURITES("★ Favourites"),
    AUTO_SHIFT("Auto-shift", TunableGroup.AUTO_SHIFT),
    CLUTCH_MACRO("Clutch & macro", TunableGroup.CLUTCH_MACRO),
    CONTROLS("Controls", TunableGroup.CONTROLS),
    MODES_LEVELS("Modes & levels", TunableGroup.MODES_LEVELS),
    FUEL("Fuel", TunableGroup.FUEL),
    TYRES("Tyres", TunableGroup.TYRES),
    RACE_PLAN("Race plan", TunableGroup.RACE_PLAN),
    SAFETY_TRIMS("Safety trims", TunableGroup.SAFETY_TRIMS),
    LINK_LATENCY("Link & latency", TunableGroup.LINK_LATENCY),
    HUD_VOICE("HUD & voice", TunableGroup.HUD_VOICE),
    PHONE_HEALTH("Phone health", TunableGroup.PHONE_HEALTH),
    MARKERS_TEST("Markers & test", TunableGroup.MARKERS_TEST),
    LOGGING_STORAGE("Logging & storage", TunableGroup.LOGGING_STORAGE),
    BACKUP_RESTORE("Backup & restore", TunableGroup.BACKUP_RESTORE),
    SETUPS("Named Setups"),
    GAME_PROFILES("Game Profiles & Learned")
}

/**
 * Section 10G Full-Screen Landscape Settings Screen.
 * Replaces legacy SettingsAndProfilesDialog and GameProfileDialog.
 */
@Composable
fun SettingsScreen(
    hub: StintHub,
    physicalPad: PhysicalPad? = null,
    onTestOutputPulse: ((Int) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val store = ProfilePrefs.tunables
    var tick by remember { mutableStateOf(0) }
    var selectedRail by remember { mutableStateOf(SettingsRailItem.AUTO_SHIFT) }
    var searchQuery by remember { mutableStateOf("") }
    var changedOnly by remember { mutableStateOf(false) }
    var carScope by remember { mutableStateOf(false) }
    var infoDef by remember { mutableStateOf<TunableDef?>(null) }
    var editNumberDef by remember { mutableStateOf<TunableDef?>(null) }
    var reloadPreview by remember { mutableStateOf<Pair<TuningParseResult, Boolean>?>(null) }
    var statusMsg by remember { mutableStateOf("") }

    val isDriving = remember(hub.liveRawLt, hub.liveRawRt, hub.autoShiftRpm) {
        hub.liveRawLt > 0.1f || hub.liveRawRt > 0.1f || hub.autoShiftRpm > 1200
    }

    fun applyTunableChange(key: String, value: Any) {
        val def = TunablesRegistry.get(key) ?: return
        if (isDriving && !def.safeWhileDriving) {
            statusMsg = "${def.label} is locked while driving."
            return
        }
        synchronized(ProfilePrefs.lock) {
            store.setValue(key, value, source = "screen", timestampMs = System.currentTimeMillis(), carScope = carScope)
            if (key == "safety.wheelspin_enabled" || key == "safety.wheelspin_slip_threshold" || key == "safety.wheelspin_confirm_ms") {
                val g = hub.activeGameKind
                if (g != GameKind.UNKNOWN) {
                    val cat = CarCategory.resolve(DriftSettings.tuning.assist.carCategory, g)
                    val curLim = ProfilePrefs.store.assistLimits.get(g, cat)
                    val updated = when (key) {
                        "safety.wheelspin_enabled" -> curLim.copy(wheelspinEnabled = value as? Boolean ?: curLim.wheelspinEnabled)
                        "safety.wheelspin_slip_threshold" -> curLim.copy(wheelspinSlipThreshold = (value as? Number)?.toFloat() ?: curLim.wheelspinSlipThreshold)
                        else -> curLim.copy(wheelspinConfirmMs = (value as? Number)?.toInt() ?: curLim.wheelspinConfirmMs)
                    }
                    ProfilePrefs.store.assistLimits.set(g, cat, updated)
                }
            }
        }
        ProfilePrefs.saveAsync(writeTuningFile = true)
        hub.profileReloadRequested = true
        tick++
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            color = Color(0xFF0B0E14),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Top Bar
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Settings", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFF35D099))
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search tunables...", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                    )
                    FilterChip(
                        selected = changedOnly,
                        onClick = { changedOnly = !changedOnly },
                        label = { Text("Changed", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = carScope,
                        onClick = { carScope = !carScope },
                        enabled = store.activeCarKey.isNotEmpty(),
                        label = { Text(if (carScope && store.activeCarKey.isNotEmpty()) "Car" else "Global", fontSize = 11.sp) }
                    )
                    OutlinedButton(
                        onClick = {
                            val ch = synchronized(ProfilePrefs.lock) { store.undoLast(System.currentTimeMillis()) }
                            if (ch != null) {
                                ProfilePrefs.saveAsync(writeTuningFile = true)
                                hub.profileReloadRequested = true
                                tick++
                                statusMsg = "Undid ${ch.key}"
                            } else {
                                statusMsg = "Nothing to undo."
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("Undo", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = {
                            val n = synchronized(ProfilePrefs.lock) { store.revertToSessionStart(System.currentTimeMillis()).size }
                            ProfilePrefs.saveAsync(writeTuningFile = true)
                            hub.profileReloadRequested = true
                            tick++
                            statusMsg = "Reverted $n setting(s) to session start."
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("Revert", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = {
                            ProfilePrefs.inspectTuningFileAsync { res ->
                                res.onSuccess { reloadPreview = it }
                                    .onFailure { statusMsg = it.message ?: "Reload failed" }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("Reload JSON", fontSize = 11.sp) }
                    Button(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) { Text("Done", fontSize = 12.sp) }
                }

                if (statusMsg.isNotEmpty() || isDriving) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        if (statusMsg.isNotEmpty()) {
                            Text(statusMsg, fontSize = 11.sp, color = Color(0xFF35D099))
                        } else Spacer(Modifier.width(1.dp))
                        if (isDriving) {
                            Text("Driving lock active (unsafe settings locked)", fontSize = 11.sp, color = Color(0xFFFFB020))
                        }
                    }
                }

                // Body: Left Rail + Right Content
                Row(Modifier.fillMaxSize().weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Left Rail
                    LazyColumn(
                        modifier = Modifier.width(190.dp).fillMaxHeight().background(Color(0xFF131820), RoundedCornerShape(10.dp)).padding(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(SettingsRailItem.entries) { item ->
                            val active = selectedRail == item && searchQuery.isBlank()
                            Surface(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedRail = item
                                    searchQuery = ""
                                },
                                color = if (active) Color(0xFF1B3A32) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    item.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    color = if (active) Color(0xFF35D099) else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    // Right Pane
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(Color(0xFF131820), RoundedCornerShape(10.dp)).padding(12.dp)
                    ) {
                        val query = searchQuery.trim().lowercase(Locale.US)
                        val defsToShow: List<TunableDef>? = remember(selectedRail, query, changedOnly, tick) {
                            val base = when {
                                query.isNotEmpty() -> TunablesRegistry.all.filter {
                                    it.key.lowercase(Locale.US).contains(query) ||
                                        it.label.lowercase(Locale.US).contains(query) ||
                                        it.description.lowercase(Locale.US).contains(query)
                                }
                                selectedRail == SettingsRailItem.FAVOURITES -> store.getFavourites().mapNotNull { TunablesRegistry.get(it) }
                                selectedRail.group != null -> TunablesRegistry.byGroup(selectedRail.group!!)
                                else -> null
                            }
                            base?.filter { !changedOnly || store.isChanged(it.key) }
                        }

                        if (defsToShow != null) {
                            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (query.isEmpty() && selectedRail == SettingsRailItem.CONTROLS) {
                                    item {
                                        ControlsScreen(
                                            gameKind = hub.activeGameKind,
                                            physicalPad = physicalPad,
                                            isDrivingLocked = isDriving,
                                            onTestOutputPulse = onTestOutputPulse
                                        )
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                    }
                                }
                                if (query.isEmpty() && selectedRail == SettingsRailItem.CLUTCH_MACRO) {
                                    item {
                                        ClutchTimelineWidget(hub = hub, isDrivingLocked = isDriving)
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                    }
                                }
                                if (query.isEmpty() && selectedRail == SettingsRailItem.LOGGING_STORAGE) {
                                    item {
                                        StorageManagerPanel()
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                    }
                                }
                                if (query.isEmpty() && selectedRail == SettingsRailItem.BACKUP_RESTORE) {
                                    item {
                                        BackupRestorePanel(onChanged = {
                                            hub.profileReloadRequested = true
                                            tick++
                                        })
                                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                                    }
                                }
                                if (query.isEmpty() && selectedRail.group != null) {
                                    item {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(selectedRail.label, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                            OutlinedButton(
                                                enabled = !isDriving,
                                                onClick = {
                                                    synchronized(ProfilePrefs.lock) {
                                                        store.resetGroup(selectedRail.group!!, "reset_group", System.currentTimeMillis())
                                                    }
                                                    ProfilePrefs.saveAsync(writeTuningFile = true)
                                                    hub.profileReloadRequested = true
                                                    tick++
                                                    statusMsg = "Reset ${selectedRail.label} to defaults."
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                            ) { Text("Reset Section", fontSize = 11.sp) }
                                        }
                                    }
                                }
                                if (defsToShow.isEmpty() && selectedRail == SettingsRailItem.FAVOURITES) {
                                    item {
                                        Text(
                                            "No favourites starred yet. Tap ★ on any setting (up to 8) to pin it to the HUD quick-tune drawer.",
                                            color = Color(0xFF8A94A3),
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                                items(defsToShow, key = { it.key }) { def ->
                                    val curVal = store.getValue(def.key, useCarScope = carScope) ?: def.defaultValue
                                    val changed = store.isChanged(def.key)
                                    val fav = store.isFavourite(def.key)
                                    TunableRow(
                                        def = def,
                                        value = curVal,
                                        isChanged = changed,
                                        isFavourite = fav,
                                        locked = isDriving && !def.safeWhileDriving,
                                        onChange = { applyTunableChange(def.key, it) },
                                        onReset = {
                                            if (isDriving && !def.safeWhileDriving) {
                                                statusMsg = "${def.label} is locked while driving."
                                            } else {
                                                synchronized(ProfilePrefs.lock) { store.resetKey(def.key, "reset", System.currentTimeMillis()) }
                                                ProfilePrefs.saveAsync(writeTuningFile = true)
                                                hub.profileReloadRequested = true
                                                tick++
                                            }
                                        },
                                        onToggleFav = {
                                            val added = synchronized(ProfilePrefs.lock) { store.toggleFavourite(def.key) }
                                            ProfilePrefs.saveAsync()
                                            tick++
                                            if (!added && !store.isFavourite(def.key)) {
                                                statusMsg = "Max 8 favourites allowed."
                                            }
                                        },
                                        onInfo = { infoDef = def },
                                        onTapValue = { editNumberDef = def }
                                    )
                                }
                            }
                        } else if (selectedRail == SettingsRailItem.SETUPS) {
                            NamedSetupsPanel(hub = hub, onStatus = { statusMsg = it })
                        } else if (selectedRail == SettingsRailItem.GAME_PROFILES) {
                            GameProfilesPanel(hub = hub, onStatus = { statusMsg = it })
                        }
                    }
                }
            }
        }
    }

    // Info Popup
    infoDef?.let { def ->
        AlertDialog(
            onDismissRequest = { infoDef = null },
            confirmButton = { TextButton(onClick = { infoDef = null }) { Text("Close") } },
            title = { Text(def.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Key: ${def.key}", fontSize = 11.sp, color = Color(0xFF8A94A3))
                    if (def.description.isNotBlank()) Text(def.description, fontSize = 13.sp)
                    Text("Default: ${def.formatDefault()}", fontSize = 12.sp, color = Color(0xFF35D099))
                    Text("Applies: ${def.applies.label} • Safe while driving: ${def.safeWhileDriving}", fontSize = 12.sp)
                    if (def.usedBy.isNotBlank()) Text("Used by: ${def.usedBy}", fontSize = 11.sp, color = Color(0xFF8A94A3))
                }
            }
        )
    }

    // Tap-to-edit exact numeric dialog
    editNumberDef?.let { def ->
        var txt by remember(def) { mutableStateOf((store.getValue(def.key, carScope) ?: def.defaultValue).toString()) }
        AlertDialog(
            onDismissRequest = { editNumberDef = null },
            title = { Text("Edit ${def.label}") },
            text = {
                OutlinedTextField(
                    value = txt,
                    onValueChange = { txt = it },
                    label = { Text("${def.min} .. ${def.max} ${def.unit}") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
            },
            confirmButton = {
                Button(onClick = {
                    val v = txt.toDoubleOrNull()
                    if (v != null) applyTunableChange(def.key, v)
                    editNumberDef = null
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { editNumberDef = null }) { Text("Cancel") } }
        )
    }

    // tuning.json Reload Preview Dialog
    reloadPreview?.let { (parsed, fileIsNewer) ->
        AlertDialog(
            onDismissRequest = { reloadPreview = null },
            title = { Text("Reload tuning.json") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (fileIsNewer) {
                        Text("File on disk is newer than your last in-app edit.", color = Color(0xFFFFB020), fontSize = 12.sp)
                    }
                    Text(
                        "${parsed.validValues.size} valid tunable(s), ${parsed.diffs.size} change(s), ${parsed.rejected.size} rejected, ${parsed.unknownKeys.size} unknown.",
                        fontSize = 12.sp
                    )
                    parsed.rejected.take(6).forEach { r -> Text("Rejected ${r.key}: ${r.reason}", color = Color(0xFFFF4D4D), fontSize = 11.sp) }
                    parsed.unknownKeys.take(6).forEach { k -> Text("Unknown key: $k", color = Color(0xFFFFB020), fontSize = 11.sp) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    ProfilePrefs.takeAutoBackupAsync("pre_reload", throttle = false)
                    ProfilePrefs.applyParsedTuningAsync(parsed) { count ->
                        hub.profileReloadRequested = true
                        tick++
                        statusMsg = "Applied $count change(s) from tuning.json"
                    }
                    reloadPreview = null
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { reloadPreview = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TunableRow(
    def: TunableDef,
    value: Any,
    isChanged: Boolean,
    isFavourite: Boolean,
    locked: Boolean,
    onChange: (Any) -> Unit,
    onReset: () -> Unit,
    onToggleFav: () -> Unit,
    onInfo: () -> Unit,
    onTapValue: () -> Unit
) {
    Surface(
        color = if (isChanged) Color(0xFF1A2636) else Color(0xFF181F2A),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isFavourite) "★" else "☆",
                    fontSize = 16.sp,
                    color = if (isFavourite) Color(0xFFFFB020) else Color(0xFF8A94A3),
                    modifier = Modifier.clickable(onClick = onToggleFav).padding(4.dp)
                )
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(def.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        if (locked) Text("LOCKED", fontSize = 9.sp, color = Color(0xFFFFB020), fontWeight = FontWeight.Bold)
                    }
                    Text(
                        "Default: ${def.formatDefault()} • ${def.applies.label}",
                        fontSize = 10.sp,
                        color = Color(0xFF8A94A3)
                    )
                }
                TextButton(onClick = onInfo, contentPadding = PaddingValues(4.dp)) { Text("(i)", fontSize = 12.sp) }
                if (isChanged) {
                    TextButton(enabled = !locked, onClick = onReset, contentPadding = PaddingValues(4.dp)) {
                        Text("↺", fontSize = 14.sp, color = Color(0xFFFFB020))
                    }
                }
            }

            when (def.type) {
                TunableType.BOOL -> {
                    val b = value as? Boolean ?: false
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(if (b) "Enabled" else "Disabled", fontSize = 12.sp, color = if (b) Color(0xFF35D099) else Color(0xFF8A94A3))
                        Switch(checked = b, enabled = !locked, onCheckedChange = { onChange(it) })
                    }
                }
                TunableType.INT, TunableType.FLOAT -> {
                    val num = (value as? Number)?.toDouble() ?: (def.defaultValue as Number).toDouble()
                    val formatted = if (def.type == TunableType.INT) {
                        "${num.toInt()}${if (def.unit.isNotEmpty()) " ${def.unit}" else ""}"
                    } else {
                        String.format(Locale.US, "%.2f%s", num, if (def.unit.isNotEmpty()) " ${def.unit}" else "")
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            enabled = !locked,
                            onClick = { onChange(num - def.step) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) { Text("−", fontSize = 14.sp) }
                        Slider(
                            value = num.toFloat(),
                            onValueChange = { onChange(it.toDouble()) },
                            valueRange = def.min.toFloat()..def.max.toFloat(),
                            enabled = !locked,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            enabled = !locked,
                            onClick = { onChange(num + def.step) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) { Text("+", fontSize = 14.sp) }
                        Text(
                            formatted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF35D099),
                            modifier = Modifier.clickable(enabled = !locked, onClick = onTapValue).padding(horizontal = 4.dp)
                        )
                    }
                }
                TunableType.ENUM -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        def.enumOptions.forEach { opt ->
                            FilterChip(
                                selected = value.toString() == opt,
                                enabled = !locked,
                                onClick = { onChange(opt) },
                                label = { Text(opt, fontSize = 11.sp) }
                            )
                        }
                    }
                }
                TunableType.STRING -> {
                    var txt by remember(value) { mutableStateOf(value.toString()) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = txt,
                            onValueChange = { txt = it },
                            enabled = !locked,
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(enabled = !locked, onClick = { onChange(txt) }) { Text("Set", fontSize = 11.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun NamedSetupsPanel(hub: StintHub, onStatus: (String) -> Unit) {
    var setupName by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    val setups = remember(tick) { ProfilePrefs.setups.all() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Named Setups", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = setupName,
                onValueChange = { setupName = it },
                label = { Text("Setup Name") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = {
                val name = setupName.trim().ifEmpty { "Setup ${setups.size + 1}" }
                synchronized(ProfilePrefs.lock) {
                    val overrides = HashMap<String, String>()
                    for (def in TunablesRegistry.all) {
                        if (ProfilePrefs.tunables.isChanged(def.key)) {
                            overrides[def.key] = (ProfilePrefs.tunables.getValue(def.key) ?: def.defaultValue).toString()
                        }
                    }
                    ProfilePrefs.setups.saveSetup(
                        NamedSetup(
                            name = name,
                            gameId = GameProfiles.forKind(hub.activeGameKind).id,
                            carKey = ProfilePrefs.tunables.activeCarKey,
                            trackName = hub.forecast.trackName,
                            tunableOverrides = overrides,
                            modeLevels = hub.snapshotModeLevels().mapKeys { it.key.name }.mapValues { it.value.name }
                        )
                    )
                }
                ProfilePrefs.saveAsync()
                setupName = ""
                tick++
                onStatus("Saved setup '$name'")
            }) { Text("Save Current") }
        }
        if (setups.isEmpty()) {
            Text("No named setups saved yet.", color = Color(0xFF8A94A3), fontSize = 12.sp)
        } else {
            setups.forEach { s ->
                Surface(color = Color(0xFF181F2A), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("${s.gameId} • ${s.tunableOverrides.size} override(s)", fontSize = 11.sp, color = Color(0xFF8A94A3))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = {
                                synchronized(ProfilePrefs.lock) {
                                    for ((k, v) in s.tunableOverrides) {
                                        ProfilePrefs.tunables.setValue(k, v, "setup", System.currentTimeMillis())
                                    }
                                }
                                ProfilePrefs.saveAsync(writeTuningFile = true)
                                hub.profileReloadRequested = true
                                onStatus("Applied setup '${s.name}'")
                            }) { Text("Load", fontSize = 11.sp) }
                            TextButton(onClick = {
                                synchronized(ProfilePrefs.lock) { ProfilePrefs.setups.deleteSetup(s.name) }
                                ProfilePrefs.saveAsync()
                                tick++
                            }) { Text("Delete", fontSize = 11.sp, color = Color(0xFFFF4D4D)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GameProfilesPanel(hub: StintHub, onStatus: (String) -> Unit) {
    val store = ProfilePrefs.store
    var tick by remember { mutableStateOf(0) }

    // Controller / Car Presets (restored from legacy SettingsAndProfilesDialog)
    val presets = remember(tick) { DriftSettings.presets }
    val active = remember(tick) { DriftSettings.activePreset() }
    var presetNameText by remember(active.id, tick) { mutableStateOf(active.name) }
    var boundKind by remember(active.id, tick) { mutableStateOf(active.boundGameKind) }
    var autoSwitch by remember(tick) { mutableStateOf(DriftSettings.autoSwitchPresetByGame) }
    var carCategory by remember(active.id, tick) { mutableStateOf(DriftSettings.tuning.assist.carCategory) }

    // Per-game strategy profile + AssistLimits
    var selectedId by remember { mutableStateOf(GameProfiles.forKind(hub.activeGameKind).id) }
    val eff = remember(selectedId, tick) { synchronized(ProfilePrefs.lock) { store.effectiveProfileById(selectedId) } }
    var cliffText by remember(selectedId, tick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireCliffWear)) }
    var deadText by remember(selectedId, tick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireDeadWear)) }
    var priorText by remember(selectedId, tick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.tireCurvePrior)) }
    var reserveText by remember(selectedId, tick) { mutableStateOf(String.format(Locale.US, "%.2f", eff.fuelReserve)) }

    var limCat by remember(selectedId) { mutableStateOf(CarCategory.resolve(CarCategory.AUTO, eff.kind)) }
    val lim = remember(selectedId, limCat, tick) {
        synchronized(ProfilePrefs.lock) { store.assistLimits.get(eff.kind, limCat) }
    }
    var wsEn by remember(selectedId, limCat, tick) { mutableStateOf(lim.wheelspinEnabled) }
    var wsTh by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.wheelspinSlipThreshold)) }
    var wsMs by remember(selectedId, limCat, tick) { mutableStateOf(lim.wheelspinConfirmMs.toString()) }
    var bmEn by remember(selectedId, limCat, tick) { mutableStateOf(lim.brakeMaxPressureEnabled) }
    var bmVal by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.brakeMaxPressure)) }
    var lkEn by remember(selectedId, limCat, tick) { mutableStateOf(lim.lockEnabled) }
    var lkRat by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.lockWheelSpeedRatio)) }
    var lkMs by remember(selectedId, limCat, tick) { mutableStateOf(lim.lockConfirmMs.toString()) }
    var latEn by remember(selectedId, limCat, tick) { mutableStateOf(lim.lateralEnabled) }
    var latLow by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.1f", lim.lateralLimitLow)) }
    var latMid by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.1f", lim.lateralLimitMid)) }
    var latHigh by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.1f", lim.lateralLimitHigh)) }
    var spinEn by remember(selectedId, limCat, tick) { mutableStateOf(lim.spinCatchEnabled) }
    var spinBeta by remember(selectedId, limCat, tick) { mutableStateOf(String.format(Locale.US, "%.2f", lim.spinCatchBetaThreshold)) }
    var confirmResetAction by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 1. Controller / Car Presets
        Text("Controller & Car Presets", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            presets.forEach { p ->
                FilterChip(
                    selected = p.id == active.id,
                    onClick = {
                        DriftSettings.selectPreset(p.id)
                        tick++
                        onStatus("Switched to preset '${p.name}'")
                    },
                    label = { Text(p.name, fontSize = 11.sp) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = presetNameText,
                onValueChange = { presetNameText = it },
                label = { Text("Preset Name") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = {
                DriftSettings.updateActivePreset(presetNameText.trim().ifEmpty { active.name }, boundKind)
                tick++
                onStatus("Saved preset '${presetNameText.trim().ifEmpty { active.name }}'")
            }) { Text("Save/Rename", fontSize = 11.sp) }
            OutlinedButton(onClick = {
                val created = DriftSettings.copyActivePreset("Preset ${presets.size + 1}", boundKind)
                tick++
                onStatus("Created preset '${created.name}'")
            }) { Text("New", fontSize = 11.sp) }
            OutlinedButton(onClick = {
                val created = DriftSettings.copyActivePreset("${active.name} Copy", boundKind)
                tick++
                onStatus("Copied to '${created.name}'")
            }) { Text("Copy", fontSize = 11.sp) }
            OutlinedButton(
                enabled = presets.size > 1,
                onClick = {
                    if (DriftSettings.deletePreset(active.id)) {
                        tick++
                        onStatus("Deleted preset")
                    }
                }
            ) { Text("Delete", fontSize = 11.sp, color = if (presets.size > 1) Color(0xFFFF4D4D) else Color.Unspecified) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Auto-switch preset per game", fontSize = 12.sp)
            Switch(checked = autoSwitch, onCheckedChange = {
                autoSwitch = it
                DriftSettings.autoSwitchPresetByGame = it
                DriftSettings.save()
                tick++
            })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Car Category:", fontSize = 12.sp)
            CarCategory.values().forEach { c ->
                FilterChip(
                    selected = carCategory == c,
                    onClick = {
                        carCategory = c
                        val t = DriftSettings.tuning
                        DriftSettings.tuning = t.copy(assist = t.assist.copy(carCategory = c))
                        DriftSettings.save()
                        tick++
                    },
                    label = { Text(c.name, fontSize = 10.sp) }
                )
            }
        }

        HorizontalDivider(color = Color(0xFF26303D))

        // 2. Game Profiles & Assist Limits
        Text("Game Profiles & Assist Limits", fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GameProfiles.all.forEach { gp ->
                FilterChip(
                    selected = gp.id == selectedId,
                    onClick = { selectedId = gp.id },
                    label = { Text(gp.name, fontSize = 11.sp) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(cliffText, { cliffText = it }, label = { Text("Cliff Wear") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(deadText, { deadText = it }, label = { Text("Dead Wear") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(priorText, { priorText = it }, label = { Text("Curve Prior") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(reserveText, { reserveText = it }, label = { Text("Fuel Reserve") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                synchronized(ProfilePrefs.lock) {
                    store.setOverride(
                        selectedId,
                        cliffText.toFloatOrNull() ?: eff.tireCliffWear,
                        deadText.toFloatOrNull() ?: eff.tireDeadWear,
                        priorText.toFloatOrNull() ?: eff.tireCurvePrior,
                        reserveText.toFloatOrNull() ?: eff.fuelReserve
                    )
                }
                ProfilePrefs.saveAsync()
                hub.profileReloadRequested = true
                tick++
                onStatus("Saved profile overrides for ${eff.name}.")
            }) { Text("Save Profile Overrides", fontSize = 11.sp) }
            OutlinedButton(onClick = {
                synchronized(ProfilePrefs.lock) { store.clearOverride(selectedId) }
                ProfilePrefs.saveAsync()
                hub.profileReloadRequested = true
                tick++
                onStatus("Cleared profile overrides for ${eff.name}.")
            }) { Text("Clear Overrides", fontSize = 11.sp) }
        }

        if (eff.kind != GameKind.UNKNOWN) {
            Surface(color = Color(0xFF181F2A), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Per-Game / Category Assist Limits (${eff.name})", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF35D099))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CarCategory.values().filter { it != CarCategory.AUTO }.forEach { c ->
                            FilterChip(
                                selected = limCat == c,
                                onClick = { limCat = c },
                                label = { Text(c.name, fontSize = 10.sp) }
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = wsEn, onCheckedChange = { wsEn = it })
                        Text("Wheelspin", fontSize = 12.sp, modifier = Modifier.width(84.dp))
                        OutlinedTextField(wsTh, { wsTh = it }, label = { Text("Slip Thresh") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(wsMs, { wsMs = it }, label = { Text("Confirm ms") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = bmEn, onCheckedChange = { bmEn = it })
                        Text("Brake Max", fontSize = 12.sp, modifier = Modifier.width(84.dp))
                        OutlinedTextField(bmVal, { bmVal = it }, label = { Text("Max Pressure") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = lkEn, onCheckedChange = { lkEn = it })
                        Text("Brake Lock", fontSize = 12.sp, modifier = Modifier.width(84.dp))
                        OutlinedTextField(lkRat, { lkRat = it }, label = { Text("Wheel Ratio") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(lkMs, { lkMs = it }, label = { Text("Confirm ms") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = latEn, onCheckedChange = { latEn = it })
                        Text("Lateral", fontSize = 12.sp, modifier = Modifier.width(84.dp))
                        OutlinedTextField(latLow, { latLow = it }, label = { Text("Low deg") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(latMid, { latMid = it }, label = { Text("Mid deg") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(latHigh, { latHigh = it }, label = { Text("High deg") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = spinEn, onCheckedChange = { spinEn = it })
                        Text("Spin Catch", fontSize = 12.sp, modifier = Modifier.width(84.dp))
                        OutlinedTextField(spinBeta, { spinBeta = it }, label = { Text("Beta Thresh") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val next = lim.copy(
                                wheelspinEnabled = wsEn,
                                wheelspinSlipThreshold = wsTh.toFloatOrNull() ?: lim.wheelspinSlipThreshold,
                                wheelspinConfirmMs = wsMs.toIntOrNull() ?: lim.wheelspinConfirmMs,
                                brakeMaxPressureEnabled = bmEn,
                                brakeMaxPressure = bmVal.toFloatOrNull() ?: lim.brakeMaxPressure,
                                lockEnabled = lkEn,
                                lockWheelSpeedRatio = lkRat.toFloatOrNull() ?: lim.lockWheelSpeedRatio,
                                lockConfirmMs = lkMs.toIntOrNull() ?: lim.lockConfirmMs,
                                lateralEnabled = latEn,
                                lateralLimitLow = latLow.toFloatOrNull() ?: lim.lateralLimitLow,
                                lateralLimitMid = latMid.toFloatOrNull() ?: lim.lateralLimitMid,
                                lateralLimitHigh = latHigh.toFloatOrNull() ?: lim.lateralLimitHigh,
                                spinCatchEnabled = spinEn,
                                spinCatchBetaThreshold = spinBeta.toFloatOrNull() ?: lim.spinCatchBetaThreshold
                            )
                            synchronized(ProfilePrefs.lock) {
                                store.assistLimits.set(eff.kind, limCat, next)
                                if (eff.kind == hub.activeGameKind) {
                                    val nowMs = System.currentTimeMillis()
                                    ProfilePrefs.tunables.setValue("safety.wheelspin_enabled", next.wheelspinEnabled, source = "screen", timestampMs = nowMs)
                                    ProfilePrefs.tunables.setValue("safety.wheelspin_slip_threshold", next.wheelspinSlipThreshold, source = "screen", timestampMs = nowMs)
                                    ProfilePrefs.tunables.setValue("safety.wheelspin_confirm_ms", next.wheelspinConfirmMs, source = "screen", timestampMs = nowMs)
                                }
                            }
                            ProfilePrefs.saveAsync(writeTuningFile = true)
                            hub.profileReloadRequested = true
                            tick++
                            onStatus("Saved ${eff.name} (${limCat.name}) assist limits.")
                        }) { Text("Save Limits", fontSize = 11.sp) }
                        OutlinedButton(onClick = { confirmResetAction = "limits" }) { Text("Reset Limits", fontSize = 11.sp) }
                        OutlinedButton(onClick = { confirmResetAction = "game" }) { Text("Reset Game", fontSize = 11.sp) }
                    }
                }
            }
        }

        HorizontalDivider(color = Color(0xFF26303D))

        // 3. Learned Mode Multipliers
        Text("Learned Mode Multipliers (NaN = unmeasured):", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        StrategyMode.entries.forEach { m ->
            val (fm, wm, fs, ws) = synchronized(ProfilePrefs.lock) {
                val f = store.learner.fuelMultOrNaN(selectedId, m)
                val w = store.learner.wearMultOrNaN(selectedId, m)
                val fc = store.learner.fuelSampleCount(selectedId, m)
                val wc = store.learner.wearSampleCount(selectedId, m)
                listOf(f, w, fc, wc)
            }
            val fmF = fm as Float
            val wmF = wm as Float
            val fStr = if (fmF.isFinite()) String.format(Locale.US, "%.2fx (%d)", fmF, fs as Int) else "unmeasured (${fs as Int})"
            val wStr = if (wmF.isFinite()) String.format(Locale.US, "%.2fx (%d)", wmF, ws as Int) else "unmeasured (${ws as Int})"
            Text("${m.label}: fuel=$fStr  |  wear=$wStr", fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                synchronized(ProfilePrefs.lock) { store.learner.clearGame(selectedId) }
                ProfilePrefs.saveAsync()
                tick++
                onStatus("Cleared learned multipliers for ${eff.name}")
            }) { Text("Clear Learned Data") }
        }
    }

    confirmResetAction?.let { action ->
        val isAll = action == "game"
        AlertDialog(
            onDismissRequest = { confirmResetAction = null },
            title = { Text(if (isAll) "Reset ${eff.name}?" else "Reset ${eff.name} Limits?") },
            text = {
                Text(
                    if (isAll) "Resets overrides, learned multipliers, and assist limits for ${eff.name}. An auto-backup is saved first."
                    else "Resets assist limits for ${eff.name} back to defaults. An auto-backup is saved first."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmResetAction = null
                    val cb: (Boolean, String) -> Unit = { _, msg ->
                        hub.profileReloadRequested = true
                        tick++
                        onStatus(msg)
                    }
                    if (isAll) ProfilePrefs.resetGameAllAsync(eff.kind, cb)
                    else ProfilePrefs.resetGameLimitsAsync(eff.kind, cb)
                }) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAction = null }) { Text("Cancel") }
            }
        )
    }
}
