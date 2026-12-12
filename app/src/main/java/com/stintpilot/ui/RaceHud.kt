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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.strategy.*
import kotlinx.coroutines.delay
import java.util.Locale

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
 * Section 5 / 10 / 11 Race HUD.
 * - Top-left: Forecast card with tyre/race context, finish margin, ModeSuggestion banner, phone health warning.
 * - Top-right: Single-player guard, Pedal assist, Auto-shift live gear/RPM & kill switch, Quick-tune Favourites drawer.
 * - Bottom: 6 Mode cards with −/+ level controls and Target freeze toggle.
 */
@Composable
fun RaceHud(hub: StintHub, modifier: Modifier = Modifier, onRetryMediaOn: () -> Unit = {}) {
    var forecast by remember { mutableStateOf(hub.forecast) }
    var readout by remember {
        mutableStateOf(
            HudModel.readout(
                hub.forecast,
                hub.latencyMs,
                hub.assistsPausedLate,
                hub.queueGrowthMs,
                ProfilePrefs.tunables.snapshot
            )
        )
    }
    var mode by remember { mutableStateOf(hub.mode) }
    var modeLevel by remember { mutableStateOf(hub.modeLevel) }
    var targetFrozen by remember { mutableStateOf(hub.targetModeFrozen) }
    var banner by remember { mutableStateOf(HudModel.guardBanner(hub.guardVerdict())) }
    var confirmed by remember { mutableStateOf(hub.singlePlayerConfirmed) }
    var collapsed by remember { mutableStateOf(false) }
    var showTrimLine by remember { mutableStateOf(false) }
    var trimLine by remember { mutableStateOf("") }
    var lateHint by remember { mutableStateOf<String?>(null) }
    var mediaLine by remember { mutableStateOf<String?>(null) }
    var wifiWarning by remember { mutableStateOf(hub.wifiWarning) }
    var phoneWarning by remember { mutableStateOf(hub.phoneHealthWarning) }
    var noEchoPrompt by remember { mutableStateOf(hub.mediaOffNoEchoPrompt) }
    var autoShiftOn by remember { mutableStateOf(ProfilePrefs.tunables.snapshot.getBool("autoshift.enabled", false)) }
    var autoShiftLine by remember { mutableStateOf(HudModel.autoShiftSummaryLine(hub)) }
    var favDrawerOpen by remember { mutableStateOf(false) }
    var favTick by remember { mutableStateOf(0) }
    val hudStartMs = remember { System.currentTimeMillis() }
    var pedalOn by remember { mutableStateOf(DriftSettings.tuning.assist.pedalAssistEnabled) }
    val haptic = LocalHapticFeedback.current

    // Poll hub snapshots at 10 Hz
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
                forecast = f
                readout = HudModel.readout(f, lat, paused, growth, ProfilePrefs.tunables.snapshot)
            }
            if (hub.mode != mode) mode = hub.mode
            if (hub.modeLevel != modeLevel) modeLevel = hub.modeLevel
            if (hub.targetModeFrozen != targetFrozen) targetFrozen = hub.targetModeFrozen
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
            if (hub.phoneHealthWarning != phoneWarning) phoneWarning = hub.phoneHealthWarning
            if (hub.mediaOffNoEchoPrompt != noEchoPrompt) noEchoPrompt = hub.mediaOffNoEchoPrompt
            val shiftCfg = ProfilePrefs.tunables.snapshot.getBool("autoshift.enabled", false)
            if (shiftCfg != autoShiftOn) autoShiftOn = shiftCfg
            val asl = HudModel.autoShiftSummaryLine(hub)
            if (asl != autoShiftLine) autoShiftLine = asl
            delay(100)
        }
    }

    Box(modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        Column(Modifier.align(Alignment.TopStart).widthIn(max = 365.dp).padding(top = 52.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                HudChip(if (collapsed) "HUD +" else "HUD -", readout.headlineUrgency) { collapsed = !collapsed }
                if (hub.fuelSaveActiveLift) {
                    HudChip("LIFT", Amber) {}
                }
            }
            if (!collapsed) {
                Spacer(Modifier.height(6.dp))
                ForecastCard(
                    r = readout,
                    f = forecast,
                    trimLine = if (showTrimLine) trimLine else "",
                    lateHint = lateHint,
                    mediaLine = mediaLine,
                    wifiWarning = wifiWarning,
                    phoneWarning = phoneWarning
                )
                forecast.suggestion?.let { sug ->
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        modifier = Modifier.clickable {
                            hub.setModeAndLevel(sug.suggestedMode, sug.suggestedLevel, "suggestion")
                            mode = hub.mode
                            modeLevel = hub.modeLevel
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        },
                        color = Color(0xF01B3A32),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, Green)
                    ) {
                        Column(Modifier.padding(10.dp)) {
                            Text(
                                "Tap: ${sug.suggestedMode.label} ${sug.suggestedLevel.symbol}",
                                color = Green,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(sug.reason, color = Color.White, fontSize = 11.sp)
                        }
                    }
                }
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
            Modifier.align(Alignment.TopEnd).widthIn(max = 310.dp).padding(top = 52.dp),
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
            AutoShiftCard(
                enabled = autoShiftOn,
                summaryLine = autoShiftLine,
                suspended = hub.autoShiftSuspendedReason != null,
                onToggle = { next ->
                    autoShiftOn = next
                    hub.autoShiftEnabled = next
                    ProfilePrefs.tunables.setValue("autoshift.enabled", next, "hud", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                onKill = {
                    autoShiftOn = false
                    hub.autoShiftEnabled = false
                    ProfilePrefs.tunables.setValue("autoshift.enabled", false, "hud_kill", System.currentTimeMillis())
                    ProfilePrefs.saveAsync(writeTuningFile = true)
                    hub.profileReloadRequested = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrimLineToggle(showTrimLine) { showTrimLine = it }
                Surface(
                    modifier = Modifier.clickable { favDrawerOpen = !favDrawerOpen },
                    color = Panel,
                    shape = RoundedCornerShape(14.dp),
                    border = if (favDrawerOpen) BorderStroke(1.dp, Green) else null
                ) {
                    Text(
                        "★ Quick Tune",
                        color = if (favDrawerOpen) Green else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            if (favDrawerOpen) {
                QuickTuneDrawer(hub = hub, tick = favTick, onChanged = { favTick++ })
            }
        }

        // Bottom 6 Mode Cards with −/+ level controls
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (mode == StrategyMode.TARGET) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    FilterChip(
                        selected = targetFrozen,
                        onClick = {
                            val next = !targetFrozen
                            targetFrozen = next
                            hub.targetModeFrozen = next
                        },
                        label = { Text(if (targetFrozen) "Target: FROZEN" else "Target: Auto-Stepping", fontSize = 11.sp) }
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HudModel.modeCards.forEach { card ->
                    val isSelected = card.mode == mode
                    val cardLevel = if (isSelected) modeLevel else hub.lastLevelFor(card.mode)
                    ModeCardView(
                        title = HudModel.modeCardTitle(card, cardLevel, targetFrozen),
                        subtitle = card.subtitle,
                        selected = isSelected,
                        hasLevels = card.mode.hasLevels,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (hub.mode != card.mode) {
                                hub.selectMode(card.mode, "driver")
                                mode = hub.mode
                                modeLevel = hub.modeLevel
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onStepLevel = { delta ->
                            val next = hub.stepLevel(card.mode, delta, "driver")
                            mode = hub.mode
                            modeLevel = next
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    )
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
    f: StintForecast,
    trimLine: String = "",
    lateHint: String? = null,
    mediaLine: String? = null,
    wifiWarning: String? = null,
    phoneWarning: String? = null
) {
    val accent = urgencyColor(r.headlineUrgency)
    Surface(color = Panel, shape = RoundedCornerShape(14.dp), border = BorderStroke(2.dp, accent)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(r.headline, color = accent, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            val ctxLine = HudModel.contextLine(f)
            if (ctxLine.isNotBlank()) {
                Text(ctxLine, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!lateHint.isNullOrEmpty()) Text(lateHint, color = Red, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (!phoneWarning.isNullOrEmpty()) Text(phoneWarning, color = Amber, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (!mediaLine.isNullOrEmpty()) Text(mediaLine, color = Dim, fontSize = 11.sp)
            if (!wifiWarning.isNullOrEmpty()) Text(wifiWarning, color = Amber, fontSize = 11.sp)
            if (trimLine.isNotEmpty()) Text(trimLine, color = Amber, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (r.hasData) {
                ForecastRow(r.fuel)
                ForecastRow(r.tires)
                ForecastRow(r.pit)
                Text(HudModel.planLine(f), color = Dim, fontSize = 11.sp)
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
            Text(row.label, color = Dim, fontSize = 12.sp, modifier = Modifier.width(52.dp))
            Text(row.value, color = c, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Text(row.detail, color = Dim, fontSize = 11.sp, modifier = Modifier.padding(start = 62.dp))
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
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Pedal assist", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Switch(checked = on, onCheckedChange = onChange)
        }
    }
}

@Composable
private fun AutoShiftCard(
    enabled: Boolean,
    summaryLine: String,
    suspended: Boolean,
    onToggle: (Boolean) -> Unit,
    onKill: () -> Unit
) {
    val borderColor = when {
        !enabled -> Dim
        suspended -> Red
        else -> Green
    }
    Surface(
        modifier = Modifier.clickable { if (enabled) onKill() else onToggle(true) },
        color = Panel,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    if (enabled) "AUTO-SHIFT ON" else "AUTO-SHIFT OFF",
                    color = if (enabled) borderColor else Dim,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(summaryLine, color = Color.White, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (enabled) {
                Surface(
                    modifier = Modifier.clickable(onClick = onKill),
                    color = Red,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        "KILL",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            } else {
                Switch(checked = false, onCheckedChange = { onToggle(true) })
            }
        }
    }
}

@Composable
private fun QuickTuneDrawer(hub: StintHub, tick: Int, onChanged: () -> Unit) {
    val favs = remember(tick) { ProfilePrefs.tunables.getFavourites().mapNotNull { TunablesRegistry.get(it) } }
    Surface(color = Panel, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Green)) {
        Column(Modifier.padding(8.dp).widthIn(min = 240.dp, max = 300.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (favs.isEmpty()) {
                Text("Star settings in Settings to pin up to 8 here.", fontSize = 11.sp, color = Dim)
            } else {
                favs.forEach { def ->
                    val valNow = ProfilePrefs.tunables.getValue(def.key) ?: def.defaultValue
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(def.label, fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        when (def.type) {
                            TunableType.BOOL -> {
                                val b = valNow as? Boolean ?: false
                                TextButton(
                                    onClick = {
                                        ProfilePrefs.tunables.setValue(def.key, !b, "hud_fav", System.currentTimeMillis())
                                        ProfilePrefs.saveAsync(writeTuningFile = true)
                                        hub.profileReloadRequested = true
                                        onChanged()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) { Text(if (b) "ON" else "OFF", fontSize = 11.sp, color = if (b) Green else Dim) }
                            }
                            TunableType.INT, TunableType.FLOAT -> {
                                val num = (valNow as? Number)?.toDouble() ?: 0.0
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(
                                        onClick = {
                                            ProfilePrefs.tunables.setValue(def.key, num - def.step, "hud_fav", System.currentTimeMillis())
                                            ProfilePrefs.saveAsync(writeTuningFile = true)
                                            hub.profileReloadRequested = true
                                            onChanged()
                                        },
                                        contentPadding = PaddingValues(4.dp)
                                    ) { Text("−", fontSize = 13.sp) }
                                    Text(
                                        if (def.type == TunableType.INT) "${num.toInt()}" else String.format(Locale.US, "%.2f", num),
                                        fontSize = 11.sp,
                                        color = Green,
                                        fontWeight = FontWeight.Bold
                                    )
                                    TextButton(
                                        onClick = {
                                            ProfilePrefs.tunables.setValue(def.key, num + def.step, "hud_fav", System.currentTimeMillis())
                                            ProfilePrefs.saveAsync(writeTuningFile = true)
                                            hub.profileReloadRequested = true
                                            onChanged()
                                        },
                                        contentPadding = PaddingValues(4.dp)
                                    ) { Text("+", fontSize = 13.sp) }
                                }
                            }
                            else -> Text(valNow.toString(), fontSize = 11.sp, color = Green)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeCardView(
    title: String,
    subtitle: String,
    selected: Boolean,
    hasLevels: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onStepLevel: (Int) -> Unit
) {
    val accent = if (selected) Green else Dim
    Surface(
        modifier = modifier.heightIn(min = 68.dp).clickable(onClick = onClick),
        color = if (selected) Color(0xF01B3A32) else Panel,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (selected) 2.5.dp else 1.dp, accent)
    ) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = if (selected) Green else Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Dim, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hasLevels) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "−",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { onStepLevel(-1) }.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Text(
                        "+",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { onStepLevel(+1) }.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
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
