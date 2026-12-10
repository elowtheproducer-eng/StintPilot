package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/**
 * Mode-driven pedal shaping parameters (Section 4).
 *
 * [brakePeakMult]: scales peak brake pressure (e.g. 0.92 in Tire Save to reduce front scrubbing).
 * [throttleRampPerSec]: max upward throttle slew rate in units/s (0 = instant / unlimited).
 *   Lifting off throttle is always instant.
 * [throttlePeakMult]: scales peak throttle (e.g. 0.88 in Fuel Save).
 */
data class PedalShaping(
    val brakePeakMult: Float = 1.0f,
    val throttleRampPerSec: Float = 0.0f,
    val throttlePeakMult: Float = 1.0f
) {
    companion object {
        val PUSH = PedalShaping(1.00f, 0.0f, 1.00f)
        val TIRE_SAVE = PedalShaping(0.92f, 3.5f, 0.96f)
        val FUEL_SAVE = PedalShaping(0.95f, 2.8f, 0.88f)
    }
}

/**
 * Surgical, telemetry-driven brake and throttle assist (Section 3) + mode shaping (Section 4).
 *
 * Pure Kotlin, zero Android imports, zero allocation per tick.
 *
 * Capabilities:
 * - Brake-lock prevention from tire slip ratio and wheel speed vs vehicle speed.
 * - Trail-brake awareness: tightens lock threshold and watches front combined slip when turning.
 * - Throttle traction control from rear longitudinal slip ratio and combined slip.
 * - Active spin detection (body slip angle beta, betaDot, yaw rate) with progressive throttle cap.
 * - Understeer detection from steering + front vs rear slip angle / combined slip.
 * - Mode shaping (Tire Save / Fuel Save brake peak and throttle ramp).
 */
class PedalEngine {
    @JvmField var brakeOut: Float = 0f
    @JvmField var throttleOut: Float = 0f
    @JvmField var brakeTrimmed: Boolean = false
    @JvmField var throttleTrimmed: Boolean = false
    @JvmField var spinDetected: Boolean = false
    @JvmField var understeerDetected: Boolean = false
    @JvmField var trailBraking: Boolean = false

    private var brakeCap = 1f
    private var throttleCap = 1f
    private var shapedThrottle = 0f

    private var hasPrevBeta = false
    private var prevBeta = 0f
    private var betaDot = 0f
    private var lastPktSeq = -1L
    private var prevBetaTsMs = 0

    fun reset() {
        brakeOut = 0f
        throttleOut = 0f
        brakeTrimmed = false
        throttleTrimmed = false
        spinDetected = false
        understeerDetected = false
        trailBraking = false
        brakeCap = 1f
        throttleCap = 1f
        shapedThrottle = 0f
        hasPrevBeta = false
        prevBeta = 0f
        betaDot = 0f
        lastPktSeq = -1L
        prevBetaTsMs = 0
    }

    /**
     * Advances the pedal engine by one input tick.
     *
     * @param rawBrake driver LT in 0..1
     * @param rawThrottle driver RT in 0..1
     * @param rawSteer driver steering in -1..1
     * @param dtSec tick delta in seconds
     * @param t latest telemetry packet (nullable)
     * @param telemetryFresh true when [t] is recent and raceOn != 0
     * @param enabled true when pedal assist is enabled AND SessionGuard allows assists
     * @param strength 0..1 blend between raw pedal and assist-modulated pedal
     * @param shaping mode-specific brake peak & throttle ramp/peak
     */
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
        throttleScale: Float = 1f
    ) {
        val inBrake = rawBrake.coerceIn(0f, 1f)
        val inThrottle = rawThrottle.coerceIn(0f, 1f)
        val dt = dtSec.coerceIn(0.001f, 0.1f)

        if (!enabled || !telemetryFresh || t == null || t.raceOn == 0) {
            brakeOut = inBrake
            throttleOut = inThrottle
            brakeTrimmed = false
            throttleTrimmed = false
            spinDetected = false
            understeerDetected = false
            trailBraking = false
            brakeCap = 1f
            throttleCap = 1f
            shapedThrottle = inThrottle
            hasPrevBeta = false
            betaDot = 0f
            return
        }

        val speed = t.speed
        val steerNorm = if (abs(rawSteer) > 0.05f) rawSteer else (t.steer / 127f)
        val absSteer = abs(steerNorm).coerceIn(0f, 1f)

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
            val isF1 = t.game == GameKind.F1
            val spinBetaMin = if (isF1) 0.24f else 0.18f
            val spinYawMin = if (isF1) 0.55f else 0.45f
            val spinningOut = abs(beta) > spinBetaMin && (beta * betaDot > 0f) && abs(t.angVelY) > spinYawMin
            spinDetected = spinningOut
        } else {
            hasPrevBeta = false
            betaDot = 0f
            spinDetected = false
        }

        // ---- 2. Trail-braking & understeer detection ----
        val frontSlipAng = max(abs(t.slipFL), abs(t.slipFR))
        val rearSlipAng = max(abs(t.slipRL), abs(t.slipRR))
        val frontCombined = max(t.combinedFL, t.combinedFR)
        val rearCombined = max(t.combinedRL, t.combinedRR)

        val isTrailBraking = inBrake > 0.05f && (absSteer > 0.15f || abs(t.accX) > 3.5f || frontSlipAng > 0.18f)
        trailBraking = isTrailBraking

        val isUndersteer = speed > 8f && absSteer > 0.18f &&
            frontCombined > 1.05f && (frontSlipAng > rearSlipAng + 0.10f)
        understeerDetected = isUndersteer

        // ---- 3. Brake-lock prevention ----
        var targetBrakeCap = 1f
        if (inBrake > 0.05f && speed > 5f) {
            val lockThresh = if (t.game == GameKind.F1) {
                if (isTrailBraking) -0.16f else -0.22f
            } else {
                if (isTrailBraking) -0.11f else -0.16f
            }
            val minRatio = min(min(t.ratioFL, t.ratioFR), min(t.ratioRL, t.ratioRR))
            val minWheelSpd = min(
                min(abs(t.wheelSpeedFL), abs(t.wheelSpeedFR)),
                min(abs(t.wheelSpeedRL), abs(t.wheelSpeedRR))
            )
            // Full wheel lock at speed (wheel speed near 0 while car > 10 m/s)
            val fullLock = speed > 10f && minWheelSpd < 1.5f &&
                (t.wheelSpeedFL != 0f || t.wheelSpeedFR != 0f || t.wheelSpeedRL != 0f || t.wheelSpeedRR != 0f)

            if (fullLock) {
                targetBrakeCap = min(targetBrakeCap, 0.55f)
            } else if (minRatio < lockThresh) {
                val excess = (lockThresh - minRatio).coerceIn(0f, 0.6f)
                targetBrakeCap = min(targetBrakeCap, (1f - excess * 1.4f).coerceIn(0.45f, 0.96f))
            }

            if (isTrailBraking && frontCombined > 1.08f) {
                val scrub = (frontCombined - 1.08f).coerceIn(0f, 0.5f)
                targetBrakeCap = min(targetBrakeCap, (1f - scrub * 0.5f).coerceIn(0.65f, 0.95f))
            }
            if (isUndersteer) {
                targetBrakeCap = min(targetBrakeCap, 0.85f)
            }
        }
        // Fast attack when locking, smooth release when grip returns
        val brakeRate = if (targetBrakeCap < brakeCap) 28f else 8f
        brakeCap += (targetBrakeCap - brakeCap) * min(1f, brakeRate * dt)

        // ---- 4. Throttle traction control, spin management & understeer trim ----
        var targetThrottleCap = 1f
        if (inThrottle > 0.05f && speed > 3f) {
            val rearSlip = max(t.ratioRL, t.ratioRR)
            val tcThresh = if (t.game == GameKind.F1) 0.22f else 0.12f
            if (rearSlip > tcThresh) {
                val excess = (rearSlip - tcThresh).coerceIn(0f, 0.6f)
                targetThrottleCap = min(targetThrottleCap, (1f - excess * 1.3f).coerceIn(0.35f, 0.96f))
            }
            if (rearCombined > 1.05f) {
                val excess = (rearCombined - 1.05f).coerceIn(0f, 0.6f)
                targetThrottleCap = min(targetThrottleCap, (1f - excess * 0.7f).coerceIn(0.45f, 0.96f))
            }
            if (spinDetected) {
                val severity = ((abs(prevBeta) - 0.18f) * 1.8f + abs(betaDot) * 0.35f).coerceIn(0.2f, 0.85f)
                targetThrottleCap = min(targetThrottleCap, (1f - severity).coerceIn(0.15f, 0.60f))
            }
            if (isUndersteer) {
                val scrub = (frontCombined - 1.05f).coerceIn(0.05f, 0.45f)
                targetThrottleCap = min(targetThrottleCap, (1f - scrub * 0.45f).coerceIn(0.75f, 0.92f))
            }
        }
        val throttleRate = if (targetThrottleCap < throttleCap) 24f else 7f
        throttleCap += (targetThrottleCap - throttleCap) * min(1f, throttleRate * dt)

        // ---- 5. Blend with strength & apply Section 4 mode shaping ----
        val s = strength.coerceIn(0f, 1f)
        val bScale = brakeScale.coerceIn(0f, 1.5f)
        val tScale = throttleScale.coerceIn(0f, 1.5f)
        val effBrakeCap = (1f - (1f - brakeCap) * bScale).coerceIn(0.25f, 1f)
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
