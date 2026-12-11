package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Follows the stint lap by lap and predicts the lap tires reach the grip cliff and the lap fuel runs out.
 * Pure Kotlin, no Android imports. Feed it every telemetry packet with [update]; read [forecast] at UI rate.
 *
 * Design notes
 *  - Laps are judged "clean" only if we watched them from the start and saw no pit event, so a partial first
 *    lap or an in-lap never poisons the burn / wear rates.
 *  - Fuel: recency-weighted burn per lap (fraction of tank). Before the first clean lap a live estimate from
 *    the current lap is used (low confidence).
 *  - Tires: wear(k) = a*k + b*k^2 over laps k since the stint began, so the accelerating wear that games show
 *    near the end of a stint is captured. With few laps b comes from the game profile's prior and is blended
 *    towards the fit as laps accumulate. The prediction is re-anchored to the live wear reading every call.
 *  - Mode what-ifs scale burn and wear by [StrategyMode] multipliers.
 */
/** One finished lap, as the tracker saw it. Percent values are of a full tank / fully worn tire. */
data class LapSummary(
    val lap: Int,
    val lapTimeS: Float,
    val distanceM: Float,
    val fuelUsedPct: Float,
    val wearEndWorstPct: Float,
    val fuelClean: Boolean,
    val tireClean: Boolean,
    val counted: Boolean,
    val wearDeltaPct: Float = 0f
)

/** Called on the thread that feeds [StintTracker.update]. Keep implementations non-blocking. */
interface StintListener {
    fun onLap(summary: LapSummary)
    fun onEvent(text: String)
}

class StintTracker(
    profile: GameProfile = GameProfiles.UNSUPPORTED,
    private val profileResolver: (Int) -> GameProfile = GameProfiles::forKind
) {
    companion object {
        const val MAX_LAPS = 64
        const val REFUEL_JUMP = 0.03f      // fuel rising by more than this between packets = refuel
        const val NEW_TIRE_DROP = 0.15f    // wear falling by more than this = fresh tires
        const val MIN_LAP_FRACTION = 0.6f  // a clean lap must cover this much of the known lap length
        const val MIN_LAP_METERS = 150f
        const val FUEL_EWMA = 0.45f
        const val START_OF_LAP_S = 2.0f    // lap clock below this on first sight = we saw the lap start
    }

    var profile: GameProfile = profile
        private set

    @Volatile var listener: StintListener? = null

    // ---- stint state ----
    private var seen = false
    private var lapNum = 0                  // raw game lap number
    private var lastFuel = 0f
    private var lastWear = 0f
    private var lastDist = 0f
    private var lastPitStops = 0
    private var lastTyreAgeLaps = 0
    private var lastRewindCount = 0
    private var lapStartFuel = 0f
    private var lapStartWear = 0f
    private var lapStartDist = 0f
    private var fuelLapClean = false
    private var tireLapClean = false

    private var knownLapLen = 0f
    private var fuelBurn = 0f               // EWMA fraction per lap
    var validFuelLaps = 0
        private set

    private var wear0 = 0f                  // wear at the start of the tire baseline
    private val wearAtLapEnd = FloatArray(MAX_LAPS)   // fraction worn after k laps (index 0 = k 1)
    private var tireLaps = 0

    // live
    private var liveFuel = 0f
    private var liveWear = 0f
    private var liveProgress = 0f
    private var liveLap = 0
    private var liveActive = false

    val validTireLaps: Int get() = tireLaps

    fun setProfile(p: GameProfile) {
        if (p.id != profile.id) {
            profile = p
            reset()
        } else {
            profile = p
        }
    }

    fun refreshProfile() {
        if (profile.kind != 0) profile = profileResolver(profile.kind)
    }

    fun reset() {
        seen = false; lapNum = 0; lastFuel = 0f; lastWear = 0f; lastDist = 0f; lastPitStops = 0; lastTyreAgeLaps = 0; lastRewindCount = 0
        lapStartFuel = 0f; lapStartWear = 0f; lapStartDist = 0f; fuelLapClean = false; tireLapClean = false
        knownLapLen = 0f; fuelBurn = 0f; validFuelLaps = 0
        wear0 = 0f; tireLaps = 0
        liveFuel = 0f; liveWear = 0f; liveProgress = 0f; liveLap = 0; liveActive = false
    }

    /** Max of the four tires as a 0..1 fraction. */
    private fun worstWear(t: ForzaTelemetry): Float {
        val m = max(max(t.wearFL, t.wearFR), max(t.wearRL, t.wearRR))
        return profile.wearFraction(m)
    }

    fun update(t: ForzaTelemetry) {
        // Follow the game that is actually sending; switching games starts a new stint.
        if (t.game != profile.kind && t.game != 0) setProfile(profileResolver(t.game))
        if (t.raceOn == 0 || profile.kind == 0) {
            liveActive = false
            return
        }
        val fuel = t.fuel.coerceIn(0f, 1f)
        val wear = if (profile.tireSupported) worstWear(t) else 0f
        val dist = t.distance

        if (!seen) {
            seen = true
            lapNum = t.lapNumber
            lapStartFuel = fuel; lapStartWear = wear; lapStartDist = dist
            val sawStart = t.curLapS in 0f..START_OF_LAP_S
            fuelLapClean = sawStart; tireLapClean = sawStart
            wear0 = wear; tireLaps = 0
            lastFuel = fuel; lastWear = wear; lastDist = dist; lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps
            lastRewindCount = t.rewindCount
        }

        // Rewind handling before restart check: rebase baselines, keep fuel & tire history, mark lap not clean.
        if (t.rewindCount != lastRewindCount) {
            lastRewindCount = t.rewindCount
            lapNum = t.lapNumber
            lapStartFuel = fuel; lapStartWear = wear; lapStartDist = dist
            fuelLapClean = false; tireLapClean = false
            lastFuel = fuel; lastWear = wear; lastDist = dist
            lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps
            listener?.onEvent("rewind_detected count=${t.rewindCount} lap=${t.lapNumber} dist=$dist")
        }

        // Session restart / new race: the lap counter went backwards or the odometer reset.
        if (t.lapNumber < lapNum || dist < lastDist - 50f) {
            listener?.onEvent("session restart detected lap=${t.lapNumber} dist=$dist")
            val keepProfile = profile
            reset()
            profile = keepProfile
            seen = true
            lapNum = t.lapNumber
            lapStartFuel = fuel; lapStartWear = wear; lapStartDist = dist
            val sawStart = t.curLapS in 0f..START_OF_LAP_S
            fuelLapClean = sawStart; tireLapClean = sawStart
            wear0 = wear; tireLaps = 0
            lastFuel = fuel; lastWear = wear; lastDist = dist; lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps
            lastRewindCount = t.rewindCount
        }

        // Pit events inside a lap spoil that lap for the rate that was affected.
        val hasLivePitSignals = profile.hasPitSignals &&
            (t.f1SessionUid != 0L || t.pitStatus != 0 || t.pitStops != 0 || t.tyreAgeLaps != 0)
        val refueled = if (hasLivePitSignals) {
            profile.fuelSupported && fuel - lastFuel > REFUEL_JUMP && t.pitStatus != 0
        } else {
            profile.fuelSupported && fuel - lastFuel > REFUEL_JUMP
        }
        if (refueled) {
            fuelLapClean = false
            lapStartFuel = fuel
            listener?.onEvent("refuel detected fuel_pct=${fuel * 100f} lap=${t.lapNumber - profile.lapCounterBase + 1}")
        }
        val newTires = if (hasLivePitSignals) {
            profile.tireSupported && (t.pitStops > lastPitStops || (lastTyreAgeLaps > 0 && t.tyreAgeLaps == 0))
        } else {
            profile.tireSupported && lastWear - wear > NEW_TIRE_DROP
        }
        if (newTires) {
            // Fresh tires: a new tire baseline starts here.
            tireLapClean = false
            wear0 = wear
            lapStartWear = wear
            tireLaps = 0
            listener?.onEvent("new tires detected wear_pct=${wear * 100f} lap=${t.lapNumber - profile.lapCounterBase + 1}")
        }
        lastPitStops = t.pitStops
        lastTyreAgeLaps = t.tyreAgeLaps

        if (t.lapNumber != lapNum) {
            finishLap(fuel, wear, dist, t.lastLapS)
            lapNum = t.lapNumber
            lapStartFuel = fuel
            lapStartWear = wear
            lapStartDist = dist
            fuelLapClean = true
            // After an unclean lap the tire baseline restarts at this line.
            if (!tireLapClean) { wear0 = wear; tireLaps = 0 }
            lapStartWear = wear
            tireLapClean = true
        }

        lastFuel = fuel; lastWear = wear; lastDist = dist
        liveFuel = fuel; liveWear = wear; liveLap = t.lapNumber
        liveProgress = if (knownLapLen > 0f) ((dist - lapStartDist) / knownLapLen).coerceIn(0f, 0.999f) else 0f
        liveActive = true
    }

    private fun finishLap(fuel: Float, wear: Float, dist: Float, lapTimeS: Float) {
        val lapDist = dist - lapStartDist
        val longEnough = if (knownLapLen > 0f) lapDist >= MIN_LAP_FRACTION * knownLapLen
                         else lapDist >= MIN_LAP_METERS
        if (fuelLapClean && profile.fuelSupported && longEnough) {
            val used = lapStartFuel - fuel
            if (used > 0.0005f && used < 0.5f) {
                fuelBurn = if (validFuelLaps == 0) used else fuelBurn + FUEL_EWMA * (used - fuelBurn)
                validFuelLaps++
            }
        }
        if (longEnough && lapDist > 0f) {
            knownLapLen = if (knownLapLen == 0f) lapDist else knownLapLen + 0.3f * (lapDist - knownLapLen)
        }
        val used = lapStartFuel - fuel
        val wearDelta = max(0f, wear - lapStartWear) * 100f
        listener?.onLap(
            LapSummary(
                lap = lapNum - profile.lapCounterBase + 1, lapTimeS = lapTimeS, distanceM = lapDist,
                fuelUsedPct = used * 100f, wearEndWorstPct = wear * 100f,
                fuelClean = fuelLapClean, tireClean = tireLapClean, counted = longEnough,
                wearDeltaPct = wearDelta
            )
        )
        if (tireLapClean && profile.tireSupported && longEnough && tireLaps < MAX_LAPS) {
            wearAtLapEnd[tireLaps] = wear
            tireLaps++
        } else if (!tireLapClean) {
            tireLaps = 0
        }
    }

    // ------------------------------------------------------------------ prediction

    private class Fit(val a: Float, val b: Float)

    /** Wear curve over laps since the baseline: y(k) = a*k + b*k^2, y = wear - wear0. */
    private fun fitTires(wearMult: Float): Fit? {
        val n = tireLaps
        if (n < 1) return null
        var sk2 = 0.0; var sk3 = 0.0; var sk4 = 0.0; var sky = 0.0; var sk2y = 0.0
        for (i in 0 until n) {
            val k = (i + 1).toDouble()
            val y = (wearAtLapEnd[i] - wear0).toDouble()
            sk2 += k * k; sk3 += k * k * k; sk4 += k * k * k * k
            sky += k * y; sk2y += k * k * y
        }
        val aLin = (sky / sk2).toFloat()
        var a = max(aLin, 0f)
        var b: Float
        if (n >= 3) {
            val det = sk2 * sk4 - sk3 * sk3
            if (det > 1e-9) {
                val aF = ((sky * sk4 - sk2y * sk3) / det).toFloat()
                val bF = ((sk2 * sk2y - sk3 * sky) / det).toFloat()
                if (bF >= 0f && aF > 0f) {
                    val w = (n - 2f) / (n - 2f + 3f)
                    a = aF
                    val bPrior = profile.tireCurvePrior * a
                    b = w * bF + (1f - w) * bPrior
                } else {
                    b = profile.tireCurvePrior * a * 0.5f
                }
            } else b = profile.tireCurvePrior * a
        } else {
            b = profile.tireCurvePrior * a
        }
        return Fit(a * wearMult, b * wearMult)
    }

    /** Laps from the current position until wear reaches [targetWear], anchored to the live reading. */
    private fun lapsUntil(fit: Fit, kNow: Float, targetWear: Float): Float {
        val remaining = targetWear - liveWear
        if (remaining <= 0f) return 0f
        val aLocal = fit.a + 2f * fit.b * kNow
        if (aLocal <= 1e-6f) return Float.POSITIVE_INFINITY
        return if (fit.b < 1e-7f) remaining / aLocal
        else (-aLocal + sqrt(aLocal * aLocal + 4f * fit.b * remaining)) / (2f * fit.b)
    }

    fun forecast(
        mode: StrategyMode = StrategyMode.PUSH,
        fuelBurnMult: Float = mode.fuelBurnMult,
        tireWearMult: Float = mode.tireWearMult
    ): StintForecast {
        if (!liveActive) return StintForecast.EMPTY.copy(mode = mode)
        val base = profile.lapCounterBase
        val dispLap = liveLap - base + 1
        val kNow = tireLaps + liveProgress

        // ---- fuel
        var burn = fuelBurn
        var fuelConf = 1f
        if (validFuelLaps == 0 && liveProgress > 0.15f) {
            burn = (lapStartFuel - liveFuel) / liveProgress
            fuelConf = 0.25f
        }
        val burnMode = burn * fuelBurnMult
        var fuelLapsLeft = Float.NaN
        var fuelOut = -1
        var lastFull = -1
        if (profile.fuelSupported && burnMode > 1e-5f) {
            fuelLapsLeft = max(0f, (liveFuel - profile.fuelReserve) / burnMode)
            val ahead = liveProgress + fuelLapsLeft
            fuelOut = dispLap + floor(ahead).toInt()
            lastFull = fuelOut - 1
        }

        // ---- tires
        var cliffLaps = Float.NaN
        var cliffLap = -1
        var deadLap = -1
        var wearPerLap = Float.NaN
        val fit = if (profile.tireSupported) fitTires(tireWearMult) else null
        if (fit != null) {
            wearPerLap = fit.a + fit.b * (2f * kNow + 1f)
            cliffLaps = lapsUntil(fit, kNow, profile.tireCliffWear)
            if (cliffLaps.isFinite()) cliffLap = dispLap + floor(liveProgress + cliffLaps).toInt()
            val deadLaps = lapsUntil(fit, kNow, profile.tireDeadWear)
            if (deadLaps.isFinite()) deadLap = dispLap + floor(liveProgress + deadLaps).toInt()
        }

        // ---- combine
        val fuelKnown = lastFull >= 0
        val tireKnown = cliffLap >= 0
        val limiter: Limiter
        val pitBy: Int
        when {
            fuelKnown && tireKnown ->
                if (lastFull <= cliffLap - 1) { limiter = Limiter.FUEL; pitBy = lastFull }
                else { limiter = Limiter.TIRES; pitBy = cliffLap - 1 }
            fuelKnown -> { limiter = Limiter.FUEL; pitBy = lastFull }
            tireKnown -> { limiter = Limiter.TIRES; pitBy = cliffLap - 1 }
            else -> { limiter = Limiter.NONE; pitBy = -1 }
        }
        val cleanLaps = max(validFuelLaps, tireLaps)
        val conf = if (cleanLaps == 0) (if (fuelKnown) fuelConf else 0f) else min(1f, cleanLaps / 4f)

        return StintForecast(
            supportedFuel = profile.fuelSupported,
            supportedTires = profile.tireSupported,
            lap = dispLap,
            lapProgress = liveProgress,
            validFuelLaps = validFuelLaps,
            validTireLaps = tireLaps,
            confidence = conf.coerceIn(0f, 1f),
            fuelPct = liveFuel * 100f,
            fuelBurnPctPerLap = if (burn > 0f) burnMode * 100f else Float.NaN,
            fuelLapsLeft = fuelLapsLeft,
            fuelOutLap = fuelOut,
            lastFullLapOnFuel = lastFull,
            tireWorstPct = liveWear * 100f,
            tireWearPctPerLap = if (wearPerLap.isFinite()) wearPerLap * 100f else Float.NaN,
            tireCliffLapsLeft = cliffLaps,
            tireCliffLap = cliffLap,
            tireDeadLap = deadLap,
            limiter = limiter,
            pitByLap = pitBy,
            mode = mode
        )
    }
}
