package com.stintpilot.strategy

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
 * Pure Kotlin view-model helpers for the Section 5/7 race HUD. No Android imports, so every threshold and every
 * string is unit tested. The thresholds here are the single source of truth: the voice callouts in
 * `StintControls` use the same constants so the screen and the voice never disagree.
 */
object HudModel {
    /** Fuel laps left at or below which the HUD goes red (same as the `fuel_low` callout). */
    const val FUEL_CRITICAL_LAPS = 2f
    const val FUEL_WATCH_LAPS = 4f
    /** Laps to the tire cliff at or below which the HUD goes red (same as `tire_falloff_window`). */
    const val TIRE_CRITICAL_LAPS = 1f
    const val TIRE_WATCH_LAPS = 3f

    val modeCards: List<ModeCard> = listOf(
        ModeCard(StrategyMode.PUSH, "PUSH", "Full pace"),
        ModeCard(StrategyMode.TIRE_SAVE, "TIRE SAVE", "Gentler brake and throttle"),
        ModeCard(StrategyMode.FUEL_SAVE, "FUEL SAVE", "Lift and coast, soft throttle")
    )

    fun boxNow(f: StintForecast): Boolean = f.pitByLap > 0 && f.lap >= f.pitByLap

    fun fuelUrgency(f: StintForecast): Urgency {
        if (!f.supportedFuel || f.fuelLapsLeft.isNaN()) return Urgency.NONE
        return when {
            f.fuelLapsLeft <= FUEL_CRITICAL_LAPS -> Urgency.CRITICAL
            f.fuelLapsLeft <= FUEL_WATCH_LAPS -> Urgency.WATCH
            else -> Urgency.OK
        }
    }

    fun tireUrgency(f: StintForecast): Urgency {
        if (!f.supportedTires || f.tireCliffLapsLeft.isNaN()) return Urgency.NONE
        return when {
            f.tireCliffLapsLeft <= TIRE_CRITICAL_LAPS -> Urgency.CRITICAL
            f.tireCliffLapsLeft <= TIRE_WATCH_LAPS -> Urgency.WATCH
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
        queueGrowthMs: Int = 0
    ): HudReadout {
        val hasData = f.supportedFuel || f.supportedTires
        val fu = fuelUrgency(f)
        val tu = tireUrgency(f)
        val pu = pitUrgency(f)

        val fuel = HudRow(
            "FUEL",
            if (f.fuelLapsLeft.isNaN()) DASH else laps(f.fuelLapsLeft),
            when {
                !f.supportedFuel -> "not reported"
                else -> "empty on lap ${lapNo(f.fuelOutLap)}  |  ${pct(f.fuelPct)} left  |  ${rate(f.fuelBurnPctPerLap)}"
            },
            fu
        )
        val tires = HudRow(
            "TIRES",
            if (f.tireCliffLapsLeft.isNaN()) DASH else if (f.tireCliffLapsLeft <= 0f) "PAST CLIFF" else laps(f.tireCliffLapsLeft),
            when {
                !f.supportedTires -> "not reported"
                else -> "cliff on lap ${lapNo(f.tireCliffLap)}  |  worst ${pct(f.tireWorstPct)} worn  |  ${rate(f.tireWearPctPerLap)}"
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
            tu == Urgency.CRITICAL -> { headline = "TIRES AT THE CLIFF"; headlineUrgency = Urgency.CRITICAL }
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
        return HudReadout(hasData, headline, headlineUrgency, fuel, tires, pit, limiter,
            (f.confidence.coerceIn(0f, 1f) * 100f).toInt())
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

    private const val DASH = "-"
    private fun laps(v: Float) = String.format(Locale.US, "%.1f laps", v)
    private fun pct(v: Float) = if (v.isNaN()) DASH else String.format(Locale.US, "%.0f%%", v)
    private fun rate(v: Float) = if (v.isNaN()) "$DASH/lap" else String.format(Locale.US, "%.1f%%/lap", v)
    private fun lapNo(v: Int) = if (v > 0) v.toString() else DASH
}
