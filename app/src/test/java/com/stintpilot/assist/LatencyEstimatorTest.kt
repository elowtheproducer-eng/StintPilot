package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyEstimatorTest {
    private fun runStream(
        est: LatencyEstimator,
        startMs: Int,
        endMs: Int,
        lagMs: Int,
        q: ArrayDeque<Pair<Int, Float>>,
        pedalAtMs: (Int) -> Float,
        echoSourceAtMs: ((Int) -> Float)? = null,
        raceOnAtMs: (Int) -> Int = { 1 }
    ): Int {
        var maxOps = 0
        for (tMs in startMs until endMs step 4) {
            val sent = pedalAtMs(tMs)
            est.recordSent(tMs * 1_000_000L, sent, 0f)
            val echoVal = echoSourceAtMs?.invoke(tMs) ?: sent
            q.addLast((tMs + lagMs) to echoVal)
            if (tMs % 16 == 0) {
                var ev = 0f
                while (q.isNotEmpty() && q.first().first <= tMs) {
                    ev = q.removeFirst().second
                }
                est.onPacket(tMs * 1_000_000L, tMs, ev, 0f, raceOnAtMs(tMs))
            } else {
                est.updateDataAge(tMs * 1_000_000L)
            }
            if (est.lastSearchOps > maxOps) maxOps = est.lastSearchOps
        }
        return maxOps
    }

    private fun simulateLagMs(lagMs: Int): Int {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 8000,
            lagMs = lagMs,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 1000) in 200 until 600) 0.9f else 0f }
        )
        assertTrue(est.confident)
        return est.latencyMs
    }

    @Test
    fun syntheticEchoEstimatesZeroEightyFiveHundredAndFiveThousandMs() {
        assertTrue(abs(simulateLagMs(0) - 0) <= 20)
        assertTrue(abs(simulateLagMs(80) - 80) <= 20)
        assertTrue(abs(simulateLagMs(500) - 500) <= 20)
        assertTrue(abs(simulateLagMs(5000) - 5000) <= 20)
    }

    @Test
    fun incrementalSearchBoundsWorkPerUpdateDataAgeCall() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        val maxOps = runStream(
            est = est,
            startMs = 0,
            endMs = 4000,
            lagMs = 500,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 1000) in 200 until 600) 0.9f else 0f }
        )
        assertTrue(est.confident)
        assertTrue(abs(est.latencyMs - 500) <= 20)
        val bound = LatencyEstimator.MAX_LAGS_PER_CALL * LatencyEstimator.WINDOW_BINS
        assertTrue("Expected ops <= $bound per tick, got $maxOps", maxOps in 1..bound)
    }

    @Test
    fun hysteresisPausesAbove150AndRecoversAfterTwoSecondsUnder100() {
        val est = LatencyEstimator()
        assertTrue(est.dataAgeOk) // unknown latency keeps assists active

        // 200 ms lag at 250 Hz sent / 60 Hz packets -> pauses
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 2000,
            lagMs = 200,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 1000) in 200 until 600) 0.9f else 0f }
        )
        assertTrue("Expected ~200 ms, got ${est.latencyMs}", abs(est.latencyMs - 200) <= 20)
        assertFalse(est.dataAgeOk)

        // Drop latency to 40 ms for 1.0 s -> lag drops < 100 ms, but < 2.0 s elapsed so still paused
        q.clear()
        runStream(
            est = est,
            startMs = 2000,
            endMs = 3000,
            lagMs = 40,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 600) in 100 until 400) 0.9f else 0f }
        )
        assertTrue("Expected < 100 ms, got ${est.latencyMs}", est.latencyMs in 0..99)
        assertFalse(est.dataAgeOk)

        // Continue under 100 ms past 2.0 s total -> unpauses
        runStream(
            est = est,
            startMs = 3000,
            endMs = 5500,
            lagMs = 40,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 600) in 100 until 400) 0.9f else 0f }
        )
        assertTrue("Expected < 100 ms, got ${est.latencyMs}", est.latencyMs in 0..99)
        assertTrue(est.dataAgeOk)
    }

    @Test
    fun growingClockGapDetectsQueueAndPausesAssists() {
        val est = LatencyEstimator()
        est.onPacket(1_000_000_000L, 100, 0f, 0f)
        assertEquals(0, est.queueGrowthMs)
        assertTrue(est.dataAgeOk)

        // Arrival advances by 300 ms while game clock advances by only 50 ms -> 250 ms queue growth
        est.onPacket(1_300_000_000L, 150, 0f, 0f)
        assertEquals(250, est.queueGrowthMs)
        assertFalse(est.dataAgeOk)
    }

    @Test
    fun gamePauseAndPacketBreakResetQueueGrowthBaseline() {
        val est = LatencyEstimator()
        est.onPacket(1_000_000_000L, 1000, 0f, 0f)
        // Game pauses (gameTimeMs frozen at 1000) while packets still arrive over 500 ms
        est.onPacket(1_150_000_000L, 1000, 0f, 0f)
        est.onPacket(1_400_000_000L, 1000, 0f, 0f)
        assertEquals(0, est.queueGrowthMs)
        est.onPacket(1_500_000_000L, 1100, 0f, 0f)
        assertEquals(0, est.queueGrowthMs)

        // Packet break > 5 s (menu / alt-tab) also resets baseline
        est.onPacket(7_000_000_000L, 1200, 0f, 0f)
        assertEquals(0, est.queueGrowthMs)
        assertTrue(est.dataAgeOk)
    }

    @Test
    fun slowClockDriftDoesNotBuildIntoFalsePauseWhileRealQueueGrowthDoes() {
        val est = LatencyEstimator()
        // 100 ppm clock drift: over 3600 seconds, arrivalNs gains 360 ms vs gameTimeMs (0.1 ms/s)
        var tNs = 1_000_000_000L
        var gameMs = 1000
        for (sec in 0..3600) {
            val driftNs = sec * 100_000L // +0.1 ms per second
            est.onPacket(tNs + driftNs, gameMs, 0f, 0f)
            assertTrue("Drift at sec $sec should not pause", est.dataAgeOk)
            tNs += 1_000_000_000L
            gameMs += 1000
        }
        assertTrue(est.queueGrowthMs < 80)

        // Now a real 250 ms queue spike occurs in 1 second -> must still detect and pause
        est.onPacket(tNs + 360_100_000L + 250_000_000L, gameMs, 0f, 0f)
        assertTrue(est.queueGrowthMs >= 200)
        assertFalse(est.dataAgeOk)
    }

    @Test
    fun unechoed200MsTapFollowedBy80MsLagReadsAbout80WithinTwoPresses() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 2800,
            lagMs = 80,
            q = q,
            pedalAtMs = { tMs ->
                when {
                    tMs in 100 until 300 -> 0.9f // unechoed 200 ms tap
                    tMs in 1000 until 1400 -> 0.9f // press 1
                    tMs in 2000 until 2400 -> 0.9f // press 2
                    else -> 0f
                }
            },
            echoSourceAtMs = { tMs ->
                when {
                    tMs in 1000 until 1400 -> 0.9f
                    tMs in 2000 until 2400 -> 0.9f
                    else -> 0f
                }
            }
        )
        assertTrue("Expected ~80 ms, got ${est.latencyMs}", abs(est.latencyMs - 80) <= 20)
    }

    @Test
    fun shortBounceTapUnder40MsIsIgnoredAndRaceOnZeroClearsPendingEdges() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 2600,
            lagMs = 80,
            q = q,
            pedalAtMs = { tMs ->
                when {
                    tMs in 100 until 120 -> 0.9f // 20 ms bounce tap (unechoed)
                    tMs in 300 until 500 -> 0.9f // during raceOn=0
                    tMs in 1000 until 1400 -> 0.9f // press 1
                    tMs in 1800 until 2200 -> 0.9f // press 2
                    else -> 0f
                }
            },
            echoSourceAtMs = { tMs ->
                when {
                    tMs in 1000 until 1400 -> 0.9f
                    tMs in 1800 until 2200 -> 0.9f
                    else -> 0f
                }
            },
            raceOnAtMs = { tMs -> if (tMs in 300 until 550) 0 else 1 }
        )
        assertTrue("Expected ~80 ms, got ${est.latencyMs}", abs(est.latencyMs - 80) <= 20)
    }

    @Test
    fun periodic400MsToggleAt1000MsAnd5000MsDoesNotReportLowDelay() {
        for (trueLag in intArrayOf(1000, 5000)) {
            val est = LatencyEstimator()
            val q = ArrayDeque<Pair<Int, Float>>()
            var v = 0f
            for (tMs in 0 until 15000 step 4) {
                if (tMs % 400 == 0) v = if (v < 0.5f) 0.9f else 0f
                est.recordSent(tMs * 1_000_000L, v, 0f)
                q.addLast((tMs + trueLag) to v)
                while (q.isNotEmpty() && q.first().first <= tMs) {
                    val ev = q.removeFirst().second
                    est.onPacket(tMs * 1_000_000L, tMs, ev, 0f)
                }
            }
            assertTrue(
                "400ms toggle at true=$trueLag ms read ${est.latencyMs} ms",
                abs(est.latencyMs - trueLag) <= 100
            )
        }
    }

    @Test
    fun random200To1600MsTogglesAt5000MsReadWithin100Ms() {
        val rng = Random(42L)
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        var v = 0f
        var nextToggle = 0
        for (tMs in 0 until 20000 step 4) {
            if (tMs >= nextToggle) {
                v = if (v < 0.5f) 0.9f else 0f
                nextToggle = tMs + 200 + rng.nextInt(1401)
            }
            est.recordSent(tMs * 1_000_000L, v, 0f)
            q.addLast((tMs + 5000) to v)
            while (q.isNotEmpty() && q.first().first <= tMs) {
                val ev = q.removeFirst().second
                est.onPacket(tMs * 1_000_000L, tMs, ev, 0f)
            }
        }
        assertTrue("Expected ~5000 ms, got ${est.latencyMs}", abs(est.latencyMs - 5000) <= 100)
    }

    @Test
    fun ramping80To5000MsTracksDelayWithin100MsAtEnd() {
        val rng = Random(42L)
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        var v = 0f
        var nextToggle = 0
        for (tMs in 0 until 26000 step 4) {
            val trueLag = (80 + ((5000 - 80) * (tMs / 20000.0)).toInt()).coerceAtMost(5000)
            if (tMs >= nextToggle) {
                v = if (v < 0.5f) 0.9f else 0f
                nextToggle = tMs + 300 + rng.nextInt(501)
            }
            est.recordSent(tMs * 1_000_000L, v, 0f)
            q.addLast((tMs + trueLag) to v)
            while (q.isNotEmpty() && q.first().first <= tMs) {
                val ev = q.removeFirst().second
                est.onPacket(tMs * 1_000_000L, tMs, ev, 0f)
            }
        }
        assertTrue("Expected ~5000 ms after ramp, got ${est.latencyMs}", abs(est.latencyMs - 5000) <= 100)
    }

    @Test
    fun pedalEnginePassesThroughUnchangedWhenPaused() {
        val eng = PedalEngine()
        val t = ForzaTelemetry().apply {
            raceOn = 1
            game = GameKind.FORZA_MOTORSPORT
            speed = 40f
            vz = 40f
            ratioFL = -0.6f
            ratioRL = 0.6f
            seq = 1L
        }
        eng.tick(
            rawBrake = 0.95f,
            rawThrottle = 0.85f,
            rawSteer = 0f,
            dtSec = 0.008f,
            t = t,
            telemetryFresh = true,
            enabled = true,
            dataAgeOk = false,
            latencyMs = 500
        )
        assertEquals(0.95f, eng.brakeOut, 1e-5f)
        assertEquals(0.85f, eng.throttleOut, 1e-5f)
        assertFalse(eng.brakeTrimmed)
        assertFalse(eng.throttleTrimmed)
    }

    @Test
    fun lateEcho4960MsPausesAssistsAndGivesPassthrough() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 12000,
            lagMs = 4960,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 2000) in 200 until 900) 0.9f else 0f }
        )
        assertTrue("Expected 4900..5020, got ${est.latencyMs}", est.latencyMs in 4900..5020)
        assertFalse(est.dataAgeOk)

        val eng = PedalEngine()
        val t = ForzaTelemetry().apply {
            game = GameKind.F1
            raceOn = 1
            speed = 50f
            wheelSpeedRL = 80f
            wheelSpeedRR = 80f
            ratioRL = 0.40f
            ratioRR = 0.40f
        }
        eng.tick(
            rawBrake = 0f,
            rawThrottle = 1.0f,
            rawSteer = 0f,
            dtSec = 0.016f,
            t = t,
            telemetryFresh = true,
            enabled = true,
            dataAgeOk = est.dataAgeOk,
            latencyMs = est.latencyMs
        )
        assertEquals(1.0f, eng.throttleOut, 1e-5f)
        assertFalse(eng.throttleTrimmed)
    }

    @Test
    fun lagDroppingFrom5sTo40msRecoversWithinSeconds() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 8000,
            lagMs = 5000,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 1500) in 200 until 700) 0.9f else 0f }
        )
        assertFalse(est.dataAgeOk)
        q.clear()
        runStream(
            est = est,
            startMs = 8000,
            endMs = 13000,
            lagMs = 40,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 600) in 100 until 400) 0.9f else 0f }
        )
        assertTrue("Expected < 100 ms, got ${est.latencyMs}", est.latencyMs in 0..99)
        assertTrue(est.dataAgeOk)
    }

    @Test
    fun rewindAt40msLagProducesNoPause() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 4000,
            lagMs = 40,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 800) in 100 until 450) 0.9f else 0f }
        )
        assertTrue(est.dataAgeOk)
        // Rewind: 2.9 s silence, game time jumps back 14.6 s
        est.onPacket(arrivalNs = 6_900_000_000L, gameTimeMs = 2000, gameBrakeNorm = 0f, gameAccelNorm = 0f, raceOn = 1)
        assertTrue(est.dataAgeOk)
    }

    @Test
    fun lag5sThenRewind6600msThen700msConvergesAndStaysPaused() {
        val est = LatencyEstimator()
        val q = ArrayDeque<Pair<Int, Float>>()
        runStream(
            est = est,
            startMs = 0,
            endMs = 8000,
            lagMs = 5000,
            q = q,
            pedalAtMs = { tMs -> if ((tMs % 1500) in 200 until 700) 0.9f else 0f }
        )
        assertFalse(est.dataAgeOk)
        q.clear()
        // 6.6 s silence + game time jump back 5936 ms, then 700 ms lag
        var gameTimeOffset = -5936
        for (tMs in 14600 until 21000 step 4) {
            val sent = if ((tMs % 1000) in 200 until 600) 0.9f else 0f
            est.recordSent(tMs * 1_000_000L, sent, 0f)
            q.addLast((tMs + 700) to sent)
            if (tMs % 16 == 0) {
                var ev = 0f
                while (q.isNotEmpty() && q.first().first <= tMs) {
                    ev = q.removeFirst().second
                }
                est.onPacket(tMs * 1_000_000L, tMs + gameTimeOffset, ev, 0f, 1)
            } else {
                est.updateDataAge(tMs * 1_000_000L)
            }
        }
        assertTrue("Expected 600..800 ms, got ${est.latencyMs}", est.latencyMs in 600..800)
        assertFalse(est.dataAgeOk)
    }

    @Test
    fun f1Simulation54FpsClockSlowdownDoesNotPauseAssists() {
        val est = LatencyEstimator()
        // Reproduces F1 25 race start where 60 Hz packets arrive live (~16-18 ms apart)
        // while gameTimeMs advances at ~54.4 fps (~90 ms/s slower than real time).
        var gameMs = 100
        for (tMs in 0..16000 step 16) {
            est.onPacket(tMs * 1_000_000L, gameMs, 0f, 0f, 1)
            assertTrue("54 fps simulation pacing at ${tMs}ms should not pause (qg=${est.queueGrowthMs})", est.dataAgeOk)
            gameMs += if (tMs % 160 == 0) 14 else 15 // ~0.91x real-time simulation rate
        }
        assertTrue("Expected queueGrowthMs < 80, got ${est.queueGrowthMs}", est.queueGrowthMs < 80)
    }

    @Test
    fun raceStartHitchRecoversAfterSteadyLiveDelivery() {
        val est = LatencyEstimator()
        est.onPacket(1_000_000_000L, 100, 0f, 0f, 1)
        assertTrue(est.dataAgeOk)

        // 600 ms race-start hitch: arrival jumps 650 ms while gameTimeMs advances 50 ms
        est.onPacket(1_650_000_000L, 150, 0f, 0f, 1)
        assertEquals(600, est.queueGrowthMs)
        assertFalse(est.dataAgeOk)

        // Followed by 5 seconds of steady 60 Hz live packets (even at ~55 fps game clock) -> must recover
        var gameMs = 165
        for (tMs in 1666..7000 step 16) {
            est.onPacket(tMs * 1_000_000L, gameMs, 0f, 0f, 1)
            gameMs += 15
        }
        assertTrue("Expected recovery after steady live stream, qg=${est.queueGrowthMs}", est.dataAgeOk)
    }
}
