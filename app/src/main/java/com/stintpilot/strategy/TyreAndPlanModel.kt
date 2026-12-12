package com.stintpilot.strategy

import com.stintpilot.telemetry.GameKind
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Compound + race-length tyre wear model, fuel-corrected lap time & cliff detection,
 * and race plan / stint planner (Sections 10B, 10D.4, 10E).
 *
 * Pure Kotlin, zero Android imports.
 */
data class TyreCompoundKey(
    val gameKind: Int,
    val actualCompoundCode: Int,
    val visualCompoundCode: Int,
    val raceLengthLaps: Int
)

data class ModeSuggestion(
    val mode: StrategyMode,
    val level: ModeLevel,
    val reason: String,
    val isMeasured: Boolean
)

data class TyreModelSnapshot(
    val compoundName: String,
    val category: TyreCategory,
    val isWet: Boolean,
    val compoundFromGame: Boolean,
    val priorWearPerLapPct: Float,
    val cliffWearPct: Float,
    val deadWearPct: Float,
    val measuredWearPerLapPct: Float,
    val sampleCount: Int,
    val statusText: String,
    val liveCliffDetected: Boolean,
    val bestFuelCorrectedLapS: Float,
    val lastFuelCorrectedLapS: Float
)

/**
 * Per-tyre-set live wear calibration & fuel-corrected pace model (10B, 10E).
 * Resets cleanly at pit stops and whenever switching to/from wet compounds.
 */
class TyreSetModel {
    private val lapWearDeltas = ArrayList<Float>(16)
    private val fuelCorrectedLapTimes = ArrayList<Float>(16)
    private val understeerShares = ArrayList<Float>(16)

    var bestFuelCorrectedLapS: Float = Float.NaN
        private set
    var lastFuelCorrectedLapS: Float = Float.NaN
        private set
    var liveCliffDetected: Boolean = false
        private set
    private var driverFellOffMarker: Boolean = false

    fun resetForNewSet() {
        lapWearDeltas.clear()
        fuelCorrectedLapTimes.clear()
        understeerShares.clear()
        bestFuelCorrectedLapS = Float.NaN
        lastFuelCorrectedLapS = Float.NaN
        liveCliffDetected = false
        driverFellOffMarker = false
    }

    fun markDriverTyresFellOff() {
        driverFellOffMarker = true
        liveCliffDetected = true
    }

    fun recordCleanLap(
        wearDeltaPct: Float,
        rawLapTimeS: Float,
        lapStartFuelPct: Float,
        fuelTimeSlopeSPerPct: Float,
        understeerShare: Float,
        windowLaps: Int
    ) {
        val cap = windowLaps.coerceIn(3, 30)
        if (wearDeltaPct.isFinite() && wearDeltaPct > 0.01f && wearDeltaPct < 40f) {
            lapWearDeltas.add(wearDeltaPct)
            while (lapWearDeltas.size > cap) lapWearDeltas.removeAt(0)
        }
        if (rawLapTimeS.isFinite() && rawLapTimeS > 10f && rawLapTimeS < 600f) {
            val fuelBonus = if (lapStartFuelPct.isFinite()) lapStartFuelPct.coerceIn(0f, 100f) * fuelTimeSlopeSPerPct else 0f
            val corrected = (rawLapTimeS - fuelBonus).coerceAtLeast(1f)
            lastFuelCorrectedLapS = corrected
            fuelCorrectedLapTimes.add(corrected)
            while (fuelCorrectedLapTimes.size > cap) fuelCorrectedLapTimes.removeAt(0)

            val us = if (understeerShare.isFinite()) understeerShare.coerceIn(0f, 1f) else 0f
            understeerShares.add(us)
            while (understeerShares.size > cap) understeerShares.removeAt(0)

            if (!bestFuelCorrectedLapS.isFinite() || corrected < bestFuelCorrectedLapS) {
                // Only update best if we're in the first few laps or still improving
                bestFuelCorrectedLapS = corrected
            }

            // Live cliff detection (10B):
            // Fuel-corrected lap time loss >= 1.2s (or >= 1.8%) vs best, plus rising understeer or >= 2 slow laps
            if (fuelCorrectedLapTimes.size >= 3 && bestFuelCorrectedLapS.isFinite()) {
                val lossS = corrected - bestFuelCorrectedLapS
                val prevLossS = fuelCorrectedLapTimes[fuelCorrectedLapTimes.size - 2] - bestFuelCorrectedLapS
                val usRising = understeerShares.size >= 3 &&
                    understeerShares.last() > (understeerShares[0] + 0.06f)
                if ((lossS > 1.2f && prevLossS > 0.8f && (usRising || lossS > 1.8f)) || driverFellOffMarker) {
                    liveCliffDetected = true
                }
            }
        }
    }

    fun snapshot(
        gameKind: Int,
        actualCode: Int,
        visualCode: Int,
        formula: Int,
        manualCompoundName: String,
        profile: GameProfile,
        tunables: TunableSnapshot?
    ): TyreModelSnapshot {
        val cat = if (gameKind == GameKind.F1 && (visualCode > 0 || actualCode > 0)) {
            F1CompoundCatalog.categoryFor(visualCode, actualCode, formula)
        } else {
            when {
                manualCompoundName.contains("wet", ignoreCase = true) -> TyreCategory.WET
                manualCompoundName.contains("inter", ignoreCase = true) -> TyreCategory.INTERMEDIATE
                manualCompoundName.contains("soft", ignoreCase = true) -> TyreCategory.SOFT
                manualCompoundName.contains("med", ignoreCase = true) -> TyreCategory.MEDIUM
                manualCompoundName.contains("hard", ignoreCase = true) -> TyreCategory.HARD
                else -> TyreCategory.UNKNOWN
            }
        }
        val isWet = cat.isWet
        val compoundFromGame = gameKind == GameKind.F1 && (visualCode > 0 || actualCode > 0)
        val compoundName = when {
            compoundFromGame -> {
                val vis = F1CompoundCatalog.visualName(visualCode, formula)
                val act = F1CompoundCatalog.actualName(actualCode, formula)
                if (vis == act || actualCode <= 0) vis else "$vis ($act)"
            }
            manualCompoundName.isNotBlank() -> manualCompoundName
            else -> "Unknown"
        }

        val cliffPct = (tunables?.getFloat("tyres.f1_cliff_pct", profile.tireCliffWear * 100f)
            ?: (profile.tireCliffWear * 100f)).coerceIn(20f, 99f)
        val deadPct = (tunables?.getFloat("tyres.f1_dead_pct", profile.tireDeadWear * 100f)
            ?: (profile.tireDeadWear * 100f)).coerceIn(cliffPct, 100f)

        // Wet tyres never reuse dry-tyre priors (10B)
        val priorPct = if (isWet) {
            Float.NaN
        } else {
            when (cat) {
                TyreCategory.SOFT -> tunables?.getFloat("tyres.f1_soft_prior_pct", 5.0f) ?: 5.0f
                TyreCategory.MEDIUM -> tunables?.getFloat("tyres.f1_med_prior_pct", 3.2f) ?: 3.2f
                TyreCategory.HARD -> tunables?.getFloat("tyres.f1_hard_prior_pct", 2.2f) ?: 2.2f
                else -> Float.NaN
            }
        }

        val count = lapWearDeltas.size
        val measured = if (count > 0) {
            var s = 0f
            for (i in 0 until count) s += lapWearDeltas[i]
            s / count
        } else {
            Float.NaN
        }

        // Damped blend when few laps are available (10B, 10E)
        val effectiveWearPerLap = when {
            isWet && count == 0 -> Float.NaN
            count == 0 -> priorPct
            count < 3 && priorPct.isFinite() -> {
                val w = count / 3.0f
                w * measured + (1f - w) * priorPct
            }
            else -> measured
        }

        val status = when {
            isWet && count == 0 -> "unknown (wet)"
            count == 0 && priorPct.isFinite() -> "prior (unverified)"
            count == 0 -> "unmeasured"
            count == 1 -> "learning, 1 lap"
            count == 2 -> "learning, 2 laps"
            else -> "learned, $count laps"
        }

        return TyreModelSnapshot(
            compoundName = compoundName,
            category = cat,
            isWet = isWet,
            compoundFromGame = compoundFromGame,
            priorWearPerLapPct = priorPct,
            cliffWearPct = cliffPct,
            deadWearPct = deadPct,
            measuredWearPerLapPct = effectiveWearPerLap,
            sampleCount = count,
            statusText = status,
            liveCliffDetected = liveCliffDetected,
            bestFuelCorrectedLapS = bestFuelCorrectedLapS,
            lastFuelCorrectedLapS = lastFuelCorrectedLapS
        )
    }
}

/**
 * Editable race plan card (10B). Survives pit stops and app restarts via [RaceCheckpoint].
 */
data class RacePlan(
    val totalLaps: Int = 0,
    val totalLapsFromGame: Boolean = false,
    val trackId: Int = -1,
    val trackName: String = "",
    val trackNameFromGame: Boolean = false,
    val sessionTimeLeftS: Int = 0,
    val referenceLapTimeS: Float = 0f,
    val plannedStops: Int = 0,
    val plannedStopLaps: List<Int> = emptyList(),
    val plannedCompounds: List<String> = emptyList(),
    val manualPitLap: Int = 0,
    val targetStintLaps: Int = 0,
    val finishMarginLaps: Float = 0.3f,
    val fuelReservePct: Float = 3.0f,
    val stints: List<StintRecord> = emptyList()
) {
    fun nextStopLap(currentLap: Int): Int {
        if (manualPitLap > currentLap) return manualPitLap
        for (l in plannedStopLaps) {
            if (l > currentLap) return l
        }
        return -1
    }

    fun lapsRemainingFinish(currentLap: Int, lapProgress: Float): Float {
        if (totalLaps > 0) {
            val rem = (totalLaps - currentLap + 1) - lapProgress
            return max(0f, rem)
        }
        if (sessionTimeLeftS > 0 && referenceLapTimeS > 10f) {
            return max(0f, sessionTimeLeftS.toFloat() / referenceLapTimeS + (1f - lapProgress))
        }
        return Float.NaN
    }

    fun lapsRemainingStint(currentLap: Int, lapProgress: Float): Float {
        if (targetStintLaps > 0) {
            return max(0f, targetStintLaps.toFloat() - lapProgress)
        }
        val nextStop = nextStopLap(currentLap)
        if (nextStop > 0) {
            return max(0f, (nextStop - currentLap) + (1f - lapProgress))
        }
        return lapsRemainingFinish(currentLap, lapProgress)
    }
}

data class StintPlanResult(
    val lapsRemainingFinish: Float,
    val lapsRemainingStint: Float,
    val racePctComplete: Float,
    val fuelMarginFinishLaps: Float,
    val fuelToNextStopLaps: Float,
    val requiredWearPerLapPct: Float,
    val suggestion: ModeSuggestion?
)

object StintPlanner {
    fun evaluate(
        plan: RacePlan,
        currentLap: Int,
        lapProgress: Float,
        fuelPct: Float,
        fuelBurnPctPerLap: Float,
        tireWorstPct: Float,
        cliffWearPct: Float,
        measuredWearPerLapPct: Float,
        safetyCarStatus: Int,
        gameId: String,
        currentMode: StrategyMode,
        learner: ModeMultiplierLearner,
        suggestionsEnabled: Boolean
    ): StintPlanResult {
        val remFinish = plan.lapsRemainingFinish(currentLap, lapProgress)
        val remStint = plan.lapsRemainingStint(currentLap, lapProgress)
        val pctComplete = if (plan.totalLaps > 0) {
            (((currentLap - 1 + lapProgress) / plan.totalLaps.toFloat()) * 100f).coerceIn(0f, 100f)
        } else {
            Float.NaN
        }

        val usableFuel = max(0f, fuelPct - plan.fuelReservePct)
        val fuelLapsLeft = if (fuelBurnPctPerLap.isFinite() && fuelBurnPctPerLap > 0.05f) {
            usableFuel / fuelBurnPctPerLap
        } else {
            Float.NaN
        }

        val fuelMarginFinish = if (fuelLapsLeft.isFinite() && remFinish.isFinite()) {
            fuelLapsLeft - (remFinish + plan.finishMarginLaps)
        } else {
            Float.NaN
        }

        val nextStop = plan.nextStopLap(currentLap)
        val fuelToNextStop = if (fuelLapsLeft.isFinite() && nextStop > 0) {
            val lapsToStop = max(0f, (nextStop - currentLap) + (1f - lapProgress))
            fuelLapsLeft - lapsToStop
        } else {
            Float.NaN
        }

        val reqWearPerLap = if (remStint.isFinite() && remStint > 0.25f && tireWorstPct.isFinite()) {
            max(0f, (cliffWearPct - tireWorstPct) / remStint)
        } else {
            Float.NaN
        }

        var suggestion: ModeSuggestion? = null
        if (suggestionsEnabled) {
            // 1. Safety Car / VSC -> suggest Cruise (never switches automatically)
            if (safetyCarStatus > 0 && currentMode != StrategyMode.CRUISE) {
                suggestion = ModeSuggestion(
                    mode = StrategyMode.CRUISE,
                    level = ModeLevel.BASE,
                    reason = "Safety car active — switch to Cruise?",
                    isMeasured = learner.isFuelMeasured(gameId, StrategyMode.CRUISE, ModeLevel.BASE)
                )
            } else if (fuelMarginFinish.isFinite() && fuelMarginFinish < -0.05f &&
                currentMode != StrategyMode.FUEL_SAVE && currentMode != StrategyMode.TARGET
            ) {
                // 2. Fuel deficit -> find lowest Fuel Save level that closes it
                val deficitLaps = -fuelMarginFinish
                val needBurnRatio = if (fuelLapsLeft > 0f && remFinish.isFinite() && remFinish > 0f) {
                    fuelLapsLeft / (remFinish + plan.finishMarginLaps)
                } else 0.96f
                var pickedLevel = ModeLevel.PLUS
                var pickedMeasured = false
                for (lvl in ModeLevel.entries) {
                    val m = learner.fuelMultOrNaN(gameId, StrategyMode.FUEL_SAVE, lvl)
                    if (m.isFinite()) {
                        if (m <= needBurnRatio) {
                            pickedLevel = lvl
                            pickedMeasured = true
                            break
                        }
                    }
                }
                val suffix = if (pickedMeasured) "measured" else "not yet measured"
                suggestion = ModeSuggestion(
                    mode = StrategyMode.FUEL_SAVE,
                    level = pickedLevel,
                    reason = "Fuel short by %.1f laps — Fuel Save %s (%s)".format(deficitLaps, pickedLevel.symbol, suffix),
                    isMeasured = pickedMeasured
                )
            } else if (reqWearPerLap.isFinite() && measuredWearPerLapPct.isFinite() &&
                measuredWearPerLapPct > reqWearPerLap * 1.05f &&
                currentMode != StrategyMode.TIRE_SAVE && currentMode != StrategyMode.TARGET
            ) {
                // 3. Tyre wear deficit -> suggest Tire Save level
                val needRatio = reqWearPerLap / measuredWearPerLapPct
                var pickedLevel = ModeLevel.BASE
                var pickedMeasured = false
                for (lvl in ModeLevel.entries) {
                    val m = learner.wearMultOrNaN(gameId, StrategyMode.TIRE_SAVE, lvl)
                    if (m.isFinite()) {
                        if (m <= needRatio) {
                            pickedLevel = lvl
                            pickedMeasured = true
                            break
                        }
                    }
                }
                val suffix = if (pickedMeasured) "measured" else "not yet measured"
                val stopTarget = if (nextStop > 0) "lap $nextStop" else "finish"
                suggestion = ModeSuggestion(
                    mode = StrategyMode.TIRE_SAVE,
                    level = pickedLevel,
                    reason = "Set needs Tire Save %s to reach %s (%s)".format(pickedLevel.symbol, stopTarget, suffix),
                    isMeasured = pickedMeasured
                )
            }
        }

        return StintPlanResult(
            lapsRemainingFinish = remFinish,
            lapsRemainingStint = remStint,
            racePctComplete = pctComplete,
            fuelMarginFinishLaps = fuelMarginFinish,
            fuelToNextStopLaps = fuelToNextStop,
            requiredWearPerLapPct = reqWearPerLap,
            suggestion = suggestion
        )
    }
}

/**
 * Auto-level helper for [StrategyMode.TARGET] (10D.0):
 * Averages the last N clean laps and moves level by at most 1 step per lap inside [minLevel, maxLevel].
 */
class TargetModeController {
    private val recentFuelLaps = ArrayList<Float>(6)
    private val recentWearLaps = ArrayList<Float>(6)
    private var lastSteppedLap = -1

    fun reset() {
        recentFuelLaps.clear()
        recentWearLaps.clear()
        lastSteppedLap = -1
    }

    fun onCleanLap(
        lapNumber: Int,
        fuelUsedPct: Float,
        wearDeltaPct: Float,
        avgWindow: Int,
        currentLevel: ModeLevel,
        minLevel: ModeLevel,
        maxLevel: ModeLevel,
        frozen: Boolean,
        requiredFuelBurnPct: Float,
        requiredWearPerLapPct: Float
    ): ModeLevel {
        val win = avgWindow.coerceIn(1, 5)
        if (fuelUsedPct.isFinite() && fuelUsedPct > 0.05f) {
            recentFuelLaps.add(fuelUsedPct)
            while (recentFuelLaps.size > win) recentFuelLaps.removeAt(0)
        }
        if (wearDeltaPct.isFinite() && wearDeltaPct > 0.01f) {
            recentWearLaps.add(wearDeltaPct)
            while (recentWearLaps.size > win) recentWearLaps.removeAt(0)
        }
        if (frozen || lapNumber <= lastSteppedLap) return currentLevel
        if (recentFuelLaps.size < win && recentWearLaps.size < win) return currentLevel

        val avgFuel = if (recentFuelLaps.size >= win) recentFuelLaps.sum() / recentFuelLaps.size else Float.NaN
        val avgWear = if (recentWearLaps.size >= win) recentWearLaps.sum() / recentWearLaps.size else Float.NaN

        val needMoreFuelSave = avgFuel.isFinite() && requiredFuelBurnPct.isFinite() && avgFuel > requiredFuelBurnPct * 1.02f
        val needMoreTireSave = avgWear.isFinite() && requiredWearPerLapPct.isFinite() && avgWear > requiredWearPerLapPct * 1.04f
        val plentyFuel = !requiredFuelBurnPct.isFinite() || (avgFuel.isFinite() && avgFuel < requiredFuelBurnPct * 0.92f)
        val plentyTire = !requiredWearPerLapPct.isFinite() || (avgWear.isFinite() && avgWear < requiredWearPerLapPct * 0.90f)

        val delta = when {
            needMoreFuelSave || needMoreTireSave -> +1
            plentyFuel && plentyTire -> -1
            else -> 0
        }
        if (delta == 0) return currentLevel
        lastSteppedLap = lapNumber
        val nextOrd = (currentLevel.ordinal + delta).coerceIn(minLevel.ordinal, maxLevel.ordinal)
        return ModeLevel.entries[nextOrd]
    }
}
