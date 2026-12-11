package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Mode-driven pedal shaping parameters (Section 4, made mutable in Section 7C for zero-alloc reuse).
 */
data class PedalShaping(
    var brakePeakMult: Float = 1.0f,
    var throttleRampPerSec: Float = 0.0f,
    var throttlePeakMult: Float = 1.0f
) {
    companion object {
        val PUSH = PedalShaping(1.00f, 0.0f, 1.00f)
        val TIRE_SAVE = PedalShaping(0.92f, 3.5f, 0.96f)
        val FUEL_SAVE = PedalShaping(0.95f, 2.8f, 0.88f)
    }
}

/**
 * Surgical, telemetry-driven brake and throttle assist (Sections 3, 4, 7A, 7E, 7F).
 *
 * Pure Kotlin, zero Android imports, zero allocation per tick.
 */
class PedalEngine {
    @JvmField var brakeOut: Float = 0f
    @JvmField var throttleOut: Float = 0f
    @JvmField var brakeTrimmed: Boolean = false
    @JvmField var throttleTrimmed: Boolean = false
    @JvmField var spinDetected: Boolean = false
    @JvmField var understeerDetected: Boolean = false
    @JvmField var trailBraking: Boolean = false
    @JvmField var confirmedLock: Boolean = false
    @JvmField var currentBrakeCap: Float = 1f
    @JvmField var brakeCeilingUpdated: Boolean = false
    @JvmField var activeCategory: CarCategory = CarCategory.GT

    val gripEnvelope = GripEnvelope()
    private val defaultBrakeCeiling = BrakeCeiling()

    private var brakeCap = 1f
    private var throttleCap = 1f
    private var shapedThrottle = 0f

    private var hasPrevBeta = false
    private var prevBeta = 0f
    private var betaDot = 0f
    private var lastPktSeq = -1L
    private var prevBetaTsMs = 0

    private var lockStreak = 0
    private var lastLockSeq = -1L
    private var wasConfirmedLock = false
    private var lockStartSpeed = 0f
    private var lockStartNs = 0L

    fun reset() {
        brakeOut = 0f
        throttleOut = 0f
        brakeTrimmed = false
        throttleTrimmed = false
        spinDetected = false
        understeerDetected = false
        trailBraking = false
        confirmedLock = false
        currentBrakeCap = 1f
        brakeCeilingUpdated = false
        brakeCap = 1f
        throttleCap = 1f
        shapedThrottle = 0f
        hasPrevBeta = false
        prevBeta = 0f
        betaDot = 0f
        lastPktSeq = -1L
        prevBetaTsMs = 0
        lockStreak = 0
        lastLockSeq = -1L
        wasConfirmedLock = false
        lockStartSpeed = 0f
        lockStartNs = 0L
        gripEnvelope.reset()
    }

    /**
     * Maps `brakeAssistScale` (0..1.5) onto the learned brake ceiling:
     * 0 = off (1.0), 1.0 = at the learned cap, 1.5 = 0.04 under the learned cap.
     */
    private fun scaleBrakeCeiling(rawCap: Float, brakeScale: Float): Float {
        val s = brakeScale.coerceIn(0f, 1.5f)
        if (s <= 0f || rawCap >= 1f) return 1f
        return if (s <= 1f) {
            (1f - (1f - rawCap) * s).coerceIn(0.25f, 1f)
        } else {
            (rawCap - (s - 1f) * 0.08f).coerceIn(0.25f, 1f)
        }
    }

    fun tick(
        rawBrake: Float,
        rawThrottle: Float,
        rawSteer: Float,
        dtSec: Float,
        t: ForzaTelemetry?,
        telemetryFresh: Boolean,
        enabled: Boolean,
        strength: Float = 1f,
        shaping: PedalShaping = PedalShaping.PUSH,
        brakeScale: Float = 1f,
        throttleScale: Float = 1f,
        category: CarCategory = CarCategory.AUTO,
        dataAgeOk: Boolean = true,
        latencyMs: Int = -1,
        nowNs: Long = 0L,
        latencyEstimator: LatencyEstimator? = null,
        brakeCeiling: BrakeCeiling? = defaultBrakeCeiling,
        queueGrowthMs: Int = 0
    ) {
        val inBrake = rawBrake.coerceIn(0f, 1f)
        val inThrottle = rawThrottle.coerceIn(0f, 1f)
        val dt = dtSec.coerceIn(0.001f, 0.1f)
        brakeCeilingUpdated = false

        val effLateMs = max(latencyMs, queueGrowthMs)
        if (!enabled || !telemetryFresh || t == null || t.raceOn == 0 ||
            (!dataAgeOk && (effLateMs < 0 || effLateMs > 400))
        ) {
            brakeOut = inBrake
            throttleOut = inThrottle
            brakeTrimmed = false
            throttleTrimmed = false
            spinDetected = false
            understeerDetected = false
            trailBraking = false
            confirmedLock = false
            currentBrakeCap = 1f
            brakeCap = 1f
            throttleCap = 1f
            shapedThrottle = inThrottle
            hasPrevBeta = false
            betaDot = 0f
            lockStreak = 0
            wasConfirmedLock = false
            lockStartSpeed = 0f
            lockStartNs = 0L
            return
        }

        val effCat = CarCategory.resolve(category, t.game)
        activeCategory = effCat
        val speed = t.speed
        val steerNorm = if (abs(rawSteer) > 0.05f) rawSteer else (t.steer / 127f)
        val absSteer = abs(steerNorm).coerceIn(0f, 1f)

        val aeroFactor = if (effCat == CarCategory.FORMULA || effCat == CarCategory.PROTOTYPE) {
            ((speed - 25f) / 45f).coerceIn(0f, 1f)
        } else 0f

        // ---- 1. Body slip angle & spin detection ----
        if (speed > 5f && t.vz > 1f) {
            val beta = atan2(t.vx, t.vz)
            if (t.seq != lastPktSeq) {
                val tsDeltaMs = t.timestampMs - prevBetaTsMs
                val pktDt = if (hasPrevBeta && tsDeltaMs in 4..150) tsDeltaMs / 1000f else max(dt, 0.016f)
                if (hasPrevBeta) {
                    val rawDot = (beta - prevBeta) / pktDt
                    betaDot += 0.35f * (rawDot - betaDot)
                }
                prevBeta = beta
                prevBetaTsMs = t.timestampMs
                hasPrevBeta = true
                lastPktSeq = t.seq
            }
            val spinBetaMin = when (effCat) {
                CarCategory.FORMULA -> 0.22f
                CarCategory.PROTOTYPE -> 0.20f
                CarCategory.RALLY -> 0.34f
                CarCategory.ROAD -> 0.16f
                else -> 0.18f
            }
            val spinYawMin = when (effCat) {
                CarCategory.FORMULA -> 0.52f
                CarCategory.PROTOTYPE -> 0.50f
                CarCategory.RALLY -> 0.72f
                else -> 0.45f
            }
            val yawActive = if (t.angVelY != 0f) abs(t.angVelY) > spinYawMin else abs(betaDot) > 0.35f
            spinDetected = abs(beta) > spinBetaMin && (beta * betaDot > 0f) && yawActive
        } else {
            hasPrevBeta = false
            betaDot = 0f
            spinDetected = false
        }

        val s = strength.coerceIn(0f, 1f)
        val bScale = brakeScale.coerceIn(0f, 1.5f)
        val tScale = throttleScale.coerceIn(0f, 1.5f)
        val learnedCap = scaleBrakeCeiling(brakeCeiling?.cap(t.game, effCat, speed) ?: 1f, bScale)

        // ---- Degraded mode when dataAgeOk == false && effLateMs in 0..400 ----
        if (!dataAgeOk) {
            brakeCap = 1f
            lockStreak = 0
            confirmedLock = false
            wasConfirmedLock = false
            lockStartSpeed = 0f
            lockStartNs = 0L
            understeerDetected = false
            trailBraking = false
            currentBrakeCap = learnedCap

            val assistedBrake = min(inBrake, learnedCap) * shaping.brakePeakMult.coerceIn(0.5f, 1.0f)
            brakeOut = (inBrake + s * (assistedBrake - inBrake)).coerceIn(0f, 1f)
            brakeTrimmed = brakeOut < inBrake - 0.02f

            var targetThrottleCap = 1f
            if (inThrottle > 0.05f && speed > 3f && spinDetected) {
                val severity = ((abs(prevBeta) - 0.18f) * 1.8f + abs(betaDot) * 0.35f).coerceIn(0.2f, 0.85f)
                targetThrottleCap = (1f - severity).coerceIn(0.60f, 0.90f)
            }
            val tRate = if (targetThrottleCap < throttleCap) 24f else 12f
            throttleCap += (targetThrottleCap - throttleCap) * min(1f, tRate * dt)
            val effThrottleCap = (1f - (1f - throttleCap) * tScale).coerceIn(0.60f, 1f)
            val peakScaledThrottle = min(inThrottle, effThrottleCap) * shaping.throttlePeakMult.coerceIn(0.5f, 1.0f)
            val ramp = shaping.throttleRampPerSec
            shapedThrottle = if (ramp > 0f && peakScaledThrottle > shapedThrottle) {
                min(peakScaledThrottle, shapedThrottle + ramp * dt)
            } else {
                peakScaledThrottle
            }
            throttleOut = (inThrottle + s * (shapedThrottle - inThrottle)).coerceIn(0f, 1f)
            throttleTrimmed = throttleOut < inThrottle - 0.02f
            return
        }

        // ---- Update GripEnvelope on fresh data (Section 7F) ----
        gripEnvelope.update(speed, abs(t.accX), dt, dataAgeOk = true, spinDetected = spinDetected)

        // ---- 2. Trail-braking & understeer detection ----
        val frontSlipAng = max(abs(t.slipFL), abs(t.slipFR))
        val rearSlipAng = max(abs(t.slipRL), abs(t.slipRR))
        val latEnv = gripEnvelope.envelope(speed)
        val latDemand = if (gripEnvelope.isLearned(speed)) (abs(t.accX) / latEnv).coerceIn(0f, 1.5f) else 0f
        val frontCombinedRaw = max(t.combinedFL, t.combinedFR)
        val rearCombinedRaw = max(t.combinedRL, t.combinedRR)
        val frontCombined = if (frontCombinedRaw > 0f) frontCombinedRaw else {
            val fLong = max(abs(t.ratioFL), abs(t.ratioFR))
            val fLat = max(frontSlipAng * 3.5f, latDemand)
            hypot(fLong, fLat)
        }
        val rearCombined = if (rearCombinedRaw > 0f) rearCombinedRaw else {
            val rLong = max(abs(t.ratioRL), abs(t.ratioRR))
            val rLat = max(rearSlipAng * 3.5f, latDemand)
            hypot(rLong, rLat)
        }

        val isTrailBraking = inBrake > 0.05f && (absSteer > 0.15f || abs(t.accX) > 3.5f || frontSlipAng > 0.18f)
        trailBraking = isTrailBraking

        val understeerSlipDiff = if (effCat == CarCategory.TOURING || effCat == CarCategory.ROAD) 0.08f else 0.10f
        val isUndersteer = speed > 8f && absSteer > 0.18f &&
            (frontCombined > 1.08f || frontSlipAng > 0.16f) && (frontSlipAng > rearSlipAng + understeerSlipDiff)
        understeerDetected = isUndersteer

        // ---- 3. Debounced lock detection, BrakeCeiling learning & reactive safety net (Section 7E) ----
        var targetBrakeCap = 1f
        val lockThresh = when (effCat) {
            CarCategory.FORMULA -> if (isTrailBraking) -0.11f else (-0.13f - 0.04f * aeroFactor)
            CarCategory.PROTOTYPE -> if (isTrailBraking) -0.11f else (-0.15f - 0.03f * aeroFactor)
            CarCategory.GT -> if (isTrailBraking) -0.09f else -0.13f
            CarCategory.TOURING -> if (isTrailBraking) -0.10f else -0.14f
            CarCategory.ROAD -> if (isTrailBraking) -0.08f else -0.12f
            CarCategory.RALLY -> if (isTrailBraking) -0.18f else -0.24f
            CarCategory.AUTO -> if (isTrailBraking) -0.11f else -0.16f
        }
        val minRatio = min(min(t.ratioFL, t.ratioFR), min(t.ratioRL, t.ratioRR))
        val minWheelSpd = min(
            min(abs(t.wheelSpeedFL), abs(t.wheelSpeedFR)),
            min(abs(t.wheelSpeedRL), abs(t.wheelSpeedRR))
        )
        val hasWheels = t.wheelSpeedFL != 0f || t.wheelSpeedFR != 0f || t.wheelSpeedRL != 0f || t.wheelSpeedRR != 0f
        val wheelLockSignal = speed > 10f && ((hasWheels && minWheelSpd < 0.7f * speed) || minRatio < lockThresh)

        if (t.seq != lastLockSeq || t.seq == 0L) {
            lastLockSeq = t.seq
            if (inBrake > 0.05f && wheelLockSignal) {
                if (lockStreak == 0) {
                    lockStartSpeed = speed
                    lockStartNs = nowNs
                }
                if (lockStreak < 10) lockStreak++
            } else {
                lockStreak = 0
                lockStartSpeed = 0f
                lockStartNs = 0L
            }
        }
        confirmedLock = lockStreak >= 3

        if (confirmedLock && !wasConfirmedLock && brakeCeiling != null && latencyMs >= 0) {
            val refNs = if (lockStartNs > 0L) lockStartNs else nowNs
            val targetNs = if (refNs > 0L) refNs - latencyMs * 1_000_000L else 0L
            val brakeAtLockStart = latencyEstimator?.sentBrakeAt(targetNs, inBrake) ?: inBrake
            val learnSpeed = if (lockStartSpeed > 0f) lockStartSpeed else speed
            if (brakeCeiling.onConfirmedLock(t.game, effCat, learnSpeed, brakeAtLockStart)) {
                brakeCeilingUpdated = true
            }
        } else if (inBrake > 0.05f && speed > 10f && !confirmedLock && brakeCeiling != null && latencyMs >= 0) {
            if (brakeCeiling.onCleanBraking(t.game, effCat, speed, inBrake, dt)) {
                brakeCeilingUpdated = true
            }
        }
        wasConfirmedLock = confirmedLock

        if (inBrake > 0.05f && speed > 5f) {
            val deepLock = speed > 10f && ((minWheelSpd < 2.0f && hasWheels) || minRatio < -0.50f)
            if (confirmedLock && deepLock) {
                targetBrakeCap = min(targetBrakeCap, if (effCat == CarCategory.RALLY) 0.55f else 0.30f)
            } else if (confirmedLock && minRatio < lockThresh) {
                val excess = (lockThresh - minRatio).coerceIn(0f, 0.6f)
                val gain = when (effCat) {
                    CarCategory.FORMULA, CarCategory.PROTOTYPE -> 2.4f
                    CarCategory.RALLY -> 1.5f
                    else -> 1.8f
                }
                targetBrakeCap = min(targetBrakeCap, (1f - excess * gain).coerceIn(0.30f, 0.96f))
            }

            if (isTrailBraking && effCat != CarCategory.RALLY) {
                if (frontCombined > 1.08f) {
                    val scrub = (frontCombined - 1.08f).coerceIn(0f, 0.5f)
                    targetBrakeCap = min(targetBrakeCap, (1f - scrub * 0.55f).coerceIn(0.62f, 0.95f))
                } else if (absSteer > 0.35f && frontCombined > 0.92f) {
                    val steerLoad = ((absSteer - 0.35f) * 0.35f).coerceIn(0f, 0.22f)
                    targetBrakeCap = min(targetBrakeCap, (1f - steerLoad).coerceIn(0.75f, 0.96f))
                }
            }
            if (spinDetected) {
                targetBrakeCap = min(targetBrakeCap, 0.72f)
            }
            if (isUndersteer) {
                targetBrakeCap = min(targetBrakeCap, 0.85f)
            }
        }
        val brakeAttack = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 48f
            CarCategory.ROAD -> 24f
            else -> 32f
        }
        val brakeRelease = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 12f
            CarCategory.ROAD -> 6f
            CarCategory.RALLY -> 10f
            else -> 8f
        }
        val brakeRate = if (targetBrakeCap < brakeCap) brakeAttack else brakeRelease
        brakeCap += (targetBrakeCap - brakeCap) * min(1f, brakeRate * dt)

        // ---- 4. Throttle traction control, spin management & friction-circle unwind (Section 7F) ----
        var targetThrottleCap = 1f
        val isStraight = absSteer < 0.15f && abs(t.accX) < 5.0f && !spinDetected
        if (inThrottle > 0.05f && speed > 3f) {
            val drivenSlip = if (effCat == CarCategory.TOURING) {
                max(max(t.ratioFL, t.ratioFR), max(t.ratioRL, t.ratioRR))
            } else {
                max(t.ratioRL, t.ratioRR)
            }
            val straightMargin = if (isStraight && (t.gear >= 4 || speed > 45f)) 0.06f else 0f
            val tcThresh = when (effCat) {
                CarCategory.FORMULA -> 0.16f + 0.06f * aeroFactor + straightMargin
                CarCategory.PROTOTYPE -> 0.15f + 0.06f * aeroFactor + straightMargin
                CarCategory.GT -> 0.13f + straightMargin
                CarCategory.TOURING -> 0.12f + straightMargin
                CarCategory.ROAD -> 0.10f + straightMargin
                CarCategory.RALLY -> 0.28f + straightMargin
                CarCategory.AUTO -> 0.12f + straightMargin
            }
            if (drivenSlip > tcThresh) {
                val excess = (drivenSlip - tcThresh).coerceIn(0f, 0.6f)
                val gain = if (effCat == CarCategory.RALLY) 0.9f else 1.3f
                targetThrottleCap = min(targetThrottleCap, (1f - excess * gain).coerceIn(0.35f, 0.96f))
            }
            val combThresh = if (rearCombinedRaw > 0f) 1.05f else 1.08f
            if (rearCombined > combThresh && effCat != CarCategory.RALLY && (!isStraight || rearCombinedRaw > 0f)) {
                val excess = (rearCombined - combThresh).coerceIn(0f, 0.6f)
                targetThrottleCap = min(targetThrottleCap, (1f - excess * 0.7f).coerceIn(0.45f, 0.96f))
            }
            if (effCat != CarCategory.RALLY && speed > 6f && absSteer > 0.38f &&
                (frontCombined > 1.08f || rearCombined > 1.08f || frontSlipAng > 0.14f)
            ) {
                val steerDemand = ((absSteer - 0.38f) * 0.45f).coerceIn(0f, 0.28f)
                targetThrottleCap = min(targetThrottleCap, (1f - steerDemand).coerceIn(0.72f, 0.95f))
            }
            if (spinDetected) {
                val severity = ((abs(prevBeta) - 0.18f) * 1.8f + abs(betaDot) * 0.35f).coerceIn(0.2f, 0.85f)
                val floor = if (effCat == CarCategory.RALLY) 0.35f else 0.15f
                targetThrottleCap = min(targetThrottleCap, (1f - severity).coerceIn(floor, 0.60f))
            }
            if (isUndersteer) {
                val scrub = (frontCombined - 1.00f).coerceIn(0.05f, 0.45f)
                val uGain = if (effCat == CarCategory.TOURING) 0.65f else 0.45f
                val uFloor = if (effCat == CarCategory.TOURING) 0.68f else 0.75f
                targetThrottleCap = min(targetThrottleCap, (1f - scrub * uGain).coerceIn(uFloor, 0.92f))
            }
        }
        val throttleAttack = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 28f
            CarCategory.ROAD -> 18f
            else -> 24f
        }
        val throttleRelease = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> if (isStraight) 18f else 12f
            CarCategory.ROAD -> 5.5f
            CarCategory.RALLY -> 9f
            else -> if (isStraight) 14f else 8f
        }
        val throttleRate = if (targetThrottleCap < throttleCap) throttleAttack else throttleRelease
        throttleCap += (targetThrottleCap - throttleCap) * min(1f, throttleRate * dt)

        // ---- 5. Blend with strength & apply mode shaping ----
        val reactiveBrakeCap = (1f - (1f - brakeCap) * bScale).coerceIn(0.25f, 1f)
        val effBrakeCap = min(learnedCap, reactiveBrakeCap)
        currentBrakeCap = effBrakeCap
        val effThrottleCap = (1f - (1f - throttleCap) * tScale).coerceIn(0.20f, 1f)

        val assistedBrake = min(inBrake, effBrakeCap) * shaping.brakePeakMult.coerceIn(0.5f, 1.0f)
        val blendedBrake = inBrake + s * (assistedBrake - inBrake)
        brakeOut = blendedBrake.coerceIn(0f, 1f)
        brakeTrimmed = brakeOut < inBrake - 0.02f

        val peakScaledThrottle = min(inThrottle, effThrottleCap) * shaping.throttlePeakMult.coerceIn(0.5f, 1.0f)
        val ramp = shaping.throttleRampPerSec
        shapedThrottle = if (ramp > 0f && peakScaledThrottle > shapedThrottle) {
            min(peakScaledThrottle, shapedThrottle + ramp * dt)
        } else {
            peakScaledThrottle
        }
        val blendedThrottle = inThrottle + s * (shapedThrottle - inThrottle)
        throttleOut = blendedThrottle.coerceIn(0f, 1f)
        throttleTrimmed = throttleOut < inThrottle - 0.02f
    }
}
