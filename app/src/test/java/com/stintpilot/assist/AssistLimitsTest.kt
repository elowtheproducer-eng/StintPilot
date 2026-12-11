package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistLimitsTest {
    private fun f1Tel(speed: Float = 50f): ForzaTelemetry = ForzaTelemetry().apply {
        game = GameKind.F1
        raceOn = 1
        this.speed = speed
        vz = speed
        wheelSpeedFL = speed
        wheelSpeedFR = speed
        wheelSpeedRL = speed
        wheelSpeedRR = speed
        seq = 1L
        timestampMs = 1000
    }

    @Test
    fun f1CausesFirePastLimitAndNotAtOrBelowAndDisabledIsPassthrough() {
        val table = AssistLimitTable()
        val eng = PedalEngine()

        // 1. BRAKE_MAX_PRESSURE
        val defF1 = table.get(GameKind.F1, CarCategory.FORMULA)
        table.set(GameKind.F1, CarCategory.FORMULA, defF1.copy(brakeMaxPressureEnabled = true, brakeMaxPressure = 0.80f))
        val t = f1Tel(50f)
        eng.tick(0.80f, 0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.NONE, eng.brakeTrimCause)
        assertEquals(0.80f, eng.brakeOut, 1e-4f)

        t.seq++; t.timestampMs += 16
        eng.tick(0.95f, 0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.BRAKE_MAX_PRESSURE, eng.brakeTrimCause)
        assertEquals(0.80f, eng.brakeOut, 1e-4f)

        table.set(GameKind.F1, CarCategory.FORMULA, defF1.copy(brakeMaxPressureEnabled = false, brakeMaxPressure = 0.80f))
        t.seq++; t.timestampMs += 16
        eng.tick(0.95f, 0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.NONE, eng.brakeTrimCause)
        assertEquals(0.95f, eng.brakeOut, 1e-4f)

        // 2. THR_LATERAL (bands: <30: 27, 30..<50: 41, >=50: 45)
        eng.reset()
        table.set(GameKind.F1, CarCategory.FORMULA, defF1.copy(lateralEnabled = true))
        t.speed = 40f; t.vz = 40f; t.accX = 41.0f // at limit -> no trim
        t.seq++; t.timestampMs += 16
        eng.tick(0f, 1.0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.NONE, eng.throttleTrimCause)

        t.accX = 46.0f // past limit -> THR_LATERAL
        t.seq++; t.timestampMs += 16
        eng.tick(0f, 1.0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.THR_LATERAL, eng.throttleTrimCause)
        assertTrue(eng.throttleOut < 1.0f)

        table.set(GameKind.F1, CarCategory.FORMULA, defF1.copy(lateralEnabled = false))
        eng.reset()
        t.seq++; t.timestampMs += 16
        eng.tick(0f, 1.0f, 0f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        assertEquals(TrimCause.NONE, eng.throttleTrimCause)
        assertEquals(1.0f, eng.throttleOut, 1e-4f)
    }

    @Test
    fun f1NeverFiresBrakeSpinAndDetectsUndersteerOnFrontWashout() {
        val table = AssistLimitTable()
        val eng = PedalEngine()
        val t = f1Tel(45f).apply {
            angVelY = 1.5f
            slipFL = 0.60f; slipFR = 0.60f
            slipRL = 0.05f; slipRR = 0.05f
            combinedFL = 1.5f; combinedFR = 1.5f
        }
        for (i in 1..10) {
            t.seq = i.toLong()
            t.timestampMs = 1000 + i * 16
            t.vx = 5f + i * 0.5f
            eng.tick(0.90f, 0f, 0.8f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
            assertFalse(eng.brakeTrimCause == TrimCause.BRAKE_SPIN)
        }
        assertEquals(TrimCause.BRAKE_UNDERSTEER, eng.brakeTrimCause)

        eng.reset()
        t.vx = 0f; t.angVelY = 0f
        for (i in 1..10) {
            t.seq = 100L + i
            t.timestampMs = 2000 + i * 16
            eng.tick(0f, 1.0f, 0.8f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        }
        assertEquals(TrimCause.THR_UNDERSTEER, eng.throttleTrimCause)

        // Clean balanced cornering does not trigger understeer trim
        eng.reset()
        t.slipRL = 0.58f; t.slipRR = 0.58f
        for (i in 1..10) {
            t.seq = 200L + i
            t.timestampMs = 3000 + i * 16
            eng.tick(0f, 1.0f, 0.8f, 0.016f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
            assertFalse(eng.throttleTrimCause == TrimCause.THR_UNDERSTEER)
        }
    }

    @Test
    fun perGameIsolationUnknownPassthroughAndMissingF1WheelData() {
        val table = AssistLimitTable()
        val origF1 = table.get(GameKind.F1, CarCategory.FORMULA)
        val origFm = table.get(GameKind.FORZA_MOTORSPORT, CarCategory.GT)
        table.set(GameKind.F1, CarCategory.FORMULA, origF1.copy(lockWheelSpeedRatio = 0.85f))
        assertEquals(0.85f, table.get(GameKind.F1, CarCategory.FORMULA).lockWheelSpeedRatio, 1e-5f)
        assertEquals(origFm.lockWheelSpeedRatio, table.get(GameKind.FORZA_MOTORSPORT, CarCategory.GT).lockWheelSpeedRatio, 1e-5f)

        // UNKNOWN is passthrough
        val eng = PedalEngine()
        val tUnk = f1Tel(50f).apply {
            game = GameKind.UNKNOWN
            wheelSpeedFL = 0f
            ratioFL = -0.9f
            ratioRL = 0.9f
        }
        eng.tick(1.0f, 1.0f, 0f, 0.016f, tUnk, true, true, limitsTable = table)
        assertEquals(1.0f, eng.brakeOut, 1e-5f)
        assertEquals(1.0f, eng.throttleOut, 1e-5f)
        assertEquals(TrimCause.NONE, eng.brakeTrimCause)

        // Missing F1 wheel speeds = passthrough, never falls back to Forza slip ratio
        eng.reset()
        val tNoWheels = f1Tel(50f).apply {
            wheelSpeedFL = 0f; wheelSpeedFR = 0f; wheelSpeedRL = 0f; wheelSpeedRR = 0f
            ratioFL = -0.80f
        }
        for (i in 1..10) {
            tNoWheels.seq = i.toLong()
            tNoWheels.timestampMs = 1000 + i * 20
            eng.tick(1.0f, 0f, 0f, 0.020f, tNoWheels, true, true, category = CarCategory.FORMULA, limitsTable = table)
        }
        assertEquals(1.0f, eng.brakeOut, 1e-5f)
        assertEquals(TrimCause.NONE, eng.brakeTrimCause)
    }

    @Test
    fun burstDelivery200MsLockGivesSameDecisionAs16MsDelivery() {
        val table = AssistLimitTable()
        val engDense = PedalEngine()
        val engBurst = PedalEngine()
        val t = f1Tel(50f).apply { wheelSpeedFL = 20f }

        // Dense: every 16.7 ms for 200 ms (12 samples)
        for (i in 0..12) {
            t.seq = (i + 1).toLong()
            t.timestampMs = 1000 + (i * 16.7f).toInt()
            engDense.tick(1.0f, 0f, 0f, 0.0167f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        }

        // Burst: every 4th sample (~67 ms steps) over 200 ms
        for (i in 0..12 step 4) {
            t.seq = (i + 1).toLong()
            t.timestampMs = 1000 + (i * 16.7f).toInt()
            engBurst.tick(1.0f, 0f, 0f, 0.050f, t, true, true, category = CarCategory.FORMULA, limitsTable = table)
        }

        assertEquals(TrimCause.BRAKE_LOCK, engDense.brakeTrimCause)
        assertEquals(TrimCause.BRAKE_LOCK, engBurst.brakeTrimCause)
        assertEquals(engDense.brakeOut, engBurst.brakeOut, 1e-3f)
    }
}
