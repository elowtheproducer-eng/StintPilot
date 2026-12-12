package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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
    val wearDeltaPct: Float = 0f,
    val specialLap: Boolean = false,
    val markerExcluded: Boolean = false,
    val fuelCorrectedLapS: Float = Float.NaN
)

/** Called on the thread that feeds [StintTracker.update]. Keep implementations non-blocking. */
interface StintListener {
    fun onLap(summary: LapSummary)
    fun onEvent(text: String)
}

/**
 * Follows the stint lap by lap and predicts tyre cliff, fuel-out lap, stint targets,
 * and finish margins (Sections 4, 10B, 10E).
 *
 * Pure Kotlin, zero Android imports. Bounded memory for 120+ lap races.
 */
class StintTracker(
    profile: GameProfile = GameProfiles.UNSUPPORTED,
    private val profileResolver: (Int) -> GameProfile = GameProfiles::forKind
) {
    companion object {
        const val MAX_LAPS = 128
        const val REFUEL_JUMP = 0.03f
        const val NEW_TIRE_DROP = 0.15f
        const val MIN_LAP_FRACTION = 0.6f
        const val MIN_LAP_METERS = 150f
        const val FUEL_EWMA = 0.45f
        const val START_OF_LAP_S = 2.0f
    }

    var profile: GameProfile = profile
        private set

    @Volatile var listener: StintListener? = null
    @Volatile var trackNames: TrackNameTable? = null
    @Volatile var manualTotalLaps: Int = 0
    @Volatile var manualCompoundName: String = ""
    @Volatile var manualTrackId: Int = -1
    @Volatile var manualPitLap: Int = 0
    @Volatile var targetStintLaps: Int = 0
    @Volatile var plannedStops: Int = 0
    @Volatile var plannedStopLaps: List<Int> = emptyList()

    val tyreSetModel = TyreSetModel()
    private val stints = ArrayList<StintRecord>(8)
    private var currentStintStartLap = 1
    private var currentStintStartWearPct = 0f
    private var currentStintCleanLaps = 0

    // ---- stint state ----
    private var seen = false
    private var lapNum = 0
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
    private var lapMarkerExcluded = false
    private var lapSpecialActive = false
    private var lapSpecialReason = ""
    private var redFlagActive = false
    private var finalLapEmittedForLap = -1

    private var knownLapLen = 0f
    private var fuelBurn = 0f
    var validFuelLaps = 0
        private set

    private var wear0 = 0f
    private val wearAtLapEnd = FloatArray(MAX_LAPS)
    private var tireLaps = 0

    // live telemetry context
    private var liveFuel = 0f
    private var liveWear = 0f
    private var liveWearFL = 0f
    private var liveWearFR = 0f
    private var liveWearRL = 0f
    private var liveWearRR = 0f
    private var liveProgress = 0f
    private var liveLap = 0
    private var liveActive = false
    private var liveSessionUid = 0L
    private var liveTrackId = -1
    private var liveTotalLaps = 0
    private var liveSessionTimeLeftS = 0
    private var liveWeather = -1
    private var liveTrackTempC = 0
    private var liveAirTempC = 0
    private var liveSafetyCarStatus = 0
    private var liveActualCompound = 0
    private var liveVisualCompound = 0
    private var liveFormula = 0
    private var liveTyreAgeLaps = 0
    private var liveReferenceLapS = 0f
    private var liveUndersteerFrames = 0
    private var liveLapFrames = 0

    val validTireLaps: Int get() = tireLaps
    val currentDisplayLap: Int get() = if (liveActive) (liveLap - profile.lapCounterBase + 1) else 0
    val currentRacePlan: RacePlan
        get() {
            val tid = if (manualTrackId >= 0) manualTrackId else liveTrackId
            val tName = if (tid >= 0) (trackNames?.nameFor(tid) ?: F1TrackCatalog.defaultTracks[tid] ?: "Track $tid") else ""
            val totLaps = if (manualTotalLaps > 0) manualTotalLaps else liveTotalLaps
            return RacePlan(
                totalLaps = totLaps,
                totalLapsFromGame = manualTotalLaps <= 0 && liveTotalLaps > 0,
                trackId = tid,
                trackName = tName,
                trackNameFromGame = manualTrackId < 0 && liveTrackId >= 0,
                sessionTimeLeftS = liveSessionTimeLeftS,
                referenceLapTimeS = liveReferenceLapS,
                plannedStops = plannedStops,
                plannedStopLaps = plannedStopLaps,
                manualPitLap = manualPitLap,
                targetStintLaps = targetStintLaps,
                stints = stints.toList()
            )
        }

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

    fun markCurrentLapExcludedByMarker() {
        lapMarkerExcluded = true
        fuelLapClean = false
        tireLapClean = false
    }

    fun onF1Event(ev: F1GameEvent) {
        when (ev.code) {
            "RDFL" -> {
                redFlagActive = true
                lapSpecialActive = true
                lapSpecialReason = "Red flag"
            }
            "CHQF", "SEND" -> {
                finishFinalLapIfPending()
            }
        }
    }

    fun recordUndersteerSample(understeering: Boolean) {
        liveLapFrames++
        if (understeering) liveUndersteerFrames++
    }

    fun reset() {
        seen = false; lapNum = 0; lastFuel = 0f; lastWear = 0f; lastDist = 0f
        lastPitStops = 0; lastTyreAgeLaps = 0; lastRewindCount = 0
        lapStartFuel = 0f; lapStartWear = 0f; lapStartDist = 0f
        fuelLapClean = false; tireLapClean = false
        lapMarkerExcluded = false; lapSpecialActive = false; lapSpecialReason = ""
        redFlagActive = false; finalLapEmittedForLap = -1
        knownLapLen = 0f; fuelBurn = 0f; validFuelLaps = 0
        wear0 = 0f; tireLaps = 0
        liveFuel = 0f; liveWear = 0f; liveProgress = 0f; liveLap = 0; liveActive = false
        liveUndersteerFrames = 0; liveLapFrames = 0
        tyreSetModel.resetForNewSet()
        stints.clear()
        currentStintStartLap = 1
        currentStintStartWearPct = 0f
        currentStintCleanLaps = 0
    }

    private fun worstWear(t: ForzaTelemetry): Float {
        val m = max(max(t.wearFL, t.wearFR), max(t.wearRL, t.wearRR))
        return profile.wearFraction(m)
    }

    fun update(t: ForzaTelemetry, tunables: TunableSnapshot? = null) {
        if (t.game != profile.kind && t.game != 0) setProfile(profileResolver(t.game))
        if (t.raceOn == 0 || profile.kind == 0) {
            if (liveActive && seen) {
                finishFinalLapIfPending()
            }
            liveActive = false
            return
        }
        val fuel = t.fuel.coerceIn(0f, 1f)
        val wear = if (profile.tireSupported) worstWear(t) else 0f
        val dist = t.distance

        if (t.f1SessionUid != 0L) liveSessionUid = t.f1SessionUid
        if (t.trackOrdinal >= 0) liveTrackId = t.trackOrdinal
        if (t.totalLaps > 0) liveTotalLaps = t.totalLaps
        if (t.sessionTimeLeftS > 0) liveSessionTimeLeftS = t.sessionTimeLeftS
        if (t.weather >= 0) liveWeather = t.weather
        liveTrackTempC = t.trackTempC
        liveAirTempC = t.airTempC
        liveSafetyCarStatus = t.safetyCarStatus
        liveFormula = t.formula
        liveTyreAgeLaps = t.tyreAgeLaps
        if (t.lastLapS > 10f && t.lastLapS < 600f) {
            liveReferenceLapS = if (liveReferenceLapS <= 0f) t.lastLapS else min(liveReferenceLapS, t.lastLapS)
        }

        if (profile.tireSupported) {
            liveWearFL = profile.wearFraction(t.wearFL) * 100f
            liveWearFR = profile.wearFraction(t.wearFR) * 100f
            liveWearRL = profile.wearFraction(t.wearRL) * 100f
            liveWearRR = profile.wearFraction(t.wearRR) * 100f
        }

        // Detect wet <-> dry compound transition (10B)
        if (t.game == GameKind.F1 && (t.visualTyreCompound > 0 || t.tyreCompound > 0)) {
            val prevWet = F1CompoundCatalog.categoryFor(liveVisualCompound, liveActualCompound, liveFormula).isWet
            val nowWet = F1CompoundCatalog.categoryFor(t.visualTyreCompound, t.tyreCompound, t.formula).isWet
            if ((liveVisualCompound > 0 || liveActualCompound > 0) && prevWet != nowWet) {
                tyreSetModel.resetForNewSet()
                tireLaps = 0
                wear0 = wear
                listener?.onEvent("compound_weather_switch wet=$nowWet")
            }
            liveActualCompound = t.tyreCompound
            liveVisualCompound = t.visualTyreCompound
        }

        val excludeSc = tunables?.getBool("plan.sc_exclude_from_baseline", true) ?: true
        if (excludeSc && (t.safetyCarStatus > 0 || redFlagActive)) {
            lapSpecialActive = true
            lapSpecialReason = when {
                redFlagActive -> "Red flag"
                t.safetyCarStatus == 2 -> "VSC"
                t.safetyCarStatus == 3 -> "Formation"
                else -> "Safety car"
            }
        }

        if (!seen) {
            seen = true
            lapNum = t.lapNumber
            lapStartFuel = fuel; lapStartWear = wear; lapStartDist = dist
            val sawStart = t.curLapS in 0f..START_OF_LAP_S
            fuelLapClean = sawStart; tireLapClean = sawStart
            wear0 = wear; tireLaps = 0
            lastFuel = fuel; lastWear = wear; lastDist = dist
            lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps; lastRewindCount = t.rewindCount
            currentStintStartLap = max(1, t.lapNumber - profile.lapCounterBase + 1)
            currentStintStartWearPct = wear * 100f
            currentStintCleanLaps = 0
        }

        if (t.rewindCount != lastRewindCount) {
            lastRewindCount = t.rewindCount
            lapNum = t.lapNumber
            lapStartFuel = fuel; lapStartWear = wear; lapStartDist = dist
            fuelLapClean = false; tireLapClean = false; lapMarkerExcluded = true
            lastFuel = fuel; lastWear = wear; lastDist = dist
            lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps
            listener?.onEvent("rewind_detected count=${t.rewindCount} lap=${t.lapNumber} dist=$dist")
        }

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
            lastFuel = fuel; lastWear = wear; lastDist = dist
            lastPitStops = t.pitStops; lastTyreAgeLaps = t.tyreAgeLaps; lastRewindCount = t.rewindCount
            currentStintStartLap = max(1, t.lapNumber - profile.lapCounterBase + 1)
            currentStintStartWearPct = wear * 100f
        }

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
            val dispLap = t.lapNumber - profile.lapCounterBase + 1
            if (dispLap > currentStintStartLap) {
                val cName = F1CompoundCatalog.visualName(liveVisualCompound, liveFormula)
                stints.add(
                    StintRecord(
                        stintNumber = stints.size + 1,
                        startLap = currentStintStartLap,
                        endLap = dispLap,
                        compound = cName,
                        startWearPct = currentStintStartWearPct,
                        endWearPct = lastWear * 100f,
                        cleanLaps = currentStintCleanLaps
                    )
                )
            }
            currentStintStartLap = dispLap
            currentStintStartWearPct = wear * 100f
            currentStintCleanLaps = 0
            tireLapClean = false
            wear0 = wear
            lapStartWear = wear
            tireLaps = 0
            tyreSetModel.resetForNewSet()
            listener?.onEvent("new tires detected wear_pct=${wear * 100f} lap=$dispLap")
        }
        lastPitStops = t.pitStops
        lastTyreAgeLaps = t.tyreAgeLaps

        if (t.lapNumber != lapNum) {
            finishLap(fuel, wear, dist, t.lastLapS, tunables)
            lapNum = t.lapNumber
            lapStartFuel = fuel
            lapStartWear = wear
            lapStartDist = dist
            fuelLapClean = true
            if (!tireLapClean) { wear0 = wear; tireLaps = 0 }
            lapStartWear = wear
            tireLapClean = true
            lapMarkerExcluded = false
            lapSpecialActive = excludeSc && (t.safetyCarStatus > 0 || redFlagActive)
            if (!lapSpecialActive) lapSpecialReason = ""
            redFlagActive = false
            liveUndersteerFrames = 0
            liveLapFrames = 0
        }

        lastFuel = fuel; lastWear = wear; lastDist = dist
        liveFuel = fuel; liveWear = wear; liveLap = t.lapNumber
        liveProgress = if (knownLapLen > 0f) ((dist - lapStartDist) / knownLapLen).coerceIn(0f, 0.999f) else 0f
        liveActive = true
    }

    /** Emits `lap_done` for the final lap when the race ends (Finding 5, 10A). */
    fun finishFinalLapIfPending() {
        if (!seen || finalLapEmittedForLap == lapNum) return
        val lapDist = lastDist - lapStartDist
        if (lapDist >= MIN_LAP_METERS) {
            finishLap(lastFuel, lastWear, lastDist, Float.NaN, null)
            finalLapEmittedForLap = lapNum
        }
    }

    private fun finishLap(fuel: Float, wear: Float, dist: Float, lapTimeS: Float, tunables: TunableSnapshot?) {
        finalLapEmittedForLap = lapNum
        val dispLap = lapNum - profile.lapCounterBase + 1
        val lapDist = dist - lapStartDist
        val longEnough = if (knownLapLen > 0f) lapDist >= MIN_LAP_FRACTION * knownLapLen
        else lapDist >= MIN_LAP_METERS

        val cleanForFuel = fuelLapClean && longEnough && !lapSpecialActive && !lapMarkerExcluded && dispLap > 1
        val cleanForTire = tireLapClean && longEnough && !lapSpecialActive && !lapMarkerExcluded && dispLap > 1

        if (cleanForFuel && profile.fuelSupported) {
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
        val slope = tunables?.getFloat("tyres.fuel_time_slope_s_per_pct", 0.03f) ?: 0.03f
        val winLaps = tunables?.getInt("tyres.learner_window_laps", 8) ?: 8
        val understeerShare = if (liveLapFrames > 0) liveUndersteerFrames.toFloat() / liveLapFrames else 0f

        if (cleanForTire && profile.tireSupported) {
            tyreSetModel.recordCleanLap(
                wearDeltaPct = wearDelta,
                rawLapTimeS = lapTimeS,
                lapStartFuelPct = lapStartFuel * 100f,
                fuelTimeSlopeSPerPct = slope,
                understeerShare = understeerShare,
                windowLaps = winLaps
            )
            currentStintCleanLaps++
            if (tireLaps < MAX_LAPS) {
                wearAtLapEnd[tireLaps] = wear
                tireLaps++
            } else {
                // Keep sliding window bounded for 120+ lap races
                System.arraycopy(wearAtLapEnd, 1, wearAtLapEnd, 0, MAX_LAPS - 1)
                wearAtLapEnd[MAX_LAPS - 1] = wear
            }
        } else if (!tireLapClean) {
            tireLaps = 0
        }

        listener?.onLap(
            LapSummary(
                lap = dispLap,
                lapTimeS = lapTimeS,
                distanceM = lapDist,
                fuelUsedPct = used * 100f,
                wearEndWorstPct = wear * 100f,
                fuelClean = fuelLapClean && !lapSpecialActive && !lapMarkerExcluded,
                tireClean = tireLapClean && !lapSpecialActive && !lapMarkerExcluded,
                counted = longEnough,
                wearDeltaPct = wearDelta,
                specialLap = lapSpecialActive,
                markerExcluded = lapMarkerExcluded,
                fuelCorrectedLapS = tyreSetModel.lastFuelCorrectedLapS
            )
        )
    }

    private class Fit(val a: Float, val b: Float)

    private fun fitTires(wearMult: Float, priorWearPerLapPct: Float, cliffWear: Float): Fit? {
        val n = tireLaps
        if (n < 1) {
            return if (priorWearPerLapPct.isFinite() && priorWearPerLapPct > 0f) {
                val aPrior = (priorWearPerLapPct / 100f) * wearMult
                Fit(aPrior, profile.tireCurvePrior * aPrior * 0.5f)
            } else null
        }
        var sk2 = 0.0; var sk3 = 0.0; var sk4 = 0.0; var sky = 0.0; var sk2y = 0.0
        for (i in 0 until n) {
            val k = (i + 1).toDouble()
            val y = (wearAtLapEnd[i] - wear0).toDouble()
            sk2 += k * k; sk3 += k * k * k; sk4 += k * k * k * k
            sky += k * y; sk2y += k * k * y
        }
        val aLin = max((sky / sk2).toFloat(), 0f)
        // Damped trend when few laps (< 3) so 1-2 readings don't extrapolate wildly (10B, 10E)
        var a = if (n < 3 && priorWearPerLapPct.isFinite() && priorWearPerLapPct > 0f) {
            val w = n / 3f
            w * aLin + (1f - w) * (priorWearPerLapPct / 100f)
        } else {
            aLin
        }
        var b: Float
        if (n >= 4) {
            val det = sk2 * sk4 - sk3 * sk3
            if (det > 1e-9) {
                val aF = ((sky * sk4 - sk2y * sk3) / det).toFloat()
                val bF = ((sk2 * sk2y - sk3 * sky) / det).toFloat()
                if (bF >= 0f && aF > 0f) {
                    val w = (n - 3f) / (n - 3f + 4f)
                    a = aF
                    val bPrior = profile.tireCurvePrior * a
                    b = w * bF + (1f - w) * bPrior
                } else {
                    b = profile.tireCurvePrior * a * 0.5f
                }
            } else b = profile.tireCurvePrior * a
        } else {
            b = profile.tireCurvePrior * a * 0.4f
        }
        return Fit(a * wearMult, b * wearMult)
    }

    private fun lapsUntil(fit: Fit, kNow: Float, targetWear: Float): Float {
        val remaining = targetWear - liveWear
        if (remaining <= 0f) return 0f
        val aLocal = fit.a + 2f * fit.b * kNow
        if (aLocal <= 1e-6f) return Float.POSITIVE_INFINITY
        return if (fit.b < 1e-7f) remaining / aLocal
        else (-aLocal + sqrt(aLocal * aLocal + 4f * fit.b * remaining)) / (2f * fit.b)
    }

    fun buildCheckpoint(
        runId: String,
        partNumber: Int,
        mode: StrategyMode,
        modeLevel: ModeLevel,
        shiftSessionOffsetRpm: Int
    ): RaceCheckpoint = RaceCheckpoint(
        runId = runId,
        partNumber = partNumber,
        gameKind = profile.kind,
        trackId = if (manualTrackId >= 0) manualTrackId else liveTrackId,
        sessionUid = liveSessionUid,
        currentLap = currentDisplayLap,
        totalLaps = if (manualTotalLaps > 0) manualTotalLaps else liveTotalLaps,
        mode = mode,
        modeLevel = modeLevel,
        fuelBaselinePct = fuelBurn * 100f,
        wearBaselinePct = wear0 * 100f,
        shiftSessionOffsetRpm = shiftSessionOffsetRpm,
        plannedStops = plannedStops,
        plannedStopLaps = plannedStopLaps,
        targetStintLaps = targetStintLaps,
        stints = stints.toList(),
        savedAtWallMs = System.currentTimeMillis()
    )

    fun restoreFromCheckpoint(cp: RaceCheckpoint) {
        if (cp.fuelBaselinePct > 0.05f) {
            fuelBurn = cp.fuelBaselinePct / 100f
            validFuelLaps = max(validFuelLaps, 2)
        }
        if (cp.trackId >= 0 && liveTrackId < 0) liveTrackId = cp.trackId
        if (cp.totalLaps > 0 && liveTotalLaps <= 0) liveTotalLaps = cp.totalLaps
        plannedStops = cp.plannedStops
        plannedStopLaps = cp.plannedStopLaps
        targetStintLaps = cp.targetStintLaps
        stints.clear()
        stints.addAll(cp.stints)
    }

    fun forecast(
        mode: StrategyMode = StrategyMode.PUSH,
        modeLevel: ModeLevel = ModeLevel.BASE,
        learner: ModeMultiplierLearner? = null,
        tunables: TunableSnapshot? = null
    ): StintForecast {
        if (!liveActive) return StintForecast.EMPTY.copy(mode = mode, modeLevel = modeLevel)
        val base = profile.lapCounterBase
        val dispLap = liveLap - base + 1
        val kNow = tireLaps + liveProgress

        val gameId = profile.id
        val fMultOrNan = learner?.fuelMultOrNaN(gameId, mode, modeLevel) ?: (if (mode == StrategyMode.PUSH) 1f else Float.NaN)
        val wMultOrNan = learner?.wearMultOrNaN(gameId, mode, modeLevel) ?: (if (mode == StrategyMode.PUSH) 1f else Float.NaN)
        val modeMeasured = fMultOrNan.isFinite() || wMultOrNan.isFinite() || mode == StrategyMode.PUSH
        val fuelBurnMult = if (fMultOrNan.isFinite()) fMultOrNan else 1.0f
        val tireWearMult = if (wMultOrNan.isFinite()) wMultOrNan else 1.0f

        val reservePct = if (profile.kind == GameKind.F1) {
            tunables?.getFloat("fuel.reserve_f1_pct", profile.fuelReserve * 100f) ?: (profile.fuelReserve * 100f)
        } else {
            profile.fuelReserve * 100f
        }
        val reserveFrac = (reservePct / 100f).coerceIn(0f, 0.25f)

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
            fuelLapsLeft = max(0f, (liveFuel - reserveFrac) / burnMode)
            val ahead = liveProgress + fuelLapsLeft
            fuelOut = dispLap + floor(ahead).toInt()
            lastFull = fuelOut - 1
        }
        val fuelStatusText = when {
            !profile.fuelSupported -> "unsupported"
            validFuelLaps == 0 && fuelLapsLeft.isFinite() -> "learning, 0 laps"
            validFuelLaps == 0 -> "unmeasured"
            validFuelLaps == 1 -> "learning, 1 lap"
            else -> "learned, $validFuelLaps laps"
        }

        // ---- tires
        val tyreSnap = tyreSetModel.snapshot(
            gameKind = profile.kind,
            actualCode = liveActualCompound,
            visualCode = liveVisualCompound,
            formula = liveFormula,
            manualCompoundName = manualCompoundName,
            profile = profile,
            tunables = tunables
        )
        val cliffWear = (tyreSnap.cliffWearPct / 100f).coerceIn(0.20f, 0.99f)
        val deadWear = (tyreSnap.deadWearPct / 100f).coerceIn(cliffWear, 1.0f)

        var cliffLaps = Float.NaN
        var cliffLap = -1
        var deadLap = -1
        var wearPerLap = Float.NaN
        val fit = if (profile.tireSupported && !(tyreSnap.isWet && tyreSnap.sampleCount == 0)) {
            fitTires(tireWearMult, tyreSnap.priorWearPerLapPct, cliffWear)
        } else null
        if (fit != null) {
            wearPerLap = fit.a + fit.b * (2f * kNow + 1f)
            cliffLaps = lapsUntil(fit, kNow, cliffWear)
            if (cliffLaps.isFinite()) cliffLap = dispLap + floor(liveProgress + cliffLaps).toInt()
            val deadLaps = lapsUntil(fit, kNow, deadWear)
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

        // ---- plan & suggestions (10B, 10D.4)
        val finishMarginLaps = tunables?.getFloat("fuel.finish_margin_laps", 0.3f) ?: 0.3f
        val suggestionsEnabled = tunables?.getBool("modes.suggestions_enabled", true) ?: true
        val plan = currentRacePlan.copy(
            finishMarginLaps = finishMarginLaps,
            fuelReservePct = reservePct
        )
        val planResult = if (learner != null) {
            StintPlanner.evaluate(
                plan = plan,
                currentLap = dispLap,
                lapProgress = liveProgress,
                fuelPct = liveFuel * 100f,
                fuelBurnPctPerLap = if (burn > 0f) burnMode * 100f else Float.NaN,
                tireWorstPct = liveWear * 100f,
                cliffWearPct = tyreSnap.cliffWearPct,
                measuredWearPerLapPct = if (wearPerLap.isFinite()) wearPerLap * 100f else Float.NaN,
                safetyCarStatus = liveSafetyCarStatus,
                gameId = gameId,
                currentMode = mode,
                learner = learner,
                suggestionsEnabled = suggestionsEnabled
            )
        } else {
            StintPlanResult(
                lapsRemainingFinish = plan.lapsRemainingFinish(dispLap, liveProgress),
                lapsRemainingStint = plan.lapsRemainingStint(dispLap, liveProgress),
                racePctComplete = if (plan.totalLaps > 0) (((dispLap - 1 + liveProgress) / plan.totalLaps) * 100f).coerceIn(0f, 100f) else Float.NaN,
                fuelMarginFinishLaps = Float.NaN,
                fuelToNextStopLaps = Float.NaN,
                requiredWearPerLapPct = Float.NaN,
                suggestion = null
            )
        }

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
            mode = mode,
            modeLevel = modeLevel,
            totalLaps = plan.totalLaps,
            racePctComplete = planResult.racePctComplete,
            lapsRemainingFinish = planResult.lapsRemainingFinish,
            lapsRemainingStint = planResult.lapsRemainingStint,
            fuelMarginFinishLaps = planResult.fuelMarginFinishLaps,
            fuelToNextStopLaps = planResult.fuelToNextStopLaps,
            requiredWearPerLapPct = planResult.requiredWearPerLapPct,
            compoundName = tyreSnap.compoundName,
            compoundFromGame = tyreSnap.compoundFromGame,
            isWetCompound = tyreSnap.isWet,
            tyreAgeLaps = liveTyreAgeLaps,
            wearFLPct = if (profile.tireSupported) liveWearFL else Float.NaN,
            wearFRPct = if (profile.tireSupported) liveWearFR else Float.NaN,
            wearRLPct = if (profile.tireSupported) liveWearRL else Float.NaN,
            wearRRPct = if (profile.tireSupported) liveWearRR else Float.NaN,
            tireStatusText = tyreSnap.statusText,
            fuelStatusText = fuelStatusText,
            liveCliffDetected = tyreSnap.liveCliffDetected,
            weather = liveWeather,
            trackTempC = liveTrackTempC,
            airTempC = liveAirTempC,
            trackName = plan.trackName,
            isSpecialLap = lapSpecialActive,
            specialLapReason = lapSpecialReason,
            currentLapCleanFuel = fuelLapClean,
            currentLapCleanTire = tireLapClean,
            modeEffectMeasured = modeMeasured,
            suggestion = planResult.suggestion
        )
    }
}
