package com.stintpilot.assist

import com.stintpilot.strategy.ModeLevel
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.strategy.TunableSnapshot
import com.stintpilot.telemetry.ForzaTelemetry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fuel-target lift-and-coast controller (Section 10D.1).
 *
 * Builds a per-track braking map by lap distance from the driver's own laps, ranks zones
 * by speed at brake onset (longest straights first), allocates lift distance to close the
 * fuel deficit within the mode level's pace budget, and ramps throttle off smoothly.
 *
 * Pure Kotlin, zero Android imports, zero heap allocation on the tick hot path.
 */
class FuelSaveController {
    companion object {
        const val MAX_ZONES = 24
        private const val ZONE_MERGE_DIST_M = 55f
        private const val MIN_BRAKE_SPEED_MPS = 22f
    }

    class BrakingZone {
        @JvmField var active: Boolean = false
        @JvmField var brakeDistM: Float = 0f
        @JvmField var brakeSpeedMps: Float = 0f
        @JvmField var liftDistM: Float = 0f
        @JvmField var enabled: Boolean = true
        @JvmField var hits: Int = 0
        @JvmField var coastDecelMps2: Float = 3.2f
    }

    val zones = Array(MAX_ZONES) { BrakingZone() }
    @JvmField var zoneCount: Int = 0

    // Pre-allocated rank indices for zero-alloc sorting
    private val rankedIdx = IntArray(MAX_ZONES)
    private var rankedCount = 0

    // Braking onset edge detector
    private var prevThrottleHigh = false
    private var wasBraking = false
    private var lastTrackId = -1

    // Smooth lift ramp state
    private var liftRampFactor = 1f // 1f = driver throttle untouched, 0f = lifted
    private var activeZoneIndex = -1

    // Published controller status
    @JvmField var liftActiveNow: Boolean = false
    @JvmField var currentThrottleScale: Float = 1f
    @JvmField var deficitPctPerLap: Float = 0f
    @JvmField var achievableSavingPctPerLap: Float = 0f
    @JvmField var predictedTimeCostSPerLap: Float = 0f
    @JvmField var cannotCloseBudget: Boolean = false
    @Volatile var statusText: String = "Learning braking map"

    fun reset() {
        for (i in 0 until MAX_ZONES) {
            val z = zones[i]
            z.active = false
            z.brakeDistM = 0f
            z.brakeSpeedMps = 0f
            z.liftDistM = 0f
            z.enabled = true
            z.hits = 0
            z.coastDecelMps2 = 3.2f
        }
        zoneCount = 0
        rankedCount = 0
        prevThrottleHigh = false
        wasBraking = false
        liftRampFactor = 1f
        activeZoneIndex = -1
        liftActiveNow = false
        currentThrottleScale = 1f
        deficitPctPerLap = 0f
        achievableSavingPctPerLap = 0f
        predictedTimeCostSPerLap = 0f
        cannotCloseBudget = false
        statusText = "Learning braking map"
    }

    fun setZoneEnabled(index: Int, enabled: Boolean) {
        if (index in 0 until zoneCount) {
            zones[index].enabled = enabled
        }
    }

    /**
     * Called on new telemetry packet (off hot send path) to update the track braking map
     * and recompute lift distances from the current fuel deficit & pace budget.
     */
    fun onTelemetry(
        t: ForzaTelemetry,
        mode: StrategyMode,
        level: ModeLevel,
        fuelPct: Float,
        recentBurnPctPerLap: Float,
        lapsRemainingFinish: Float,
        referenceLapS: Float,
        isWet: Boolean,
        tunables: TunableSnapshot?
    ) {
        if (t.trackOrdinal >= 0 && lastTrackId >= 0 && t.trackOrdinal != lastTrackId) {
            reset()
        }
        if (t.trackOrdinal >= 0) lastTrackId = t.trackOrdinal

        val dist = t.lapDistanceM
        val thr = t.accel / 255f
        val brk = t.brake / 255f

        if (thr > 0.70f && brk < 0.05f && t.speed > MIN_BRAKE_SPEED_MPS) {
            prevThrottleHigh = true
        }
        val brakingNow = brk > 0.22f
        if (brakingNow && !wasBraking && prevThrottleHigh && dist > 30f && t.speed > MIN_BRAKE_SPEED_MPS) {
            recordBrakeOnset(dist, t.speed)
            prevThrottleHigh = false
        }
        wasBraking = brakingNow

        recomputePlan(
            mode = mode,
            level = level,
            fuelPct = fuelPct,
            recentBurnPctPerLap = recentBurnPctPerLap,
            lapsRemainingFinish = lapsRemainingFinish,
            referenceLapS = if (referenceLapS > 20f) referenceLapS else 75f,
            isWet = isWet,
            tunables = tunables
        )
    }

    private fun recordBrakeOnset(distM: Float, speedMps: Float) {
        var bestIdx = -1
        var bestDiff = ZONE_MERGE_DIST_M
        for (i in 0 until zoneCount) {
            val d = abs(zones[i].brakeDistM - distM)
            if (d < bestDiff) {
                bestDiff = d
                bestIdx = i
            }
        }
        if (bestIdx >= 0) {
            val z = zones[bestIdx]
            z.hits++
            val alpha = 1f / min(z.hits, 6).toFloat()
            z.brakeDistM += alpha * (distM - z.brakeDistM)
            z.brakeSpeedMps += alpha * (speedMps - z.brakeSpeedMps)
        } else if (zoneCount < MAX_ZONES) {
            val z = zones[zoneCount]
            z.active = true
            z.brakeDistM = distM
            z.brakeSpeedMps = speedMps
            z.liftDistM = 0f
            z.enabled = true
            z.hits = 1
            zoneCount++
        }
        rebuildRankOrder()
    }

    private fun rebuildRankOrder() {
        rankedCount = zoneCount
        for (i in 0 until rankedCount) rankedIdx[i] = i
        // Simple insertion sort (N <= 24, zero-alloc)
        for (i in 1 until rankedCount) {
            val key = rankedIdx[i]
            val keySpd = zones[key].brakeSpeedMps
            var j = i - 1
            while (j >= 0 && zones[rankedIdx[j]].brakeSpeedMps < keySpd) {
                rankedIdx[j + 1] = rankedIdx[j]
                j--
            }
            rankedIdx[j + 1] = key
        }
    }

    private fun recomputePlan(
        mode: StrategyMode,
        level: ModeLevel,
        fuelPct: Float,
        recentBurnPctPerLap: Float,
        lapsRemainingFinish: Float,
        referenceLapS: Float,
        isWet: Boolean,
        tunables: TunableSnapshot?
    ) {
        for (i in 0 until zoneCount) zones[i].liftDistM = 0f

        val effectiveFuelMode = when (mode) {
            StrategyMode.FUEL_SAVE -> true
            StrategyMode.CRUISE -> true
            StrategyMode.BALANCED -> true
            else -> false
        }
        if (!effectiveFuelMode || isWet) {
            deficitPctPerLap = 0f
            achievableSavingPctPerLap = 0f
            predictedTimeCostSPerLap = 0f
            cannotCloseBudget = false
            statusText = if (isWet) "Lift off (wet)" else "Inactive"
            return
        }

        val manualLiftM = tunables?.getFloat("fuel.lift_manual_m", 0f) ?: 0f
        val minLiftM = tunables?.getFloat("fuel.lift_min_m", 15f) ?: 15f
        val maxLiftM = tunables?.getFloat("fuel.lift_max_m", 140f) ?: 140f
        if (manualLiftM > 0f) {
            val clamped = manualLiftM.coerceIn(minLiftM, maxLiftM)
            for (i in 0 until zoneCount) {
                if (zones[i].enabled && zones[i].hits >= 1) zones[i].liftDistM = clamped
            }
            statusText = "Manual fixed lift %.0fm".format(clamped)
            return
        }

        if (zoneCount == 0) {
            statusText = "Learning braking map"
            return
        }

        val lvlKey = when (mode) {
            StrategyMode.BALANCED -> when (level) {
                ModeLevel.MINUS, ModeLevel.BASE -> "minus"
                ModeLevel.PLUS -> "base"
                ModeLevel.PLUS2 -> "plus"
                ModeLevel.PLUS3 -> "plus2"
            }
            StrategyMode.CRUISE -> "plus3"
            else -> when (level) {
                ModeLevel.MINUS -> "minus"
                ModeLevel.BASE -> "base"
                ModeLevel.PLUS -> "plus"
                ModeLevel.PLUS2 -> "plus2"
                ModeLevel.PLUS3 -> "plus3"
            }
        }

        val targetSavingPct = tunables?.getFloat("mode.fuel_save.$lvlKey.saving_pct", 4f) ?: 4f
        val budgetOverrideS = tunables?.getFloat("fuel.pace_budget_override_s", 0f) ?: 0f
        val budgetPct = if (mode == StrategyMode.CRUISE) {
            val cKey = when (level) {
                ModeLevel.MINUS -> "minus"
                ModeLevel.PLUS -> "plus"
                else -> "base"
            }
            tunables?.getFloat("mode.cruise.$cKey.pace_budget_pct", 5f) ?: 5f
        } else {
            tunables?.getFloat("mode.fuel_save.$lvlKey.pace_budget_pct", 0.15f) ?: 0.15f
        }
        val maxTimeCostS = if (budgetOverrideS > 0f) budgetOverrideS else (referenceLapS * budgetPct / 100f)

        val reservePct = tunables?.getFloat("fuel.reserve_f1_pct", 3.0f) ?: 3.0f
        val finishMargin = tunables?.getFloat("fuel.finish_margin_laps", 0.3f) ?: 0.3f
        val targetBurnSavingPct = if (recentBurnPctPerLap.isFinite() && recentBurnPctPerLap > 0.05f &&
            lapsRemainingFinish.isFinite() && lapsRemainingFinish > 0.2f
        ) {
            val reqBurn = max(0f, (fuelPct - reservePct) / (lapsRemainingFinish + finishMargin))
            val rawDeficit = max(0f, recentBurnPctPerLap - reqBurn)
            max(rawDeficit, recentBurnPctPerLap * targetSavingPct / 100f)
        } else {
            1.3f * targetSavingPct / 100f
        }
        deficitPctPerLap = targetBurnSavingPct

        // Allocate lift distance to highest-speed zones first within pace budget
        var savedPct = 0f
        var timeCostS = 0f
        val burnRatePerSec = if (recentBurnPctPerLap.isFinite() && recentBurnPctPerLap > 0.1f) {
            (recentBurnPctPerLap / referenceLapS) * 1.13f
        } else 0.021f

        for (r in 0 until rankedCount) {
            if (savedPct >= targetBurnSavingPct || timeCostS >= maxTimeCostS) break
            val z = zones[rankedIdx[r]]
            if (!z.enabled || z.hits < 1 || z.brakeSpeedMps < MIN_BRAKE_SPEED_MPS) continue

            // Approx time cost for coasting distance d at speed v: 0.5 * a_coast * (d/v)^2
            val spd = z.brakeSpeedMps.coerceAtLeast(25f)
            val remSaveNeeded = targetBurnSavingPct - savedPct
            val neededSec = remSaveNeeded / burnRatePerSec
            val neededDist = (neededSec * spd).coerceIn(minLiftM, maxLiftM)

            // Cap distance by remaining pace budget
            val remBudget = max(0.005f, maxTimeCostS - timeCostS)
            val maxSecForBudget = kotlin.math.sqrt(2f * remBudget / z.coastDecelMps2)
            val budgetDist = (maxSecForBudget * spd).coerceAtMost(maxLiftM)
            val chosenDist = min(neededDist, budgetDist)
            if (chosenDist >= minLiftM) {
                z.liftDistM = chosenDist
                val tLift = chosenDist / spd
                savedPct += tLift * burnRatePerSec
                timeCostS += 0.5f * z.coastDecelMps2 * tLift * tLift
            }
        }

        achievableSavingPctPerLap = savedPct
        predictedTimeCostSPerLap = timeCostS
        cannotCloseBudget = savedPct < targetBurnSavingPct * 0.85f
        statusText = if (cannotCloseBudget) {
            "Need %.2f%%/lap, budget allows %.2f%% (cost %.2fs)".format(targetBurnSavingPct, savedPct, timeCostS)
        } else {
            "Lift active: ~%.2f%%/lap saved (cost %.2fs)".format(savedPct, timeCostS)
        }
    }

    /**
     * Zero-allocation tick called on `drift-input`. Returns throttle multiplier [0..1].
     */
    fun tick(
        rawThrottle: Float,
        rawBrake: Float,
        rawSteer: Float,
        dtSec: Float,
        t: ForzaTelemetry?,
        mode: StrategyMode,
        isWet: Boolean,
        tunables: TunableSnapshot?
    ): Float {
        val enabled = tunables?.getBool("fuel.lift_enabled", true) ?: true
        val legacyCap = tunables?.getBool("fuel.legacy_cap_debug", false) ?: false
        val modeUsesLift = mode == StrategyMode.FUEL_SAVE || mode == StrategyMode.CRUISE || mode == StrategyMode.BALANCED

        if (!enabled || legacyCap || !modeUsesLift || t == null || t.raceOn == 0 || isWet) {
            liftRampFactor = 1f
            liftActiveNow = false
            activeZoneIndex = -1
            currentThrottleScale = 1f
            return 1f
        }

        val defendGap = tunables?.getFloat("fuel.defend_gap_s", 1.2f) ?: 1.2f
        val defending = t.deltaBehindS > 0.01f && t.deltaBehindS < defendGap
        val turningHard = abs(rawSteer) > 0.25f
        val inPits = t.pitStatus != 0
        val safetyCarBlock = t.safetyCarStatus > 0 && mode != StrategyMode.CRUISE

        if (rawBrake > 0.05f || rawThrottle < 0.12f || defending || turningHard || inPits || safetyCarBlock) {
            liftRampFactor = 1f
            liftActiveNow = false
            activeZoneIndex = -1
            currentThrottleScale = 1f
            return 1f
        }

        val dist = t.lapDistanceM
        var hitZone = -1
        for (i in 0 until zoneCount) {
            val z = zones[i]
            if (z.active && z.enabled && z.liftDistM > 1f) {
                val startM = z.brakeDistM - z.liftDistM
                if (dist >= startM && dist <= z.brakeDistM) {
                    hitZone = i
                    break
                }
            }
        }

        if (hitZone >= 0) {
            activeZoneIndex = hitZone
            liftActiveNow = true
            val rampMs = (tunables?.getInt("fuel.lift_ramp_ms", 80) ?: 80).coerceAtLeast(1)
            val rampRate = 1000f / rampMs.toFloat()
            liftRampFactor = max(0f, liftRampFactor - rampRate * dtSec)
        } else {
            activeZoneIndex = -1
            liftActiveNow = false
            liftRampFactor = min(1f, liftRampFactor + 18f * dtSec)
        }

        currentThrottleScale = liftRampFactor
        return liftRampFactor
    }
}
