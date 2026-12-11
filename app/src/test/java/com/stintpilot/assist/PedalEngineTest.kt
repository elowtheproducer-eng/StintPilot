package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PedalEngineTest {
    private fun baseTelemetry(speed: Float = 35f): ForzaTelemetry = ForzaTelemetry().apply {
        raceOn = 1
        game = GameKind.FORZA_MOTORSPORT
        this.speed = speed
        vz = speed
        vx = 0f
        wheelSpeedFL = 100f
        wheelSpeedFR = 100f
        wheelSpeedRL = 100f
        wheelSpeedRR = 100f
        seq = 1L
    }

    @Test
    fun disabledOrStalePassesThroughUnchanged() {
        val eng = PedalEngine()
        val t = baseTelemetry().apply { ratioFL = -0.8f; ratioRL = 0.8f }
        eng.tick(0.9f, 0.85f, 0f, 0.008f, t, telemetryFresh = true, enabled = false)
        assertEquals(0.9f, eng.brakeOut, 1e-5f)
        assertEquals(0.85f, eng.throttleOut, 1e-5f)
        assertFalse(eng.brakeTrimmed)
        assertFalse(eng.throttleTrimmed)

        eng.tick(0.9f, 0.85f, 0f, 0.008f, t, telemetryFresh = false, enabled = true)
        assertEquals(0.9f, eng.brakeOut, 1e-5f)
        assertEquals(0.85f, eng.throttleOut, 1e-5f)
    }

    @Test
    fun brakeLockPreventionTrimsLockingWheelAtSpeed() {
        val eng = PedalEngine()
        val t = baseTelemetry(40f).apply { ratioFL = -0.40f }
        for (i in 1..20) {
            t.seq = i.toLong()
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue(eng.brakeOut < 0.85f)
        assertTrue(eng.brakeOut > 0.40f) // surgical modulation, never cuts brakes to 0
    }

    @Test
    fun fullWheelLockAtSpeedTriggersBrakeModulation() {
        val eng = PedalEngine()
        val t = baseTelemetry(25f).apply { wheelSpeedFL = 0.2f }
        for (i in 1..15) {
            t.seq = i.toLong()
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue(eng.brakeOut < 0.80f)
    }

    @Test
    fun trailBrakingTightensLockThreshold() {
        val straight = PedalEngine()
        val trail = PedalEngine()
        val t = baseTelemetry(30f).apply {
            ratioFL = -0.135f // between -0.11 (trail) and -0.16 (straight)
            combinedFL = 1.15f
        }
        for (i in 1..20) {
            t.seq = i.toLong()
            straight.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true)
            trail.tick(1.0f, 0f, 0.4f, 0.008f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(trail.trailBraking)
        assertFalse(straight.trailBraking)
        assertTrue(trail.brakeOut < straight.brakeOut)
    }

    @Test
    fun rearWheelspinTrimsThrottleWithoutCuttingToZero() {
        val eng = PedalEngine()
        val t = baseTelemetry(25f).apply {
            ratioRL = 0.38f
            combinedRL = 1.25f
        }
        for (i in 1..20) {
            t.seq = i.toLong()
            eng.tick(0f, 1.0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(eng.throttleTrimmed)
        assertTrue(eng.throttleOut in 0.30f..0.85f)
    }

    @Test
    fun spinDetectionCapsThrottleWhenSlideIsGrowing() {
        val eng = PedalEngine()
        val t = baseTelemetry(30f).apply {
            angVelY = 1.2f
        }
        // Growing body slip angle: beta increases from ~0.20 rad to ~0.35 rad
        for (i in 1..15) {
            t.seq = i.toLong()
            t.vz = 28f
            t.vx = 5.5f + i * 0.35f
            eng.tick(0f, 1.0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(eng.spinDetected)
        assertTrue(eng.throttleOut < 0.70f)
    }

    @Test
    fun understeerDetectedFromFrontVsRearSlipTrimsThrottle() {
        val eng = PedalEngine()
        val t = baseTelemetry(25f).apply {
            combinedFL = 1.30f
            slipFL = 0.45f
            slipRL = 0.12f
        }
        for (i in 1..20) {
            t.seq = i.toLong()
            eng.tick(0f, 1.0f, 0.6f, 0.008f, t, telemetryFresh = true, enabled = true)
        }
        assertTrue(eng.understeerDetected)
        assertTrue(eng.throttleTrimmed)
        assertTrue(eng.throttleOut < 0.95f)
    }

    @Test
    fun modeShapingCapsBrakePeakAndRampsThrottleUpwardOnly() {
        val eng = PedalEngine()
        val t = baseTelemetry(30f)
        // Tire Save: brakePeakMult = 0.92, throttleRampPerSec = 3.5, throttlePeakMult = 0.96
        eng.tick(1.0f, 0f, 0f, 0.01f, t, telemetryFresh = true, enabled = true, shaping = PedalShaping.TIRE_SAVE)
        assertEquals(0.92f, eng.brakeOut, 1e-4f)

        // Sudden 100% throttle stab ramps up gradually at 3.5/s -> ~0.035 after 10ms
        t.seq = 2L
        eng.tick(0f, 1.0f, 0f, 0.01f, t, telemetryFresh = true, enabled = true, shaping = PedalShaping.TIRE_SAVE)
        assertTrue(eng.throttleOut < 0.10f)

        // On a clean straight, TIRE_SAVE does not nerf top speed (reaches 1.00)
        for (i in 3..60) {
            t.seq = i.toLong()
            eng.tick(0f, 1.0f, 0f, 0.01f, t, telemetryFresh = true, enabled = true, shaping = PedalShaping.TIRE_SAVE)
        }
        assertEquals(1.00f, eng.throttleOut, 1e-3f)

        // In a loaded corner, TIRE_SAVE caps peak throttle at 0.96
        t.accX = 8.0f
        for (i in 61..80) {
            t.seq = i.toLong()
            eng.tick(0f, 1.0f, 0.3f, 0.01f, t, telemetryFresh = true, enabled = true, shaping = PedalShaping.TIRE_SAVE)
        }
        assertEquals(0.96f, eng.throttleOut, 1e-3f)
        t.accX = 0f

        // Lifting off throttle is always instant (no ramp down delay)
        t.seq = 81L
        eng.tick(0f, 0f, 0f, 0.01f, t, telemetryFresh = true, enabled = true, shaping = PedalShaping.TIRE_SAVE)
        assertEquals(0f, eng.throttleOut, 1e-5f)
    }

    @Test
    fun f1StraightLineDoesNotCutThrottleOnKerbOrBump() {
        val eng = PedalEngine()
        val t = baseTelemetry(75f).apply {
            game = GameKind.F1
            gear = 7
            accX = 2.0f
            slipRL = 0.25f
            slipRR = 0.25f
            ratioRL = 0.14f
            ratioRR = 0.14f
        }
        for (i in 1..20) {
            t.seq = i.toLong()
            eng.tick(0f, 1.0f, 0.02f, 0.008f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertFalse("Straight-line F1 should not trim throttle on minor bump", eng.throttleTrimmed)
        assertEquals(1.0f, eng.throttleOut, 1e-4f)
    }

    @Test
    fun f1FullLockDropsBrakeAggressivelyToUnlock() {
        val eng = PedalEngine()
        val t = baseTelemetry(45f).apply {
            game = GameKind.F1
            wheelSpeedFR = 0f
            ratioFR = -1.0f
        }
        for (i in 1..15) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 8
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue("Expected aggressive unlock < 0.55, got ${eng.brakeOut}", eng.brakeOut < 0.55f)
    }

    @Test
    fun f1MildLockModulatesProportionallyInsteadOfDumpingHalfBrake() {
        val eng = PedalEngine()
        val t = baseTelemetry(45f).apply {
            game = GameKind.F1
            wheelSpeedFL = 27f // ratio = 0.60 (< 0.70 threshold, mild lock)
            wheelSpeedFR = 45f; wheelSpeedRL = 45f; wheelSpeedRR = 45f
        }
        for (i in 1..15) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 8
            eng.tick(1.0f, 0f, 0f, 0.008f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(eng.brakeTrimmed)
        assertTrue("Expected surgical mild lock trim > 0.70, got ${eng.brakeOut}", eng.brakeOut > 0.70f && eng.brakeOut < 0.95f)
    }

    @Test
    fun f1TrailBrakeAndThrottleUndersteerTrimFrontWashout() {
        val eng = PedalEngine()
        val t = baseTelemetry(40f).apply {
            game = GameKind.F1
            wheelSpeedFL = 40f; wheelSpeedFR = 40f; wheelSpeedRL = 40f; wheelSpeedRR = 40f
            slipFL = 0.40f; slipFR = 0.40f
            slipRL = 0.10f; slipRR = 0.10f
            accX = 12f
        }
        for (i in 1..10) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 10
            eng.tick(0.90f, 0f, 0.5f, 0.010f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(eng.trailBraking)
        assertTrue(eng.understeerDetected)
        assertEquals(TrimCause.BRAKE_UNDERSTEER, eng.brakeTrimCause)
        assertTrue(eng.brakeOut in 0.75f..0.88f)

        eng.reset()
        for (i in 11..20) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 10
            eng.tick(0f, 1.0f, 0.5f, 0.010f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(eng.understeerDetected)
        assertEquals(TrimCause.THR_UNDERSTEER, eng.throttleTrimCause)
        assertTrue(eng.throttleOut in 0.80f..0.95f)
    }

    @Test
    fun f1SpinCatchScalesWithSlideSeverity() {
        val mild = PedalEngine()
        val severe = PedalEngine()
        val tMild = baseTelemetry(35f).apply {
            game = GameKind.F1; angVelY = 0.8f
        }
        val tSev = baseTelemetry(35f).apply {
            game = GameKind.F1; angVelY = 1.8f
        }
        for (i in 1..15) {
            tMild.seq = i.toLong(); tMild.timestampMs = 1000 + i * 16
            tMild.vz = 34f; tMild.vx = 5.6f + i * 0.06f // ~10 deg gentle drift
            mild.tick(0f, 1.0f, 0f, 0.016f, tMild, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)

            tSev.seq = i.toLong(); tSev.timestampMs = 1000 + i * 16
            tSev.vz = 30f; tSev.vx = 8.0f + i * 0.45f // ~25+ deg fast snap
            severe.tick(0f, 1.0f, 0f, 0.016f, tSev, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA)
        }
        assertTrue(mild.spinDetected && severe.spinDetected)
        assertTrue("Mild slide should trim less than severe snap: mild=${mild.throttleOut}, severe=${severe.throttleOut}",
            mild.throttleOut > severe.throttleOut + 0.10f)
    }
}
