package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrakeCeilingTest {
    private fun telem(speed: Float = 50f, seq: Long = 1L): ForzaTelemetry = ForzaTelemetry().apply {
        raceOn = 1
        game = GameKind.F1
        this.speed = speed
        vz = speed
        wheelSpeedFL = speed
        wheelSpeedFR = speed
        wheelSpeedRL = speed
        wheelSpeedRR = speed
        this.seq = seq
    }

    @Test
    fun capIsLearnedFromSimulatedLockSeriesAndSingleZeroPacketIsIgnored() {
        val eng = PedalEngine()
        val ceiling = BrakeCeiling()
        val t = telem(speed = 50f)

        // Single stray zero wheel-speed packet -> must NOT clamp or learn
        t.seq = 1L
        t.wheelSpeedFL = 0f
        eng.tick(0.90f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        assertFalse(eng.confirmedLock)
        assertFalse(eng.brakeTrimmed)
        assertEquals(1.0f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 50f), 1e-5f)

        // Next packet is clean -> streak resets
        t.seq = 2L
        t.wheelSpeedFL = 50f
        eng.tick(0.90f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        assertFalse(eng.confirmedLock)

        // 3 consecutive fresh lock packets -> confirmed lock + learns down to 0.90 - 0.04 = 0.86
        for (i in 3L..5L) {
            t.seq = i
            t.wheelSpeedFL = 0f
            eng.tick(0.90f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        }
        assertTrue(eng.confirmedLock)
        assertEquals(0.86f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 50f), 1e-4f)
    }

    @Test
    fun doesNotLearnWhileLatencyIsUnknown() {
        val eng = PedalEngine()
        val ceiling = BrakeCeiling()
        val t = telem(speed = 50f)
        for (i in 1L..5L) {
            t.seq = i
            t.wheelSpeedFL = 0f
            eng.tick(
                0.90f, 0f, 0f, 0.016f, t,
                telemetryFresh = true, enabled = true,
                category = CarCategory.FORMULA,
                dataAgeOk = true, latencyMs = -1,
                brakeCeiling = ceiling
            )
        }
        assertTrue(eng.confirmedLock)
        assertEquals(1.0f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 50f), 1e-5f)
    }

    @Test
    fun learnsUsingSpeedAndTimeFromFirstLockPacket() {
        val eng = PedalEngine()
        val ceiling = BrakeCeiling()
        val lat = LatencyEstimator()
        lat.recordSent(100_000_000L, 0.92f, 0f) // sent brake at first lock start - latencyMs
        lat.recordSent(132_000_000L, 0.65f, 0f) // sent brake at third lock packet - latencyMs

        // Packet 1 (first lock): speed = 65 m/s, nowNs = 140 ms (140 - 40 = 100 ms -> 0.92f)
        val t1 = telem(speed = 65f, seq = 1L).apply { wheelSpeedFL = 0f }
        eng.tick(0.65f, 0f, 0f, 0.016f, t1, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, nowNs = 140_000_000L, latencyEstimator = lat, brakeCeiling = ceiling)

        // Packet 2
        val t2 = telem(speed = 55f, seq = 2L).apply { wheelSpeedFL = 0f }
        eng.tick(0.65f, 0f, 0f, 0.016f, t2, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, nowNs = 156_000_000L, latencyEstimator = lat, brakeCeiling = ceiling)

        // Packet 3 (confirmed lock): speed = 45 m/s, nowNs = 172 ms
        val t3 = telem(speed = 45f, seq = 3L).apply { wheelSpeedFL = 0f }
        eng.tick(0.65f, 0f, 0f, 0.016f, t3, telemetryFresh = true, enabled = true, category = CarCategory.FORMULA, latencyMs = 40, nowNs = 172_000_000L, latencyEstimator = lat, brakeCeiling = ceiling)

        assertTrue(eng.confirmedLock)
        // Must learn 0.92 - 0.04 = 0.88 at 65 m/s bin, NOT 0.65 - 0.04 = 0.61
        assertEquals(0.88f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 65f), 1e-4f)
    }

    @Test
    fun pedalEngineUsesMaxOfLatencyAndQueueGrowthFor400MsCutoff() {
        val eng = PedalEngine()
        val t = telem(speed = 50f, seq = 1L).apply { ratioFL = -0.6f; ratioRL = 0.6f }
        eng.tick(
            rawBrake = 0.95f, rawThrottle = 0.85f, rawSteer = 0f,
            dtSec = 0.008f, t = t, telemetryFresh = true, enabled = true,
            dataAgeOk = false, latencyMs = 50, queueGrowthMs = 450
        )
        assertEquals(0.95f, eng.brakeOut, 1e-5f)
        assertEquals(0.85f, eng.throttleOut, 1e-5f)
        assertFalse(eng.brakeTrimmed)
        assertFalse(eng.throttleTrimmed)
    }

    @Test
    fun noLearningHappensOnStaleData() {
        val eng = PedalEngine()
        val ceiling = BrakeCeiling()
        val t = telem(speed = 50f)
        for (i in 1L..5L) {
            t.seq = i
            t.wheelSpeedFL = 0f
            eng.tick(
                0.90f, 0f, 0f, 0.016f, t,
                telemetryFresh = true, enabled = true,
                category = CarCategory.FORMULA,
                dataAgeOk = false, latencyMs = 200,
                brakeCeiling = ceiling
            )
        }
        assertEquals(1.0f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 50f), 1e-5f)
    }

    @Test
    fun aeroCurveStaysMonotoneAndLearningUpIsBounded() {
        val ceiling = BrakeCeiling()
        // Lock at 70 m/s lowers cap to 0.76 -> lower speed bins for FORMULA must also drop to <= 0.76
        ceiling.onConfirmedLock(GameKind.F1, CarCategory.FORMULA, 70f, 0.80f)
        assertEquals(0.76f, ceiling.cap(GameKind.F1, CarCategory.FORMULA, 70f), 1e-4f)
        assertTrue(ceiling.cap(GameKind.F1, CarCategory.FORMULA, 30f) <= 0.76f + 1e-4f)

        // Learning up at 30 m/s is bounded by 70 m/s bin (and overall <= 1.0, >= 0.35)
        for (step in 0 until 250) {
            ceiling.onCleanBraking(GameKind.F1, CarCategory.FORMULA, 30f, 0.95f, 0.05f)
        }
        assertTrue(ceiling.cap(GameKind.F1, CarCategory.FORMULA, 30f) <= ceiling.cap(GameKind.F1, CarCategory.FORMULA, 70f) + 1e-4f)

        // Floor bound at 0.35
        ceiling.onConfirmedLock(GameKind.F1, CarCategory.GT, 40f, 0.10f)
        assertEquals(BrakeCeiling.MIN_CAP, ceiling.cap(GameKind.F1, CarCategory.GT, 40f), 1e-5f)
    }

    @Test
    fun brakeAssistScaleControlsOffsetFromLearnedCap() {
        val ceiling = BrakeCeiling()
        ceiling.onConfirmedLock(GameKind.F1, CarCategory.FORMULA, 50f, 0.84f) // cap = 0.80

        val t = telem(speed = 50f, seq = 1L)
        val eng = PedalEngine()

        // scale = 0 -> off (1.0)
        eng.tick(1.0f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, brakeScale = 0f, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        assertEquals(1.0f, eng.brakeOut, 1e-4f)

        // scale = 1 -> at cap (0.80)
        t.seq = 2L
        eng.tick(1.0f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, brakeScale = 1f, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        assertEquals(0.80f, eng.brakeOut, 1e-4f)

        // scale = 1.5 -> 0.04 under cap (0.76)
        t.seq = 3L
        eng.tick(1.0f, 0f, 0f, 0.016f, t, telemetryFresh = true, enabled = true, brakeScale = 1.5f, category = CarCategory.FORMULA, latencyMs = 40, brakeCeiling = ceiling)
        assertEquals(0.76f, eng.brakeOut, 1e-4f)
    }
}
