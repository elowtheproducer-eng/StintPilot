package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Mode-driven pedal shaping parameters (Sections 4, 7C, 10D.0, 10D.2, 10D.3).
 * Mutable for zero-alloc reuse and smooth level-change blending on `drift-input`.
 */
data class PedalShaping(
    var brakePeakMult: Float = 1.0f,
    var throttleRampPerSec: Float = 0.0f,
    var throttlePeakMult: Float = 1.0f,
    var exitShapingGain: Float = 0.0f,
    var trimThresholdScale: Float = 1.0f,
    var steerSmoothLevel: Int = 0, // 0=OFF, 1=LIGHT, 2=MEDIUM
    var tempAwareEnabled: Boolean = true,
    var exitShapingEnabled: Boolean = true,
    var brakeReleaseSmoothEnabled: Boolean = true,
    var steeringSmoothEnabled: Boolean = false,
    var tempOptMinC: Float = 85f,
    var tempOptMaxC: Float = 105f
) {
    companion object {
        val PUSH = PedalShaping(1.00f, 0.0f, 1.00f)
        val TIRE_SAVE = PedalShaping(0.92f, 3.5f, 0.96f, exitShapingGain = 1.0f)
        val FUEL_SAVE = PedalShaping(1.00f, 0.0f, 1.00f)
    }
}

/**
 * Surgical, telemetry-driven brake and throttle assist (Sections 3, 4, 7A, 8A, 8B, 10D).
 *
 * Pure Kotlin, zero Android imports, zero allocation per tick.
 */
class PedalEngine {
    @JvmField var brakeOut: Float = 0f
    @JvmField var throttleOut: Float = 0f
    @JvmField var steerOut: Float = 0f
    @JvmField var brakeTrimmed: Boolean = false
    @JvmField var throttleTrimmed: Boolean = false
    @JvmField var spinDetected: Boolean = false
    @JvmField var understeerDetected: Boolean = false
    @JvmField var trailBraking: Boolean = false
    @JvmField var confirmedLock: Boolean = false
    @JvmField var wheelspinTrimActive: Boolean = false
    @JvmField var lockTrimActive: Boolean = false
    @JvmField var currentBrakeCap: Float = 1f
    @JvmField var activeCategory: CarCategory = CarCategory.GT

    @JvmField var brakeTrimCause: Int = TrimCause.NONE
    @JvmField var throttleTrimCause: Int = TrimCause.NONE
    @JvmField var lastTrimCause: Int = TrimCause.NONE
    @JvmField var lastTrimValue: Float = 0f
    @JvmField var lastTrimLimit: Float = 0f

    private val defaultLimitsTable = AssistLimitTable()

    private var brakeCap = 1f
    private var throttleCap = 1f
    private var shapedThrottle = 0f
    private var prevRawBrake = 0f
    private var smoothedBrake = 0f
    private var smoothedSteer = 0f

    private var hasPrevBeta = false
    private var prevBeta = 0f
    private var betaDot = 0f
    private var lastPktSeq = -1L
    private var prevBetaTsMs = 0

    // Game-time confirmation clock state
    private var prevSampleSeq = -1L
    private var prevSampleTsMs = 0
    private var hasPrevSampleTs = false
    private var lockStreakStartMs = -1
    private var wheelspinStreakStartMs = -1
    private var lockAccumMs = 0f
    private var wheelspinAccumMs = 0f

    private var lastBrakeCause = TrimCause.NONE
    private var lastThrottleCause = TrimCause.NONE

    fun reset() {
        brakeOut = 0f
        throttleOut = 0f
        steerOut = 0f
        brakeTrimmed = false
        throttleTrimmed = false
        spinDetected = false
        understeerDetected = false
        trailBraking = false
        confirmedLock = false
        wheelspinTrimActive = false
        lockTrimActive = false
        currentBrakeCap = 1f
        brakeTrimCause = TrimCause.NONE
        throttleTrimCause = TrimCause.NONE
        lastTrimCause = TrimCause.NONE
        lastTrimValue = 0f
        lastTrimLimit = 0f
        brakeCap = 1f
        throttleCap = 1f
        shapedThrottle = 0f
        prevRawBrake = 0f
        smoothedBrake = 0f
        smoothedSteer = 0f
        hasPrevBeta = false
        prevBeta = 0f
        betaDot = 0f
        lastPktSeq = -1L
        prevBetaTsMs = 0
        prevSampleSeq = -1L
        prevSampleTsMs = 0
        hasPrevSampleTs = false
        lockStreakStartMs = -1
        wheelspinStreakStartMs = -1
        lockAccumMs = 0f
        wheelspinAccumMs = 0f
        lastBrakeCause = TrimCause.NONE
        lastThrottleCause = TrimCause.NONE
    }

    private fun resetStreaks() {
        lockStreakStartMs = -1
        wheelspinStreakStartMs = -1
        lockAccumMs = 0f
        wheelspinAccumMs = 0f
    }

    private fun updateBeta(t: ForzaTelemetry, dt: Float) {
        if (t.speed > 5f && t.vz > 1f) {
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
        } else {
            hasPrevBeta = false
            betaDot = 0f
        }
    }

    private fun updateSteerOut(rawSteer: Float, dt: Float, shaping: PedalShaping) {
        if (shaping.steeringSmoothEnabled && shaping.steerSmoothLevel > 0) {
            val maxRate = if (shaping.steerSmoothLevel >= 2) 2.8f else 4.5f
            val maxStep = maxRate * dt
            val diff = rawSteer - smoothedSteer
            smoothedSteer += diff.coerceIn(-maxStep, maxStep)
            steerOut = smoothedSteer.coerceIn(-1f, 1f)
        } else {
            smoothedSteer = rawSteer
            steerOut = rawSteer
        }
    }

    private fun tempShapingScale(t: ForzaTelemetry, shaping: PedalShaping): Float {
        if (!shaping.tempAwareEnabled) return 1.0f
        val maxSurface = max(
            max(t.tempFL, t.tempFR),
            max(t.tempRL, t.tempRR)
        )
        if (maxSurface <= 20f) return 1.0f
        val temp = maxSurface
        return when {
            temp > shaping.tempOptMaxC -> (1.0f + ((temp - shaping.tempOptMaxC) / 25f).coerceIn(0f, 0.35f))
            temp < shaping.tempOptMinC -> (1.0f - ((shaping.tempOptMinC - temp) / 30f).coerceIn(0f, 0.20f))
            else -> 1.0f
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
        queueGrowthMs: Int = 0,
        limitsTable: AssistLimitTable = defaultLimitsTable
    ) {
        val inBrake = rawBrake.coerceIn(0f, 1f)
        val inThrottle = rawThrottle.coerceIn(0f, 1f)
        val dt = dtSec.coerceIn(0.001f, 0.1f)

        val effLateMs = max(latencyMs, queueGrowthMs)
        if (!enabled || !telemetryFresh || t == null || t.raceOn == 0 ||
            (!dataAgeOk && (effLateMs < 0 || effLateMs > 400))
        ) {
            brakeOut = inBrake
            throttleOut = inThrottle
            steerOut = rawSteer
            smoothedSteer = rawSteer
            prevRawBrake = inBrake
            smoothedBrake = inBrake
            brakeTrimmed = false
            throttleTrimmed = false
            spinDetected = false
            understeerDetected = false
            trailBraking = false
            confirmedLock = false
            wheelspinTrimActive = false
            lockTrimActive = false
            currentBrakeCap = 1f
            brakeTrimCause = TrimCause.NONE
            throttleTrimCause = TrimCause.NONE
            brakeCap = 1f
            throttleCap = 1f
            shapedThrottle = inThrottle
            hasPrevBeta = false
            betaDot = 0f
            resetStreaks()
            lastBrakeCause = TrimCause.NONE
            lastThrottleCause = TrimCause.NONE
            return
        }

        val effCat = CarCategory.resolve(category, t.game)
        activeCategory = effCat
        val limits = limitsTable.get(t.game, effCat)

        if (t.game == GameKind.UNKNOWN) {
            brakeOut = inBrake
            throttleOut = inThrottle
            steerOut = rawSteer
            smoothedSteer = rawSteer
            prevRawBrake = inBrake
            smoothedBrake = inBrake
            brakeTrimmed = false
            throttleTrimmed = false
            spinDetected = false
            understeerDetected = false
            trailBraking = false
            confirmedLock = false
            wheelspinTrimActive = false
            lockTrimActive = false
            currentBrakeCap = 1f
            brakeTrimCause = TrimCause.NONE
            throttleTrimCause = TrimCause.NONE
            brakeCap = 1f
            throttleCap = 1f
            shapedThrottle = inThrottle
            resetStreaks()
            return
        }

        val isNewSample = t.seq != prevSampleSeq || prevSampleSeq == -1L
        if (isNewSample) {
            val tsDelta = t.timestampMs - prevSampleTsMs
            if (hasPrevSampleTs && (tsDelta < 0 || tsDelta > 150)) {
                resetStreaks()
            }
            prevSampleTsMs = t.timestampMs
            hasPrevSampleTs = true
            prevSampleSeq = t.seq
        }

        updateBeta(t, dt)
        updateSteerOut(rawSteer, dt, shaping)

        val s = strength.coerceIn(0f, 1f)
        val bScale = brakeScale.coerceIn(0f, 1.5f)
        val tScale = throttleScale.coerceIn(0f, 1.5f)
        val isF1 = t.game == GameKind.F1

        if (!dataAgeOk) {
            tickDegraded(inBrake, inThrottle, dt, t, effCat, limits, s, tScale, shaping, isF1)
            prevRawBrake = inBrake
            return
        }

        if (isF1) {
            tickF1(inBrake, inThrottle, rawSteer, dt, t, effCat, limits, s, bScale, tScale, shaping)
        } else {
            tickLegacy(inBrake, inThrottle, rawSteer, dt, t, effCat, limits, s, bScale, tScale, shaping)
        }
        prevRawBrake = inBrake
    }

    private fun tickDegraded(
        inBrake: Float,
        inThrottle: Float,
        dt: Float,
        t: ForzaTelemetry,
        effCat: CarCategory,
        limits: AssistLimitSet,
        s: Float,
        tScale: Float,
        shaping: PedalShaping,
        isF1: Boolean
    ) {
        brakeCap = 1f
        resetStreaks()
        confirmedLock = false
        wheelspinTrimActive = false
        lockTrimActive = false
        understeerDetected = false
        trailBraking = false

        val maxP = if (limits.brakeMaxPressureEnabled) limits.brakeMaxPressure else 1f
        currentBrakeCap = maxP
        val assistedBrake = min(inBrake, maxP) * shaping.brakePeakMult.coerceIn(0.5f, 1.0f)
        brakeOut = (inBrake + s * (assistedBrake - inBrake)).coerceIn(0f, 1f)
        brakeTrimmed = brakeOut < inBrake - 0.02f
        val brakeLimitTrim = if (limits.brakeMaxPressureEnabled) max(0f, inBrake - maxP) else 0f
        brakeTrimCause = if (brakeLimitTrim > 0.02f && s > 0f) TrimCause.LATE_DATA else TrimCause.NONE

        val threshScale = shaping.trimThresholdScale.coerceIn(0.85f, 1.10f)
        spinDetected = if (limits.spinCatchEnabled && t.speed > 5f && t.vz > 1f) {
            val yawMin = if (isF1) 0.5f else when (effCat) {
                CarCategory.FORMULA -> 0.52f
                CarCategory.PROTOTYPE -> 0.50f
                CarCategory.RALLY -> 0.72f
                else -> 0.45f
            }
            val yawOk = if (isF1) abs(t.angVelY) > yawMin else if (t.angVelY != 0f) abs(t.angVelY) > yawMin else abs(betaDot) > 0.35f
            abs(prevBeta) > (limits.spinCatchBetaThreshold * threshScale) && (prevBeta * betaDot > 0f) && yawOk
        } else false

        var targetThrottleCap = 1f
        if (inThrottle > 0.05f && t.speed > 5f && spinDetected) {
            targetThrottleCap = if (isF1) {
                (1f - limits.throttleCutStrength).coerceIn(0.60f, 1f)
            } else {
                val severity = ((abs(prevBeta) - 0.18f) * 1.8f + abs(betaDot) * 0.35f).coerceIn(0.2f, 0.85f)
                (1f - severity * limits.throttleCutStrength).coerceIn(0.60f, 0.90f)
            }
        }
        if (isF1) {
            if (targetThrottleCap < throttleCap) throttleCap = targetThrottleCap
            else throttleCap = min(targetThrottleCap, throttleCap + limits.throttleReleasePerSec * dt)
        } else {
            val tRate = if (targetThrottleCap < throttleCap) 24f else 12f
            throttleCap += (targetThrottleCap - throttleCap) * min(1f, tRate * dt)
        }
        val effThrottleCap = (1f - (1f - throttleCap) * tScale).coerceIn(0.60f, 1f)
        val effThrPeak = shaping.throttlePeakMult.coerceIn(0.5f, 1.0f)
        val peakScaledThrottle = min(inThrottle, effThrottleCap) * effThrPeak
        val ramp = shaping.throttleRampPerSec
        shapedThrottle = if (ramp > 0f && peakScaledThrottle > shapedThrottle) {
            min(peakScaledThrottle, shapedThrottle + ramp * dt)
        } else {
            peakScaledThrottle
        }
        throttleOut = (inThrottle + s * (shapedThrottle - inThrottle)).coerceIn(0f, 1f)
        throttleTrimmed = throttleOut < inThrottle - 0.02f
        val thrLimitTrim = inThrottle * (1f - effThrottleCap)
        throttleTrimCause = if (thrLimitTrim > 0.02f && s > 0f) TrimCause.LATE_DATA else TrimCause.NONE
    }

    private fun computeEffectiveThrottlePeak(
        shaping: PedalShaping,
        t: ForzaTelemetry,
        isStraight: Boolean,
        absSteer: Float,
        rearSlip: Float
    ): Float {
        val rawThrPeak = shaping.throttlePeakMult.coerceIn(0.5f, 1.0f)
        // Straight-line bypass stays at every level (10D.0, 10D.2)
        if (isStraight && rearSlip < 0.08f && rawThrPeak >= 0.89f) return 1.0f
        if (!shaping.exitShapingEnabled || shaping.exitShapingGain <= 0.01f) {
            return rawThrPeak
        }
        val tScale = tempShapingScale(t, shaping)
        val gain = shaping.exitShapingGain * tScale
        val steerNorm = ((absSteer - 0.10f) / 0.35f).coerceIn(0f, 1f)
        val slipPenalty = (rearSlip - 0.04f).coerceAtLeast(0f) * 0.35f * gain
        val cornerDrop = (1f - rawThrPeak) * steerNorm * gain.coerceAtMost(1.5f)
        return (1.0f - cornerDrop - slipPenalty).coerceIn(0.72f, 1.0f)
    }

    private fun applyEntryBrakeSmoothing(
        targetBrake: Float,
        isTrailBraking: Boolean,
        dt: Float,
        shaping: PedalShaping
    ): Float {
        if (!shaping.brakeReleaseSmoothEnabled || shaping.brakePeakMult >= 0.99f) {
            smoothedBrake = targetBrake
            return targetBrake
        }
        if (isTrailBraking && targetBrake < smoothedBrake) {
            val maxDrop = 3.2f * dt
            smoothedBrake = max(targetBrake, smoothedBrake - maxDrop)
        } else {
            smoothedBrake = targetBrake
        }
        return smoothedBrake
    }

    private fun tickF1(
        inBrake: Float,
        inThrottle: Float,
        rawSteer: Float,
        dt: Float,
        t: ForzaTelemetry,
        effCat: CarCategory,
        limits: AssistLimitSet,
        s: Float,
        bScale: Float,
        tScale: Float,
        shaping: PedalShaping
    ) {
        val speed = t.speed
        val steerNorm = if (abs(rawSteer) > 0.05f) rawSteer else (t.steer / 127f)
        val absSteer = abs(steerNorm).coerceIn(0f, 1f)
        val frontSlipAng = max(abs(t.slipFL), abs(t.slipFR))
        val rearSlipAng = max(abs(t.slipRL), abs(t.slipRR))
        val threshScale = shaping.trimThresholdScale.coerceIn(0.85f, 1.10f)

        val isTrailBraking = inBrake > 0.05f && (absSteer > 0.15f || abs(t.accX) > 4.5f || frontSlipAng > 0.14f)
        trailBraking = isTrailBraking

        val isUndersteer = speed > 10f && absSteer > 0.18f &&
            frontSlipAng > 0.14f && frontSlipAng > rearSlipAng + 0.08f
        understeerDetected = isUndersteer

        val minWheelSpd = min(
            min(abs(t.wheelSpeedFL), abs(t.wheelSpeedFR)),
            min(abs(t.wheelSpeedRL), abs(t.wheelSpeedRR))
        )
        val hasWheels = t.wheelSpeedFL != 0f || t.wheelSpeedFR != 0f || t.wheelSpeedRL != 0f || t.wheelSpeedRR != 0f
        val lockRatioThresh = (limits.lockWheelSpeedRatio / threshScale).coerceIn(0.45f, 0.96f)
        val lockCond = limits.lockEnabled && inBrake > 0.05f && speed > 10f && hasWheels &&
            minWheelSpd < lockRatioThresh * speed

        if (lockCond) {
            if (lockStreakStartMs < 0) lockStreakStartMs = t.timestampMs
            confirmedLock = (t.timestampMs - lockStreakStartMs) >= limits.lockConfirmMs
        } else {
            lockStreakStartMs = -1
            confirmedLock = false
        }
        lockTrimActive = confirmedLock

        val wheelRatio = if (speed > 0f) (minWheelSpd / speed).coerceIn(0f, 1f) else 1f
        val lockRelief = if (confirmedLock) {
            if (minWheelSpd < 2.0f || wheelRatio < 0.20f) 1f
            else {
                val depth = ((lockRatioThresh - wheelRatio) / lockRatioThresh).coerceIn(0f, 1f)
                (0.25f + 0.75f * (depth / 0.70f)).coerceIn(0.25f, 1f)
            }
        } else 0f

        val bLockCap = if (confirmedLock) {
            1f - min(0.75f, limits.brakeLiftStrength * bScale * lockRelief)
        } else 1f

        val bUnderCap = if (inBrake > 0.05f && isTrailBraking && isUndersteer) {
            val bleed = ((frontSlipAng - rearSlipAng - 0.08f) * 1.2f).coerceIn(0.05f, 0.18f)
            1f - bleed * limits.brakeLiftStrength * bScale
        } else 1f

        val targetBrakeFactor = min(bLockCap, bUnderCap)
        if (targetBrakeFactor < brakeCap) brakeCap = targetBrakeFactor
        else brakeCap = min(targetBrakeFactor, brakeCap + limits.brakeReleasePerSec * dt)

        val maxP = if (limits.brakeMaxPressureEnabled) limits.brakeMaxPressure else 1f
        currentBrakeCap = min(brakeCap, maxP)
        val rawBrakePeak = shaping.brakePeakMult.coerceIn(0.5f, 1.0f)
        val aeroBrakePeak = if ((effCat == CarCategory.FORMULA || effCat == CarCategory.PROTOTYPE) && speed > 55f) {
            val aeroBonus = ((speed - 55f) / 25f).coerceIn(0f, 1f)
            rawBrakePeak + (1f - rawBrakePeak) * aeroBonus
        } else rawBrakePeak

        val rawAssistedBrake = min(inBrake * brakeCap, maxP) * aeroBrakePeak
        val assistedBrake = applyEntryBrakeSmoothing(rawAssistedBrake, isTrailBraking, dt, shaping)
        brakeOut = (inBrake + s * (assistedBrake - inBrake)).coerceIn(0f, 1f)
        brakeTrimmed = brakeOut < inBrake - 0.02f

        val maxPTrim = if (limits.brakeMaxPressureEnabled) max(0f, inBrake - maxP) else 0f
        val reactBrakeTrim = max(0f, inBrake * (1f - brakeCap))
        val lockTrim = max(0f, inBrake * (1f - bLockCap))
        val underBrakeTrim = max(0f, inBrake * (1f - bUnderCap))
        if (maxPTrim > 0.02f || reactBrakeTrim > 0.02f) {
            if (maxPTrim >= reactBrakeTrim && maxPTrim > 0.02f) {
                brakeTrimCause = TrimCause.BRAKE_MAX_PRESSURE
                lastBrakeCause = TrimCause.BRAKE_MAX_PRESSURE
                lastTrimCause = TrimCause.BRAKE_MAX_PRESSURE
                lastTrimValue = inBrake; lastTrimLimit = maxP
            } else {
                val c = when {
                    lockTrim >= underBrakeTrim && (confirmedLock || lastBrakeCause == TrimCause.NONE) -> TrimCause.BRAKE_LOCK
                    underBrakeTrim > 0.01f -> TrimCause.BRAKE_UNDERSTEER
                    else -> lastBrakeCause
                }
                brakeTrimCause = c; lastBrakeCause = c; lastTrimCause = c
                lastTrimValue = if (c == TrimCause.BRAKE_LOCK && speed > 0f) minWheelSpd / speed else frontSlipAng
                lastTrimLimit = if (c == TrimCause.BRAKE_LOCK) lockRatioThresh else rearSlipAng + 0.08f
            }
        } else {
            brakeTrimCause = TrimCause.NONE
        }

        val rearSlip = max(t.ratioRL, t.ratioRR)
        val wsThresh = limits.wheelspinSlipThreshold * threshScale
        val wsCond = limits.wheelspinEnabled && inThrottle > 0.05f && speed > 3f && rearSlip > wsThresh
        if (wsCond) {
            if (wheelspinStreakStartMs < 0) wheelspinStreakStartMs = t.timestampMs
        } else {
            wheelspinStreakStartMs = -1
        }
        val confirmedWs = wsCond && (t.timestampMs - wheelspinStreakStartMs) >= limits.wheelspinConfirmMs
        wheelspinTrimActive = confirmedWs
        val wsFactor = if (confirmedWs) {
            val x = (0.30f + 0.70f * (rearSlip - wsThresh) / 0.20f).coerceIn(0f, 1f)
            1f - limits.throttleCutStrength * x
        } else 1f

        val bandLimit = when {
            speed < 30f -> limits.lateralLimitLow
            speed < 50f -> limits.lateralLimitMid
            else -> limits.lateralLimitHigh
        }
        val absAccX = abs(t.accX)
        val over = absAccX / bandLimit - 1f
        val latFactor = if (limits.lateralEnabled && inThrottle > 0.05f && over > 0f) {
            1f - limits.throttleCutStrength * (over / 0.30f).coerceIn(0f, 1f)
        } else 1f

        val spinBetaThresh = limits.spinCatchBetaThreshold * threshScale
        spinDetected = limits.spinCatchEnabled && speed > 5f && t.vz > 1f &&
            abs(prevBeta) > spinBetaThresh && (prevBeta * betaDot > 0f) && abs(t.angVelY) > 0.5f
        val spinFactor = if (spinDetected && inThrottle > 0.05f) {
            val severity = ((abs(prevBeta) - spinBetaThresh) * 2.2f + abs(betaDot) * 0.30f).coerceIn(0.25f, 1.0f)
            1f - limits.throttleCutStrength * severity
        } else 1f

        val underFactor = if (inThrottle > 0.05f && isUndersteer) {
            val scrub = ((frontSlipAng - rearSlipAng - 0.08f) * 1.1f).coerceIn(0.05f, 0.22f)
            1f - limits.throttleCutStrength * scrub
        } else 1f

        val minFactor = min(min(wsFactor, latFactor), min(spinFactor, underFactor))
        val targetThrottleFactor = if (minFactor < 1f) {
            (1f - (1f - minFactor) * tScale).coerceIn(0.20f, 1f)
        } else 1f

        val isStraight = absSteer < 0.12f && absAccX < 3.5f && !spinDetected && !isUndersteer
        val releaseRate = if (isStraight) max(14f, limits.throttleReleasePerSec) else limits.throttleReleasePerSec
        if (targetThrottleFactor < throttleCap) throttleCap = targetThrottleFactor
        else throttleCap = min(targetThrottleFactor, throttleCap + releaseRate * dt)

        val effThrPeak = computeEffectiveThrottlePeak(shaping, t, isStraight, absSteer, rearSlip)
        val peakScaledThrottle = (inThrottle * throttleCap) * effThrPeak
        val ramp = shaping.throttleRampPerSec
        shapedThrottle = if (ramp > 0f && peakScaledThrottle > shapedThrottle) {
            min(peakScaledThrottle, shapedThrottle + ramp * dt)
        } else {
            peakScaledThrottle
        }
        throttleOut = (inThrottle + s * (shapedThrottle - inThrottle)).coerceIn(0f, 1f)
        throttleTrimmed = throttleOut < inThrottle - 0.02f

        val totalThrTrim = inThrottle * (1f - throttleCap)
        if (totalThrTrim > 0.02f) {
            val wsTrim = inThrottle * (1f - wsFactor)
            val latTrim = inThrottle * (1f - latFactor)
            val spinTrim = inThrottle * (1f - spinFactor)
            val underTrim = inThrottle * (1f - underFactor)
            val bestTrim = max(max(wsTrim, latTrim), max(spinTrim, underTrim))
            if (bestTrim > 0.001f) {
                val c = when {
                    wsTrim >= latTrim && wsTrim >= spinTrim && wsTrim >= underTrim -> TrimCause.THR_WHEELSPIN
                    latTrim >= spinTrim && latTrim >= underTrim -> TrimCause.THR_LATERAL
                    spinTrim >= underTrim -> TrimCause.THR_SPIN
                    else -> TrimCause.THR_UNDERSTEER
                }
                throttleTrimCause = c; lastThrottleCause = c; lastTrimCause = c
                when (c) {
                    TrimCause.THR_WHEELSPIN -> { lastTrimValue = rearSlip; lastTrimLimit = wsThresh }
                    TrimCause.THR_LATERAL -> { lastTrimValue = absAccX; lastTrimLimit = bandLimit }
                    TrimCause.THR_UNDERSTEER -> { lastTrimValue = frontSlipAng; lastTrimLimit = rearSlipAng + 0.08f }
                    else -> { lastTrimValue = abs(prevBeta); lastTrimLimit = spinBetaThresh }
                }
            } else {
                throttleTrimCause = lastThrottleCause
            }
        } else {
            throttleTrimCause = TrimCause.NONE
        }
    }

    private fun tickLegacy(
        inBrake: Float,
        inThrottle: Float,
        rawSteer: Float,
        dt: Float,
        t: ForzaTelemetry,
        effCat: CarCategory,
        limits: AssistLimitSet,
        s: Float,
        bScale: Float,
        tScale: Float,
        shaping: PedalShaping
    ) {
        val speed = t.speed
        val steerNorm = if (abs(rawSteer) > 0.05f) rawSteer else (t.steer / 127f)
        val absSteer = abs(steerNorm).coerceIn(0f, 1f)
        val threshScale = shaping.trimThresholdScale.coerceIn(0.85f, 1.10f)

        val aeroFactor = if (effCat == CarCategory.FORMULA || effCat == CarCategory.PROTOTYPE) {
            ((speed - 25f) / 45f).coerceIn(0f, 1f)
        } else 0f

        val spinBetaThresh = limits.spinCatchBetaThreshold * threshScale
        if (limits.spinCatchEnabled && speed > 5f && t.vz > 1f) {
            val spinYawMin = when (effCat) {
                CarCategory.FORMULA -> 0.52f
                CarCategory.PROTOTYPE -> 0.50f
                CarCategory.RALLY -> 0.72f
                else -> 0.45f
            }
            val yawActive = if (t.angVelY != 0f) abs(t.angVelY) > spinYawMin else abs(betaDot) > 0.35f
            spinDetected = abs(prevBeta) > spinBetaThresh && (prevBeta * betaDot > 0f) && yawActive
        } else {
            spinDetected = false
        }

        val frontSlipAng = max(abs(t.slipFL), abs(t.slipFR))
        val rearSlipAng = max(abs(t.slipRL), abs(t.slipRR))
        val frontCombinedRaw = max(t.combinedFL, t.combinedFR)
        val rearCombinedRaw = max(t.combinedRL, t.combinedRR)
        val frontCombined = if (frontCombinedRaw > 0f) frontCombinedRaw else {
            hypot(max(abs(t.ratioFL), abs(t.ratioFR)), frontSlipAng * 3.5f)
        }
        val rearCombined = if (rearCombinedRaw > 0f) rearCombinedRaw else {
            hypot(max(abs(t.ratioRL), abs(t.ratioRR)), rearSlipAng * 3.5f)
        }

        val isTrailBraking = inBrake > 0.05f && (absSteer > 0.15f || abs(t.accX) > 3.5f || frontSlipAng > 0.18f)
        trailBraking = isTrailBraking

        val understeerSlipDiff = if (effCat == CarCategory.TOURING || effCat == CarCategory.ROAD) 0.08f else 0.10f
        val isUndersteer = speed > 8f && absSteer > 0.18f &&
            (frontCombined > 1.08f || frontSlipAng > 0.16f) && (frontSlipAng > rearSlipAng + understeerSlipDiff)
        understeerDetected = isUndersteer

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
        val lockRatioThresh = (limits.lockWheelSpeedRatio / threshScale).coerceIn(0.45f, 0.96f)
        val wheelLockSignal = limits.lockEnabled && speed > 10f &&
            ((hasWheels && minWheelSpd < lockRatioThresh * speed) || minRatio < lockThresh)

        if (inBrake > 0.05f && wheelLockSignal) {
            if (t.timestampMs > 0) {
                if (lockStreakStartMs < 0) lockStreakStartMs = t.timestampMs
                confirmedLock = (t.timestampMs - lockStreakStartMs) >= limits.lockConfirmMs
            } else {
                lockAccumMs += dt * 1000f
                confirmedLock = lockAccumMs + 1f >= limits.lockConfirmMs
            }
        } else {
            lockStreakStartMs = -1
            lockAccumMs = 0f
            confirmedLock = false
        }
        lockTrimActive = confirmedLock

        var bLockCap = 1f
        var bSpinCap = 1f
        var bUnderCap = 1f
        if (inBrake > 0.05f && speed > 5f) {
            val deepLock = limits.lockEnabled && speed > 10f && ((minWheelSpd < 2.0f && hasWheels) || minRatio < -0.50f)
            if (confirmedLock && deepLock) {
                bLockCap = if (effCat == CarCategory.RALLY) 0.55f else 0.30f
                targetBrakeCap = min(targetBrakeCap, bLockCap)
            } else if (confirmedLock && minRatio < lockThresh) {
                val excess = (lockThresh - minRatio).coerceIn(0f, 0.6f)
                val gain = when (effCat) {
                    CarCategory.FORMULA, CarCategory.PROTOTYPE -> 2.4f
                    CarCategory.RALLY -> 1.5f
                    else -> 1.8f
                }
                bLockCap = (1f - excess * gain).coerceIn(0.30f, 0.96f)
                targetBrakeCap = min(targetBrakeCap, bLockCap)
            }

            if (isTrailBraking && effCat != CarCategory.RALLY) {
                if (frontCombined > 1.08f) {
                    val scrub = (frontCombined - 1.08f).coerceIn(0f, 0.5f)
                    val tc = (1f - scrub * 0.55f).coerceIn(0.62f, 0.95f)
                    bUnderCap = min(bUnderCap, tc); targetBrakeCap = min(targetBrakeCap, tc)
                } else if (absSteer > 0.35f && frontCombined > 0.92f) {
                    val steerLoad = ((absSteer - 0.35f) * 0.35f).coerceIn(0f, 0.22f)
                    val tc = (1f - steerLoad).coerceIn(0.75f, 0.96f)
                    bUnderCap = min(bUnderCap, tc); targetBrakeCap = min(targetBrakeCap, tc)
                }
            }
            if (spinDetected) { bSpinCap = 0.72f; targetBrakeCap = min(targetBrakeCap, bSpinCap) }
            if (isUndersteer) { bUnderCap = min(bUnderCap, 0.85f); targetBrakeCap = min(targetBrakeCap, 0.85f) }
        }
        targetBrakeCap = 1f - (1f - targetBrakeCap) * limits.brakeLiftStrength

        val brakeAttack = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 48f
            CarCategory.ROAD -> 24f
            else -> 32f
        }
        val brakeRate = if (targetBrakeCap < brakeCap) brakeAttack else limits.brakeReleasePerSec
        brakeCap += (targetBrakeCap - brakeCap) * min(1f, brakeRate * dt)

        var targetThrottleCap = 1f
        val isStraight = absSteer < 0.15f && abs(t.accX) < 5.0f && !spinDetected
        var tWsCap = 1f
        var tLatCap = 1f
        var tSpinCap = 1f
        var tUnderCap = 1f
        var wsActiveNow = false

        if (inThrottle > 0.05f && speed > 3f) {
            val drivenSlip = if (effCat == CarCategory.TOURING) {
                max(max(t.ratioFL, t.ratioFR), max(t.ratioRL, t.ratioRR))
            } else {
                max(t.ratioRL, t.ratioRR)
            }
            val straightMargin = if (isStraight && (t.gear >= 4 || speed > 45f)) 0.06f else 0f
            val aeroMargin = if (effCat == CarCategory.FORMULA || effCat == CarCategory.PROTOTYPE) 0.06f * aeroFactor else 0f
            val tcThresh = (limits.wheelspinSlipThreshold * threshScale) + aeroMargin + straightMargin

            val wsCond = limits.wheelspinEnabled && drivenSlip > tcThresh
            if (wsCond) {
                if (t.timestampMs > 0) {
                    if (wheelspinStreakStartMs < 0) wheelspinStreakStartMs = t.timestampMs
                    if ((t.timestampMs - wheelspinStreakStartMs) >= limits.wheelspinConfirmMs) {
                        val excess = (drivenSlip - tcThresh).coerceIn(0f, 0.6f)
                        val gain = if (effCat == CarCategory.RALLY) 0.9f else 1.3f
                        tWsCap = (1f - excess * gain).coerceIn(0.35f, 0.96f)
                        targetThrottleCap = min(targetThrottleCap, tWsCap)
                        wsActiveNow = true
                    }
                } else {
                    wheelspinAccumMs += dt * 1000f
                    if (limits.wheelspinConfirmMs == 0 || wheelspinAccumMs + 1f >= limits.wheelspinConfirmMs) {
                        val excess = (drivenSlip - tcThresh).coerceIn(0f, 0.6f)
                        val gain = if (effCat == CarCategory.RALLY) 0.9f else 1.3f
                        tWsCap = (1f - excess * gain).coerceIn(0.35f, 0.96f)
                        targetThrottleCap = min(targetThrottleCap, tWsCap)
                        wsActiveNow = true
                    }
                }
            } else {
                wheelspinStreakStartMs = -1
                wheelspinAccumMs = 0f
            }

            if (limits.lateralEnabled) {
                val bandLimit = when {
                    speed < 30f -> limits.lateralLimitLow
                    speed < 50f -> limits.lateralLimitMid
                    else -> limits.lateralLimitHigh
                }
                val over = abs(t.accX) / bandLimit - 1f
                if (over > 0f) {
                    tLatCap = (1f - (over / 0.30f).coerceIn(0f, 1f)).coerceIn(0.35f, 1f)
                    targetThrottleCap = min(targetThrottleCap, tLatCap)
                }
            }

            val combThresh = if (rearCombinedRaw > 0f) 1.05f else 1.08f
            if (rearCombined > combThresh && effCat != CarCategory.RALLY && (!isStraight || rearCombinedRaw > 0f)) {
                val excess = (rearCombined - combThresh).coerceIn(0f, 0.6f)
                val cc = (1f - excess * 0.7f).coerceIn(0.45f, 0.96f)
                tWsCap = min(tWsCap, cc); targetThrottleCap = min(targetThrottleCap, cc)
            }
            if (effCat != CarCategory.RALLY && speed > 6f && absSteer > 0.38f &&
                (frontCombined > 1.08f || rearCombined > 1.08f || frontSlipAng > 0.14f)
            ) {
                val steerDemand = ((absSteer - 0.38f) * 0.45f).coerceIn(0f, 0.28f)
                val sc = (1f - steerDemand).coerceIn(0.72f, 0.95f)
                tUnderCap = min(tUnderCap, sc); targetThrottleCap = min(targetThrottleCap, sc)
            }
            if (spinDetected) {
                val severity = ((abs(prevBeta) - 0.18f) * 1.8f + abs(betaDot) * 0.35f).coerceIn(0.2f, 0.85f)
                val floor = if (effCat == CarCategory.RALLY) 0.35f else 0.15f
                tSpinCap = (1f - severity).coerceIn(floor, 0.60f)
                targetThrottleCap = min(targetThrottleCap, tSpinCap)
            }
            if (isUndersteer) {
                val scrub = (frontCombined - 1.00f).coerceIn(0.05f, 0.45f)
                val uGain = if (effCat == CarCategory.TOURING) 0.65f else 0.45f
                val uFloor = if (effCat == CarCategory.TOURING) 0.68f else 0.75f
                val uc = (1f - scrub * uGain).coerceIn(uFloor, 0.92f)
                tUnderCap = min(tUnderCap, uc); targetThrottleCap = min(targetThrottleCap, uc)
            }
        } else {
            wheelspinStreakStartMs = -1
            wheelspinAccumMs = 0f
        }
        wheelspinTrimActive = wsActiveNow
        targetThrottleCap = 1f - (1f - targetThrottleCap) * limits.throttleCutStrength

        val throttleAttack = when (effCat) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 28f
            CarCategory.ROAD -> 18f
            else -> 24f
        }
        val throttleRelease = if (isStraight) {
            when (effCat) {
                CarCategory.FORMULA, CarCategory.PROTOTYPE -> max(18f, limits.throttleReleasePerSec)
                CarCategory.ROAD, CarCategory.RALLY -> limits.throttleReleasePerSec
                else -> max(14f, limits.throttleReleasePerSec)
            }
        } else {
            limits.throttleReleasePerSec
        }
        val throttleRate = if (targetThrottleCap < throttleCap) throttleAttack else throttleRelease
        throttleCap += (targetThrottleCap - throttleCap) * min(1f, throttleRate * dt)

        val maxP = if (limits.brakeMaxPressureEnabled) limits.brakeMaxPressure else 1f
        val reactiveBrakeCap = (1f - (1f - brakeCap) * bScale).coerceIn(0.25f, 1f)
        val effBrakeCap = min(maxP, reactiveBrakeCap)
        currentBrakeCap = effBrakeCap
        val effThrottleCap = (1f - (1f - throttleCap) * tScale).coerceIn(0.20f, 1f)

        val rawBrakePeak = shaping.brakePeakMult.coerceIn(0.5f, 1.0f)
        val aeroBrakePeak = if ((effCat == CarCategory.FORMULA || effCat == CarCategory.PROTOTYPE) && speed > 55f) {
            val aeroBonus = ((speed - 55f) / 25f).coerceIn(0f, 1f)
            rawBrakePeak + (1f - rawBrakePeak) * aeroBonus
        } else rawBrakePeak
        val rawAssistedBrake = min(inBrake, effBrakeCap) * aeroBrakePeak
        val assistedBrake = applyEntryBrakeSmoothing(rawAssistedBrake, isTrailBraking, dt, shaping)
        brakeOut = (inBrake + s * (assistedBrake - inBrake)).coerceIn(0f, 1f)
        brakeTrimmed = brakeOut < inBrake - 0.02f

        val maxPTrim = if (limits.brakeMaxPressureEnabled) max(0f, inBrake - maxP) else 0f
        val reactTrim = inBrake * (1f - reactiveBrakeCap)
        if (maxPTrim > 0.02f || reactTrim > 0.02f) {
            val bLockT = 1f - bLockCap
            val bSpinT = 1f - bSpinCap
            val bUnderT = 1f - bUnderCap
            val bestB = max(bLockT, max(bSpinT, bUnderT))
            if (maxPTrim >= reactTrim && maxPTrim > 0.02f) {
                brakeTrimCause = TrimCause.BRAKE_MAX_PRESSURE
                lastBrakeCause = TrimCause.BRAKE_MAX_PRESSURE
                lastTrimCause = TrimCause.BRAKE_MAX_PRESSURE
                lastTrimValue = inBrake; lastTrimLimit = maxP
            } else if (bestB > 0.001f) {
                val c = when {
                    bLockT >= bSpinT && bLockT >= bUnderT -> TrimCause.BRAKE_LOCK
                    bSpinT >= bUnderT -> TrimCause.BRAKE_SPIN
                    else -> TrimCause.BRAKE_UNDERSTEER
                }
                brakeTrimCause = c; lastBrakeCause = c; lastTrimCause = c
                lastTrimValue = if (c == TrimCause.BRAKE_LOCK && speed > 0f) minWheelSpd / speed else abs(prevBeta)
                lastTrimLimit = if (c == TrimCause.BRAKE_LOCK) lockRatioThresh else spinBetaThresh
            } else {
                brakeTrimCause = lastBrakeCause
            }
        } else {
            brakeTrimCause = TrimCause.NONE
        }

        val drivenSlipNow = max(t.ratioRL, t.ratioRR)
        val effThrPeak = computeEffectiveThrottlePeak(shaping, t, isStraight, absSteer, drivenSlipNow)
        val peakScaledThrottle = min(inThrottle, effThrottleCap) * effThrPeak
        val ramp = shaping.throttleRampPerSec
        shapedThrottle = if (ramp > 0f && peakScaledThrottle > shapedThrottle) {
            min(peakScaledThrottle, shapedThrottle + ramp * dt)
        } else {
            peakScaledThrottle
        }
        throttleOut = (inThrottle + s * (shapedThrottle - inThrottle)).coerceIn(0f, 1f)
        throttleTrimmed = throttleOut < inThrottle - 0.02f

        val totalThrTrim = inThrottle * (1f - effThrottleCap)
        if (totalThrTrim > 0.02f) {
            val wsT = 1f - tWsCap
            val latT = 1f - tLatCap
            val spinT = 1f - tSpinCap
            val underT = 1f - tUnderCap
            val bestT = max(max(wsT, latT), max(spinT, underT))
            if (bestT > 0.001f) {
                val c = when {
                    wsT >= latT && wsT >= spinT && wsT >= underT -> TrimCause.THR_WHEELSPIN
                    latT >= spinT && latT >= underT -> TrimCause.THR_LATERAL
                    spinT >= underT -> TrimCause.THR_SPIN
                    else -> TrimCause.THR_UNDERSTEER
                }
                throttleTrimCause = c; lastThrottleCause = c; lastTrimCause = c
                lastTrimValue = if (c == TrimCause.THR_SPIN) abs(prevBeta) else max(t.ratioRL, t.ratioRR)
                lastTrimLimit = if (c == TrimCause.THR_SPIN) spinBetaThresh else limits.wheelspinSlipThreshold
            } else {
                throttleTrimCause = lastThrottleCause
            }
        } else {
            throttleTrimCause = TrimCause.NONE
        }
    }
}
