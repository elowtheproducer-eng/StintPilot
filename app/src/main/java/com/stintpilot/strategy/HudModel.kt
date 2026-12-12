package com.stintpilot.strategy

import com.stintpilot.assist.TrimCause
import com.stintpilot.telemetry.GameKind
import java.util.Locale
import kotlin.math.max

/** How loudly the HUD should shout about a value. */
enum class Urgency { NONE, OK, WATCH, CRITICAL }

/** One line of the forecast card. [value] is the big number, [detail] the small print under it. */
data class HudRow(val label: String, val value: String, val detail: String, val urgency: Urgency)

/** Everything the race HUD draws from one [StintForecast]. Built by [HudModel.readout], pure and allocation-light. */
data class HudReadout(
    val hasData: Boolean,
    val headline: String,
    val headlineUrgency: Urgency,
    val fuel: HudRow,
    val tires: HudRow,
    val pit: HudRow,
    val limiterText: String,
    val confidencePct: Int
)

/** What the single-player banner shows and whether the confirm switch may be turned on. */
data class GuardBanner(val text: String, val assistsOn: Boolean, val canConfirm: Boolean)

/** One large mode card. */
data class ModeCard(val mode: StrategyMode, val title: String, val subtitle: String)

/** Setup status line and optional broadcast warning for the UDP Data Out dialog (Section 7B). */
data class UdpSetupSummary(val line: String, val broadcastHint: String?)

/**
 * Pure Kotlin view-model helpers for the Section 5/7/10/11 race HUD. No Android imports.
 */
object HudModel {
    const val FUEL_CRITICAL_LAPS = 2f
    const val FUEL_WATCH_LAPS = 4f
    const val TIRE_CRITICAL_LAPS = 1f
    const val TIRE_WATCH_LAPS = 3f

    val modeCards: List<ModeCard> = listOf(
        ModeCard(StrategyMode.PUSH, "PUSH", "Safety trims only"),
        ModeCard(StrategyMode.TIRE_SAVE, "TIRE SAVE", "Gentler corner exit & brake"),
        ModeCard(StrategyMode.FUEL_SAVE, "FUEL SAVE", "Target lift & coast"),
        ModeCard(StrategyMode.BALANCED, "BALANCED", "Tire & Fuel 1 step softer"),
        ModeCard(StrategyMode.CRUISE, "CRUISE", "SC / VSC / in-out lap"),
        ModeCard(StrategyMode.TARGET, "TARGET", "Auto-level inside window")
    )

    fun boxNow(f: StintForecast): Boolean = f.pitByLap > 0 && f.lap >= f.pitByLap

    fun fuelUrgency(f: StintForecast, tunables: TunableSnapshot? = null): Urgency {
        if (!f.supportedFuel || f.fuelLapsLeft.isNaN()) return Urgency.NONE
        val crit = tunables?.getFloat("hud.fuel_crit_laps", FUEL_CRITICAL_LAPS) ?: FUEL_CRITICAL_LAPS
        val watch = tunables?.getFloat("hud.fuel_watch_laps", FUEL_WATCH_LAPS) ?: FUEL_WATCH_LAPS
        return when {
            f.fuelLapsLeft <= crit -> Urgency.CRITICAL
            f.fuelLapsLeft <= watch -> Urgency.WATCH
            else -> Urgency.OK
        }
    }

    fun tireUrgency(f: StintForecast, tunables: TunableSnapshot? = null): Urgency {
        if (!f.supportedTires || f.tireCliffLapsLeft.isNaN()) return Urgency.NONE
        val crit = tunables?.getFloat("hud.tire_crit_laps", TIRE_CRITICAL_LAPS) ?: TIRE_CRITICAL_LAPS
        val watch = tunables?.getFloat("hud.tire_watch_laps", TIRE_WATCH_LAPS) ?: TIRE_WATCH_LAPS
        return when {
            f.tireCliffLapsLeft <= crit -> Urgency.CRITICAL
            f.tireCliffLapsLeft <= watch -> Urgency.WATCH
            else -> Urgency.OK
        }
    }

    fun pitUrgency(f: StintForecast): Urgency = when {
        f.pitByLap <= 0 -> Urgency.NONE
        boxNow(f) -> Urgency.CRITICAL
        f.pitByLap - f.lap <= 1 -> Urgency.WATCH
        else -> Urgency.OK
    }

    fun readout(
        f: StintForecast,
        latencyMs: Int = -1,
        assistsPausedLate: Boolean = false,
        queueGrowthMs: Int = 0,
        tunables: TunableSnapshot? = null
    ): HudReadout {
        val hasData = f.supportedFuel || f.supportedTires
        val fu = fuelUrgency(f, tunables)
        val tu = tireUrgency(f, tunables)
        val pu = pitUrgency(f)

        val fuelStatusSuffix = if (f.fuelStatusText.isNotBlank()) " [${f.fuelStatusText}]" else ""
        val fuel = HudRow(
            "FUEL",
            if (f.fuelLapsLeft.isNaN()) DASH else laps(f.fuelLapsLeft),
            when {
                !f.supportedFuel -> "not reported"
                else -> "empty on lap ${lapNo(f.fuelOutLap)}  |  ${pct(f.fuelPct)} left  |  ${rate(f.fuelBurnPctPerLap)}$fuelStatusSuffix"
            },
            fu
        )
        val tireStatusSuffix = if (f.tireStatusText.isNotBlank()) " [${f.tireStatusText}]" else ""
        val tires = HudRow(
            "TIRES",
            if (f.tireCliffLapsLeft.isNaN()) DASH else if (f.tireCliffLapsLeft <= 0f || f.liveCliffDetected) "PAST CLIFF" else laps(f.tireCliffLapsLeft),
            when {
                !f.supportedTires -> "not reported"
                else -> "cliff on lap ${lapNo(f.tireCliffLap)}  |  worst ${pct(f.tireWorstPct)} worn  |  ${rate(f.tireWearPctPerLap)}$tireStatusSuffix"
            },
            tu
        )
        val pit = HudRow(
            "PIT BY",
            if (f.pitByLap > 0) "LAP ${f.pitByLap}" else DASH,
            when {
                f.pitByLap <= 0 -> "needs a clean lap"
                boxNow(f) -> "box this lap"
                else -> "${f.pitByLap - f.lap} lap(s) from lap ${f.lap}"
            },
            pu
        )

        val headline: String
        val headlineUrgency: Urgency
        when {
            assistsPausedLate -> {
                val effLateMs = max(if (latencyMs >= 0) latencyMs else 0, queueGrowthMs.coerceAtLeast(0))
                val secs = effLateMs / 1000f
                headline = String.format(Locale.US, "TELEMETRY LATE %.1f s — ASSISTS PAUSED", secs)
                headlineUrgency = Urgency.CRITICAL
            }
            !hasData -> { headline = "WAITING FOR TELEMETRY"; headlineUrgency = Urgency.NONE }
            boxNow(f) -> { headline = "BOX THIS LAP"; headlineUrgency = Urgency.CRITICAL }
            fu == Urgency.CRITICAL -> { headline = "FUEL LOW"; headlineUrgency = Urgency.CRITICAL }
            tu == Urgency.CRITICAL || f.liveCliffDetected -> { headline = "TIRES AT THE CLIFF"; headlineUrgency = Urgency.CRITICAL }
            fu == Urgency.WATCH -> { headline = "WATCH FUEL"; headlineUrgency = Urgency.WATCH }
            tu == Urgency.WATCH -> { headline = "WATCH TIRES"; headlineUrgency = Urgency.WATCH }
            pu == Urgency.WATCH -> { headline = "PIT WINDOW NEXT LAP"; headlineUrgency = Urgency.WATCH }
            else -> { headline = "STINT OK"; headlineUrgency = Urgency.OK }
        }

        val limiter = when (f.limiter) {
            Limiter.FUEL -> "Limited by fuel"
            Limiter.TIRES -> "Limited by tires"
            Limiter.NONE -> "No limiter yet"
        }
        return HudReadout(
            hasData, headline, headlineUrgency, fuel, tires, pit, limiter,
            (f.confidence.coerceIn(0f, 1f) * 100f).toInt()
        )
    }

    fun modeCardTitle(card: ModeCard, level: ModeLevel, targetFrozen: Boolean = false): String {
        val lvl = if (level == ModeLevel.BASE) "" else " ${level.symbol}"
        return if (card.mode == StrategyMode.TARGET) {
            val tag = if (targetFrozen) "FROZEN" else "auto"
            "${card.title}$lvl ($tag)"
        } else {
            "${card.title}$lvl"
        }
    }

    fun contextLine(f: StintForecast): String {
        val parts = ArrayList<String>(4)
        if (f.trackName.isNotBlank()) parts += f.trackName
        val srcTag = if (f.compoundFromGame) "from game" else "manual"
        if (f.compoundName != "Unknown") parts += "${f.compoundName} ($srcTag, age ${f.tyreAgeLaps})"
        if (f.totalLaps > 0) {
            val pctStr = if (f.racePctComplete.isFinite()) String.format(Locale.US, " (%.0f%%)", f.racePctComplete) else ""
            parts += "Lap ${f.lap}/${f.totalLaps}$pctStr"
        } else if (f.lap > 0) {
            parts += "Lap ${f.lap}"
        }
        if (f.weather >= 0) {
            parts += String.format(Locale.US, "Track %d°C / Air %d°C", f.trackTempC, f.airTempC)
        }
        return parts.joinToString(" • ")
    }

    fun planLine(f: StintForecast): String {
        val marginStr = if (f.fuelMarginFinishLaps.isFinite()) {
            String.format(Locale.US, "%+.1f laps", f.fuelMarginFinishLaps)
        } else DASH
        val reqWearStr = if (f.requiredWearPerLapPct.isFinite()) {
            String.format(Locale.US, "%.1f%%/lap", f.requiredWearPerLapPct)
        } else DASH
        val special = if (f.isSpecialLap && f.specialLapReason.isNotBlank()) " • ${f.specialLapReason}" else ""
        return "Finish margin: $marginStr • Req wear: $reqWearStr$special"
    }

    fun autoShiftSummaryLine(hub: StintHub): String {
        val g = if (hub.autoShiftGear > 0) "G${hub.autoShiftGear}" else "N"
        val cross = if (hub.autoShiftCrossoverRpm > 0) "${hub.autoShiftCrossoverRpm}" else DASH
        val off = if (hub.autoShiftOffsetRpm >= 0) "+${hub.autoShiftOffsetRpm}" else "${hub.autoShiftOffsetRpm}"
        val susp = hub.autoShiftSuspendedReason
        return if (susp != null) {
            "$g • ${hub.autoShiftRpm} rpm • SUSPENDED ($susp)"
        } else {
            "$g • ${hub.autoShiftRpm} rpm • Cross $cross ($off) • ${hub.autoShiftAuditState} (${hub.autoShiftAuditPoolCount}/${hub.autoShiftAuditPoolTarget})"
        }
    }

    fun guardBanner(verdict: SessionGuard.Verdict): GuardBanner = when (verdict) {
        SessionGuard.Verdict.ALLOWED ->
            GuardBanner("Single-player confirmed: assists ARMED", assistsOn = true, canConfirm = true)
        SessionGuard.Verdict.NOT_CONFIRMED ->
            GuardBanner("Assists OFF: confirm single-player to arm", assistsOn = false, canConfirm = true)
        SessionGuard.Verdict.GAME_REPORTS_ONLINE ->
            GuardBanner("Game reports ONLINE: assists locked", assistsOn = false, canConfirm = false)
    }

    fun udpSetupSummary(
        sender: String,
        isBroadcast: Boolean?,
        pps: Int,
        latencyMs: Int,
        queueGrowthMs: Int = 0
    ): UdpSetupSummary {
        val fromPart = if (sender.isNotBlank()) "From $sender" else "From waiting"
        val modePart = when (isBroadcast) {
            true -> "broadcast"
            false -> "unicast"
            null -> "unknown"
        }
        val latPart = if (latencyMs >= 0) "$latencyMs ms" else "-"
        val line = "$fromPart, $modePart, $pps pkt/s, latency $latPart"
        val hint = if (isBroadcast == true || latencyMs > 150 || queueGrowthMs > 150) {
            "Turn off UDP Broadcast Mode in game and send to this phone's IP"
        } else {
            null
        }
        return UdpSetupSummary(line, hint)
    }

    fun trimLine(cause: Int, value: Float, limit: Float): String {
        if (cause == TrimCause.NONE) return ""
        val label = TrimCause.hudLabel(cause)
        return when (cause) {
            TrimCause.BRAKE_LOCK -> String.format(Locale.US, "%s %.2f < %.2f", label, value, limit)
            TrimCause.LATE_DATA -> label
            TrimCause.THR_LATERAL -> String.format(Locale.US, "%s %.1f > %.1f", label, value, limit)
            else -> String.format(Locale.US, "%s %.2f > %.2f", label, value, limit)
        }
    }

    fun gameUnitsHelpText(gameKind: Int): String = when (gameKind) {
        GameKind.F1 -> "F1: wheel speeds in m/s; lock uses wheel speed < ratio x car speed."
        GameKind.DIRT -> "DiRT: wheel speeds in m/s; positive slip ratio = wheelspin."
        GameKind.FORZA_HORIZON, GameKind.FORZA_MOTORSPORT ->
            "Forza: wheel rotation is reported in rad/s, so wheel < ratio x speed only catches near-total lock; slip ratio handles normal lock."
        else -> "Unknown game: assists pass through unchanged."
    }

    const val ASSIST_LIMITS_TITLE = "Static Assist Limits"
    const val LABEL_BRAKE_MAX_PRESSURE = "Brake max pressure (0.30..1.00)"
    const val LABEL_LOCK_RATIO = "Lock wheel-speed ratio (0.40..0.95)"
    const val LABEL_LOCK_CONFIRM_MS = "Lock confirm time (ms)"
    const val LABEL_BRAKE_LIFT_STRENGTH = "Brake lift strength (0..1)"
    const val LABEL_BRAKE_RELEASE_RATE = "Brake release (/s, 0.5..60)"
    const val LABEL_WHEELSPIN_THRESH = "Wheelspin slip threshold (0.05..0.60)"
    const val LABEL_WHEELSPIN_CONFIRM_MS = "Wheelspin confirm time (ms)"
    const val LABEL_LATERAL_LIMITS = "Lateral limits Low / Mid / High (m/s^2, 10..70)"
    const val LABEL_SPIN_CATCH_BETA = "Spin catch beta threshold (rad, 0.08..0.50)"
    const val LABEL_THROTTLE_CUT_STRENGTH = "Throttle cut strength (0..1)"
    const val LABEL_THROTTLE_RELEASE_RATE = "Throttle release (/s, 0.5..60)"

    const val LATE_DATA_TOGGLE_HINT =
        "Telemetry still late: toggle UDP Data Out off and on in the F1 settings"
    const val MEDIA_OFF_NO_ECHO_PROMPT =
        "No input echo with media off: tap to retry with media on"

    fun lateDataHint(assistsPausedLate: Boolean, lateDurationMs: Long): String? =
        if (assistsPausedLate && lateDurationMs > 20_000L) LATE_DATA_TOGGLE_HINT else null

    fun mediaLevelLine(level: Int, elapsedMs: Long): String? {
        if (elapsedMs !in 0L..60_000L) return null
        return when (level) {
            0 -> "Media: OFF (L0)"
            1 -> "Media: DIET (L1)"
            2 -> "Media: FULL (L2)"
            else -> null
        }
    }

    fun wifiSetupWarning(freqMhz: Int, rssiDbm: Int, linkSpeedMbps: Int): String? {
        val reasons = mutableListOf<String>()
        if (freqMhz in 2400..2500) reasons += "2.4 GHz Wi-Fi"
        if (rssiDbm in -126..-68) reasons += "weak signal ($rssiDbm dBm)"
        if (linkSpeedMbps in 1..149) reasons += "slow link ($linkSpeedMbps Mbps)"
        return if (reasons.isEmpty()) null else "Wi-Fi check: ${reasons.joinToString(", ")}"
    }

    private const val DASH = "-"
    private fun laps(v: Float) = String.format(Locale.US, "%.1f laps", v)
    private fun pct(v: Float) = if (v.isNaN()) DASH else String.format(Locale.US, "%.0f%%", v)
    private fun rate(v: Float) = if (v.isNaN()) "$DASH/lap" else String.format(Locale.US, "%.1f%%/lap", v)
    private fun lapNo(v: Int) = if (v > 0) v.toString() else DASH
}
