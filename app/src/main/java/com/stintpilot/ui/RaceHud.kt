package com.stintpilot.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stintpilot.settings.DriftSettings
import com.stintpilot.strategy.GuardBanner
import com.stintpilot.strategy.HudModel
import com.stintpilot.strategy.HudReadout
import com.stintpilot.strategy.HudRow
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.Urgency
import kotlinx.coroutines.delay

private val Green = Color(0xFF35D099)
private val Amber = Color(0xFFFFB020)
private val Red = Color(0xFFFF4D4D)
private val Dim = Color(0xFF8A94A3)
private val Panel = Color(0xE6131820)

private fun urgencyColor(u: Urgency): Color = when (u) {
    Urgency.CRITICAL -> Red
    Urgency.WATCH -> Amber
    Urgency.OK -> Green
    Urgency.NONE -> Dim
}

/**
 * Section 5 race HUD. Reads only the immutable forecast snapshot from [StintHub] (10 Hz) and writes only
 * [StintHub.mode] and [StintHub.singlePlayerConfirmed], so it never touches the input thread's state.
 *
 *  - top-left: forecast card (headline, fuel, tires, pit-by), collapsible with the HUD chip
 *  - top-right: single-player guard banner with the confirm switch, plus the pedal assist toggle
 *  - bottom: three large mode cards, easy to hit mid-race
 */
@Composable
fun RaceHud(hub: StintHub, modifier: Modifier = Modifier, onRetryMediaOn: () -> Unit = {}) {
    var readout by remember {
        mutableStateOf(HudModel.readout(hub.forecast, hub.latencyMs, hub.assistsPausedLate, hub.queueGrowthMs))
    }
    var mode by remember { mutableStateOf(hub.mode) }
    var banner by remember { mutableStateOf(HudModel.guardBanner(hub.guardVerdict())) }
    var confirmed by remember { mutableStateOf(hub.singlePlayerConfirmed) }
    var collapsed by remember { mutableStateOf(false) }
    var showTrimLine by remember { mutableStateOf(false) }
    var trimLine by remember { mutableStateOf("") }
    var lateHint by remember { mutableStateOf<String?>(null) }
    var mediaLine by remember { mutableStateOf<String?>(null) }
    var wifiWarning by remember { mutableStateOf(hub.wifiWarning) }
    var noEchoPrompt by remember { mutableStateOf(hub.mediaOffNoEchoPrompt) }
    val hudStartMs = remember { System.currentTimeMillis() }
    var pedalOn by remember { mutableStateOf(DriftSettings.tuning.assist.pedalAssistEnabled) }
    val haptic = LocalHapticFeedback.current

    // Poll the snapshots at 10 Hz (the hub publishes at 10 Hz); state only changes when a value changes.
    LaunchedEffect(hub) {
        var lastForecast = hub.forecast
        var lastLat = hub.latencyMs
        var lastGrowth = hub.queueGrowthMs
        var lastPaused = hub.assistsPausedLate
        while (true) {
            val f = hub.forecast
            val lat = hub.latencyMs
            val growth = hub.queueGrowthMs
            val paused = hub.assistsPausedLate
            if (f !== lastForecast || lat != lastLat || growth != lastGrowth || paused != lastPaused) {
                lastForecast = f; lastLat = lat; lastGrowth = growth; lastPaused = paused
                readout = HudModel.readout(f, lat, paused, growth)
            }
            if (hub.mode != mode) mode = hub.mode
            val b = HudModel.guardBanner(hub.guardVerdict())
            if (b != banner) banner = b
            if (hub.singlePlayerConfirmed != confirmed) confirmed = hub.singlePlayerConfirmed
            val tl = HudModel.trimLine(hub.lastTrimCause, hub.lastTrimValue, hub.lastTrimLimit)
            if (tl != trimLine) trimLine = tl
            val lh = HudModel.lateDataHint(paused, hub.lateDataDurationMs)
            if (lh != lateHint) lateHint = lh
            val ml = HudModel.mediaLevelLine(hub.activeMediaLevel, System.currentTimeMillis() - hudStartMs)
            if (ml != mediaLine) mediaLine = ml
            if (hub.wifiWarning != wifiWarning) wifiWarning = hub.wifiWarning
            if (hub.mediaOffNoEchoPrompt != noEchoPrompt) noEchoPrompt = hub.mediaOffNoEchoPrompt
            delay(100)
        }
    }

    Box(modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        Column(Modifier.align(Alignment.TopStart).widthIn(max = 340.dp).padding(top = 52.dp)) {
            HudChip(if (collapsed) "HUD +" else "HUD -", readout.headlineUrgency) { collapsed = !collapsed }
            if (!collapsed) {
                Spacer(Modifier.height(6.dp))
                ForecastCard(
                    r = readout,
                    trimLine = if (showTrimLine) trimLine else "",
                    lateHint = lateHint,
                    mediaLine = mediaLine,
                    wifiWarning = wifiWarning
                )
                if (noEchoPrompt) {
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.clickable {
                            hub.mediaOffNoEchoPrompt = false
                            noEchoPrompt = false
                            onRetryMediaOn()
                        },
                        color = Panel,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Amber)
                    ) {
                        Text(
                            HudModel.MEDIA_OFF_NO_ECHO_PROMPT,
                            color = Amber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        Column(
            Modifier.align(Alignment.TopEnd).widthIn(max = 300.dp).padding(top = 52.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            GuardCard(banner, confirmed) { wantOn ->
                val allow = wantOn && banner.canConfirm
                hub.singlePlayerConfirmed = allow
                confirmed = allow
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            PedalToggle(pedalOn) { on ->
                pedalOn = on
                val t = DriftSettings.tuning
                DriftSettings.tuning = t.copy(assist = t.assist.copy(pedalAssistEnabled = on))
                DriftSettings.save()
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
            TrimLineToggle(showTrimLine) { showTrimLine = it }
        }

        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HudModel.modeCards.forEach { card ->
                ModeCardView(
                    title = card.title,
                    subtitle = card.subtitle,
                    selected = card.mode == mode,
                    modifier = Modifier.weight(1f)
                ) {
                    if (hub.mode != card.mode) {
                        hub.mode = card.mode
                        mode = card.mode
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            }
        }
    }

}

@Composable
private fun HudChip(label: String, urgency: Urgency, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(Panel)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)
    ) { Text(label, color = urgencyColor(urgency), fontWeight = FontWeight.Bold, fontSize = 13.sp) }
}

@Composable
private fun ForecastCard(
    r: HudReadout,
    trimLine: String = "",
    lateHint: String? = null,
    mediaLine: String? = null,
    wifiWarning: String? = null
) {
    val accent = urgencyColor(r.headlineUrgency)
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = BorderStroke(2.dp, accent)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(r.headline, color = accent, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            if (!lateHint.isNullOrEmpty()) {
                Text(lateHint, color = Red, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
            if (!mediaLine.isNullOrEmpty()) {
                Text(mediaLine, color = Dim, fontSize = 11.sp)
            }
            if (!wifiWarning.isNullOrEmpty()) {
                Text(wifiWarning, color = Amber, fontSize = 11.sp)
            }
            if (trimLine.isNotEmpty()) {
                Text(trimLine, color = Amber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (r.hasData) {
                ForecastRow(r.fuel)
                ForecastRow(r.tires)
                ForecastRow(r.pit)
                Text("${r.limiterText}  |  confidence ${r.confidencePct}%", color = Dim, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ForecastRow(row: HudRow) {
    val c = urgencyColor(row.urgency)
    Column {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(row.label, color = Dim, fontSize = 12.sp, modifier = Modifier.width(56.dp))
            Text(row.value, color = c, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Text(row.detail, color = Dim, fontSize = 11.sp, modifier = Modifier.padding(start = 66.dp))
    }
}

@Composable
private fun GuardCard(banner: GuardBanner, confirmed: Boolean, onSwitch: (Boolean) -> Unit) {
    val c = if (banner.assistsOn) Green else if (banner.canConfirm) Amber else Red
    val canToggle = banner.canConfirm || confirmed
    Surface(
        modifier = if (canToggle) Modifier.clickable { onSwitch(!confirmed) } else Modifier,
        color = Panel,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c)
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(banner.text, color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            Switch(checked = confirmed, enabled = canToggle, onCheckedChange = onSwitch)
        }
    }
}

@Composable
private fun PedalToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.clickable { onChange(!on) },
        color = Panel,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Pedal assist", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Switch(checked = on, onCheckedChange = onChange)
        }
    }
}

@Composable
private fun ModeCardView(title: String, subtitle: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val accent = if (selected) Green else Dim
    Surface(
        modifier = modifier.heightIn(min = 76.dp).clickable(onClick = onClick),
        color = if (selected) Color(0xF01B3A32) else Panel,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(if (selected) 3.dp else 1.dp, accent)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = if (selected) Green else Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            Text(subtitle, color = Dim, fontSize = 11.sp)
        }
    }
}

@Composable
private fun TrimLineToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.clickable { onChange(!on) },
        color = Panel,
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Live limit", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Switch(checked = on, onCheckedChange = onChange)
        }
    }
}
