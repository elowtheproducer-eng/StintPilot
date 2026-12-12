package com.stintpilot.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stintpilot.input.*
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.telemetry.GameKind

/**
 * Section 11H Controls Screen:
 * Output Xbox button chips, Physical Pad Learn capture (standard + paddles),
 * Test press (100ms pulse), Conflict detection, and Forza Defaults button.
 */
@Composable
fun ControlsScreen(
    gameKind: Int,
    physicalPad: PhysicalPad?,
    isDrivingLocked: Boolean,
    onTestOutputPulse: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var table by remember(gameKind) { mutableStateOf(ProfilePrefs.binds.get(gameKind)) }
    var learningTarget by remember { mutableStateOf<String?>(null) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    fun saveTable(updated: BindTable) {
        table = updated
        ProfilePrefs.binds.set(gameKind, updated)
        ProfilePrefs.saveAsync()
    }

    fun startLearn(targetId: String, onCaptured: (InputBinding) -> Unit) {
        val pad = physicalPad
        if (pad == null) {
            statusMsg = "Connect controller first to learn buttons."
            return
        }
        learningTarget = targetId
        statusMsg = "Press any controller button or paddle..."
        pad.learnListener = { bit, keyCode, label ->
            if ((bit and GamepadButtons.BTN_XBOX) != 0) {
                statusMsg = "Xbox / Guide button cannot be bound."
            } else {
                onCaptured(InputBinding(buttonBit = bit, keyCode = keyCode, displayName = label))
                statusMsg = "Bound to $label"
            }
            learningTarget = null
        }
    }

    val conflicts = remember(table) { table.findConflicts() }
    val isForza = gameKind == GameKind.FORZA_MOTORSPORT || gameKind == GameKind.FORZA_HORIZON
    val forzaClutch = isForza && ProfilePrefs.tunables.snapshot.getString("clutch.forza_mode", "MANUAL") == "MANUAL_CLUTCH"
    val missing = remember(table, forzaClutch) { table.missingForAutoShift(forzaClutch) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (isDrivingLocked) {
            Text(
                "Locked while driving — change binds in the pits or paused.",
                color = Color(0xFFFFB020),
                fontWeight = FontWeight.Bold,
                fontSize = 12.sp
            )
        }
        if (missing.isNotEmpty()) {
            Surface(color = Color(0xFF2B1B1B), shape = RoundedCornerShape(8.dp)) {
                Text(
                    "Auto-shift disabled until bound: ${missing.joinToString(", ")}",
                    color = Color(0xFFFF6B6B),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        for (c in conflicts) {
            Surface(color = Color(0xFF2B2414), shape = RoundedCornerShape(8.dp)) {
                Text(
                    "Conflict: ${c.message}",
                    color = Color(0xFFFFB020),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        if (!statusMsg.isNullOrBlank()) {
            Text(statusMsg!!, color = Color(0xFF35D099), fontSize = 12.sp)
        }

        if (isForza) {
            OutlinedButton(
                onClick = {
                    saveTable(BindTable.forzaDefaults())
                    statusMsg = "Applied Forza defaults (B / X / LB)"
                },
                enabled = !isDrivingLocked
            ) {
                Text("Apply Forza Defaults (Shift Up=B, Down=X, Clutch=LB)")
            }
        }

        Text("1. What StintPilot presses on Xbox (Output)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
        OutputBindRow(
            label = OutputAction.SHIFT_UP.label,
            currentBit = table.shiftUpOutBit,
            enabled = !isDrivingLocked,
            onSelect = { saveTable(table.copy(shiftUpOutBit = it)) },
            onTest = { onTestOutputPulse?.invoke(table.shiftUpOutBit) }
        )
        OutputBindRow(
            label = OutputAction.SHIFT_DOWN.label,
            currentBit = table.shiftDownOutBit,
            enabled = !isDrivingLocked,
            onSelect = { saveTable(table.copy(shiftDownOutBit = it)) },
            onTest = { onTestOutputPulse?.invoke(table.shiftDownOutBit) }
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(
                checked = table.clutchIsTrigger,
                onCheckedChange = { saveTable(table.copy(clutchIsTrigger = it)) },
                enabled = !isDrivingLocked
            )
            Text("Clutch is an analog trigger", fontSize = 12.sp, color = Color.White)
            if (table.clutchIsTrigger) {
                TriggerSide.entries.forEach { side ->
                    FilterChip(
                        selected = table.clutchTriggerSide == side,
                        onClick = { saveTable(table.copy(clutchTriggerSide = side)) },
                        enabled = !isDrivingLocked,
                        label = { Text(side.label) }
                    )
                }
            }
        }
        if (!table.clutchIsTrigger) {
            OutputBindRow(
                label = OutputAction.CLUTCH.label,
                currentBit = table.clutchOutBit,
                enabled = !isDrivingLocked,
                onSelect = { saveTable(table.copy(clutchOutBit = it)) },
                onTest = { onTestOutputPulse?.invoke(table.clutchOutBit) }
            )
        }

        HorizontalDivider(color = Color(0xFF26303D))
        Text("2. What you press on your controller (Input)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
        InputBindRow(
            label = InputBindRole.MANUAL_SHIFT_UP.label,
            binding = table.manualShiftUp,
            learning = learningTarget == "in_up",
            enabled = !isDrivingLocked,
            onLearn = { startLearn("in_up") { saveTable(table.copy(manualShiftUp = it)) } },
            onClear = { saveTable(table.copy(manualShiftUp = InputBinding.UNBOUND)) }
        )
        InputBindRow(
            label = InputBindRole.MANUAL_SHIFT_DOWN.label,
            binding = table.manualShiftDown,
            learning = learningTarget == "in_down",
            enabled = !isDrivingLocked,
            onLearn = { startLearn("in_down") { saveTable(table.copy(manualShiftDown = it)) } },
            onClear = { saveTable(table.copy(manualShiftDown = InputBinding.UNBOUND)) }
        )
        InputBindRow(
            label = InputBindRole.MANUAL_CLUTCH.label,
            binding = table.manualClutch,
            learning = learningTarget == "in_clutch",
            enabled = !isDrivingLocked,
            onLearn = { startLearn("in_clutch") { saveTable(table.copy(manualClutch = it)) } },
            onClear = { saveTable(table.copy(manualClutch = InputBinding.UNBOUND)) }
        )

        HorizontalDivider(color = Color(0xFF26303D))
        Text("3. HUD Shortcut Binds (Optional)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
        HudShortcutAction.entries.forEach { action ->
            val cur = table.shortcuts[action] ?: InputBinding.UNBOUND
            InputBindRow(
                label = action.label,
                binding = cur,
                learning = learningTarget == "sc_${action.name}",
                enabled = !isDrivingLocked,
                onLearn = {
                    startLearn("sc_${action.name}") { b ->
                        val next = HashMap(table.shortcuts)
                        next[action] = b
                        saveTable(table.copy(shortcuts = next))
                    }
                },
                onClear = {
                    val next = HashMap(table.shortcuts)
                    next.remove(action)
                    saveTable(table.copy(shortcuts = next))
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutputBindRow(
    label: String,
    currentBit: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
    onTest: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("$label: ${XboxButtonCatalog.labelForBit(currentBit)}", fontSize = 12.sp, color = Color(0xFFD0D8E4))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onTest, enabled = enabled && currentBit != 0) { Text("Test 100ms") }
                TextButton(onClick = { onSelect(0) }, enabled = enabled && currentBit != 0) { Text("Clear") }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            XboxButtonCatalog.selectableButtons.forEach { (bit, name) ->
                FilterChip(
                    selected = currentBit == bit,
                    onClick = { onSelect(bit) },
                    enabled = enabled,
                    label = { Text(name, fontSize = 11.sp) }
                )
            }
        }
    }
}

@Composable
private fun InputBindRow(
    label: String,
    binding: InputBinding,
    learning: Boolean,
    enabled: Boolean,
    onLearn: () -> Unit,
    onClear: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp, color = Color.White)
            Text(binding.label(), fontSize = 11.sp, color = Color(0xFF8A94A3))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(onClick = onLearn, enabled = enabled && !learning) {
                Text(if (learning) "Listening..." else "Learn")
            }
            TextButton(onClick = onClear, enabled = enabled && binding.isBound) {
                Text("Clear")
            }
        }
    }
}
