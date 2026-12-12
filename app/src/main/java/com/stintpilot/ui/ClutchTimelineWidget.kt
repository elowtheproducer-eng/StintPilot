package com.stintpilot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.StintHub
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Drawn-to-scale 5-phase Forza clutch macro timeline + Test Shift & Calibrate controls (11D.1).
 */
@Composable
fun ClutchTimelineWidget(
    hub: StintHub,
    isDrivingLocked: Boolean,
    modifier: Modifier = Modifier
) {
    val store = ProfilePrefs.tunables
    val snap = store.snapshot
    val rateHz = if (snap.getString("link.input_rate_hz", "250") == "125") 125 else 250
    val tickMs = if (rateHz == 125) 8 else 4

    fun roundToTick(ms: Int): Int = ((ms.toFloat() / tickMs).roundToInt() * tickMs).coerceAtLeast(tickMs)

    val leadMs = roundToTick(snap.getInt("clutch.lead_ms", 20))
    val holdMs = roundToTick(max(snap.getInt("clutch.min_hold_floor_ms", 30), snap.getInt("clutch.shift_hold_ms", 50)))
    val relDelayMs = roundToTick(snap.getInt("clutch.release_delay_ms", 80))
    val relRampMs = if (snap.getInt("clutch.release_ramp_ms", 0) > 0) roundToTick(snap.getInt("clutch.release_ramp_ms", 0)) else 0
    val cooldownMs = roundToTick(snap.getInt("clutch.cooldown_ms", 120))
    val totalMs = max(1, leadMs + holdMs + relDelayMs + relRampMs + cooldownMs)

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color(0xFF131820),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Clutch Macro Timeline (tick ${tickMs}ms @ ${rateHz}Hz, total ${totalMs}ms)",
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = Color(0xFF35D099)
            )
            // Scaled visual bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .border(1.dp, Color(0xFF2B3544), RoundedCornerShape(6.dp))
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                TimelinePhaseBlock("Lead ${leadMs}ms", leadMs.toFloat() / totalMs, Color(0xFF3A7BD5))
                TimelinePhaseBlock("Shift ${holdMs}ms", holdMs.toFloat() / totalMs, Color(0xFF35D099))
                TimelinePhaseBlock("Hold ${relDelayMs}ms", relDelayMs.toFloat() / totalMs, Color(0xFFFFB020))
                if (relRampMs > 0) {
                    TimelinePhaseBlock("Ramp ${relRampMs}ms", relRampMs.toFloat() / totalMs, Color(0xFFE07040))
                }
                TimelinePhaseBlock("Cool ${cooldownMs}ms", cooldownMs.toFloat() / totalMs, Color(0xFF536072))
            }

            // Quick nudge & action buttons
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val nudgeStep = snap.getInt("clutch.nudge_step_ms", 10)
                OutlinedButton(
                    onClick = {
                        val cur = snap.getInt("clutch.release_delay_ms", 80)
                        store.setValue("clutch.release_delay_ms", (cur - nudgeStep).coerceAtLeast(20), "nudge")
                        ProfilePrefs.saveAsync()
                    },
                    enabled = !isDrivingLocked
                ) { Text("Release −${nudgeStep}ms") }

                OutlinedButton(
                    onClick = {
                        val cur = snap.getInt("clutch.release_delay_ms", 80)
                        store.setValue("clutch.release_delay_ms", (cur + nudgeStep).coerceAtMost(350), "nudge")
                        ProfilePrefs.saveAsync()
                    },
                    enabled = !isDrivingLocked
                ) { Text("Release +${nudgeStep}ms") }

                Button(
                    onClick = { hub.autoShiftTestShiftRequested = true },
                    enabled = !isDrivingLocked
                ) { Text("Test Shift") }

                OutlinedButton(
                    onClick = { hub.autoShiftCalibrateRequested = true },
                    enabled = !isDrivingLocked
                ) { Text("Calibrate") }
            }

            if (hub.autoShiftLastDecision.isNotBlank()) {
                Text(
                    "Status: ${hub.autoShiftLastDecision}",
                    fontSize = 11.sp,
                    color = Color(0xFFB4C0D0)
                )
            }
        }
    }
}

@Composable
private fun RowScope.TimelinePhaseBlock(label: String, weight: Float, color: Color) {
    Box(
        modifier = Modifier
            .weight(weight.coerceAtLeast(0.08f))
            .fillMaxHeight()
            .background(color, RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = Color.Black,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
