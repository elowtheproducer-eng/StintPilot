package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PedalEngineReplayTest {

    @Test
    fun replay20261211SegmentsMatchExpectedStaticLimitsAndCauses() {
        val stream = javaClass.classLoader!!.getResourceAsStream("replay_20261211_excerpt.csv")
        assertNotNull("replay_20261211_excerpt.csv missing from test resources", stream)
        val lines = stream!!.bufferedReader().readLines().filter { it.isNotBlank() }
        val header = lines.first().split(",")
        val idx = header.withIndex().associate { it.value to it.index }
        fun f(cols: List<String>, name: String) = cols[idx[name]!!].toFloat()
        fun i(cols: List<String>, name: String) = cols[idx[name]!!].toInt()

        val bySeg = lines.drop(1).map { it.split(",") }.groupBy { it[idx["segment"]!!] }
        val table = AssistLimitTable()

        fun runSegment(segName: String, onRow: (timeMs: Int, eng: PedalEngine) -> Unit) {
            val rows = bySeg[segName]!!
            val eng = PedalEngine()
            val t = ForzaTelemetry().apply {
                game = GameKind.F1
                raceOn = 1
            }
            var prevMs = -1
            var seq = 0L
            for (c in rows) {
                val ms = i(c, "time_ms")
                val dt = if (prevMs >= 0) ((ms - prevMs) / 1000f).coerceIn(0.004f, 0.05f) else 0.016f
                prevMs = ms
                seq++
                t.seq = seq
                t.timestampMs = ms
                t.speed = f(c, "speed_ms")
                t.wheelSpeedFL = f(c, "wheel_fl")
                t.wheelSpeedFR = f(c, "wheel_fr")
                t.wheelSpeedRL = f(c, "wheel_rl")
                t.wheelSpeedRR = f(c, "wheel_rr")
                t.ratioRL = f(c, "ratio_rl")
                t.ratioRR = f(c, "ratio_rr")
                t.vx = f(c, "vx")
                t.vz = f(c, "vz")
                t.angVelY = f(c, "angvel_y")
                t.accX = f(c, "acc_x")
                val brake = f(c, "brake")
                val throttle = f(c, "throttle")

                eng.tick(
                    rawBrake = brake,
                    rawThrottle = throttle,
                    rawSteer = 0f,
                    dtSec = dt,
                    t = t,
                    telemetryFresh = true,
                    enabled = true,
                    category = CarCategory.FORMULA,
                    dataAgeOk = true,
                    latencyMs = 40,
                    limitsTable = table
                )
                onRow(ms, eng)
            }
        }

        // 1. brake_normal: no BRAKE_LOCK at all (50 ms dip at 71150..71200 must not fire)
        runSegment("brake_normal") { ms, eng ->
            assertFalse("Unexpected BRAKE_LOCK at $ms", eng.brakeTrimCause == TrimCause.BRAKE_LOCK)
        }

        // 2. brake_lock: no BRAKE_LOCK before 98868; BRAKE_LOCK at 98868
        var lockAt98868 = false
        runSegment("brake_lock") { ms, eng ->
            if (ms < 98868) {
                assertFalse("BRAKE_LOCK fired too early at $ms", eng.brakeTrimCause == TrimCause.BRAKE_LOCK)
            } else if (ms == 98868) {
                assertEquals(TrimCause.BRAKE_LOCK, eng.brakeTrimCause)
                lockAt98868 = true
            }
        }
        assertTrue(lockAt98868)

        // 3. brake_full: no BRAKE_LOCK before 187243; proportional BRAKE_LOCK at 187243 (~0.765 for wheelRatio=0.556)
        var fullAt187243 = false
        runSegment("brake_full") { ms, eng ->
            if (ms < 187243) {
                assertFalse("BRAKE_LOCK fired too early at $ms", eng.brakeTrimCause == TrimCause.BRAKE_LOCK)
            } else if (ms == 187243) {
                assertEquals(TrimCause.BRAKE_LOCK, eng.brakeTrimCause)
                assertEquals(0.765f, eng.brakeOut, 0.02f)
                fullAt187243 = true
            }
        }
        assertTrue(fullAt187243)

        // 4. slide: THR_WHEELSPIN first at 147909; spin detected at 148059 with a proportional cut.
        // (At that row the wheelspin cut is the deepest factor, so it stays the reported cause.)
        var firstWsMs = -1
        var firstSpinMs = -1
        var spinThrottleOut = -1f
        runSegment("slide") { ms, eng ->
            if (firstWsMs < 0 && eng.throttleTrimCause == TrimCause.THR_WHEELSPIN) {
                firstWsMs = ms
            }
            if (firstSpinMs < 0 && eng.spinDetected) {
                firstSpinMs = ms
                spinThrottleOut = eng.throttleOut
            }
        }
        assertEquals(147909, firstWsMs)
        assertEquals(148059, firstSpinMs)
        assertTrue("Expected proportional spin catch 0.50..0.90, got $spinThrottleOut", spinThrottleOut in 0.50f..0.90f)
    }

    @Test
    fun real20261210LogExcerptHasZeroCornerTrimsAndCatchesWheelspin() {
        val stream = javaClass.classLoader!!.getResourceAsStream("replay_20261210_excerpt.csv")
        assertNotNull("replay_20261210_excerpt.csv missing from test resources", stream)

        val lines = stream!!.bufferedReader().readLines()
        assertTrue(lines.size in 10..201)

        val header = lines.first().split(",")
        val idx = header.withIndex().associate { it.value to it.index }
        fun f(cols: List<String>, name: String) = cols[idx[name]!!].toFloat()
        fun i(cols: List<String>, name: String) = cols[idx[name]!!].toInt()
        fun l(cols: List<String>, name: String) = cols[idx[name]!!].toLong()

        val table = AssistLimitTable()
        val defF1 = table.get(GameKind.F1, CarCategory.FORMULA)
        table.set(GameKind.F1, CarCategory.FORMULA, defF1.copy(lateralEnabled = true))

        val eng = PedalEngine()
        val t = ForzaTelemetry()

        var prevCornerMs = -1L
        var cornerRows = 0
        var cornerTrimmed = 0

        var prevSpinMs = -1L
        var spinWsCaught = 0
        var minSpinThrottleOut = 1f

        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            val c = line.split(",")
            val seg = c[idx["segment"]!!]
            val monoMs = l(c, "mono_ms")

            t.seq = l(c, "seq")
            t.game = i(c, "game")
            t.raceOn = i(c, "race_on")
            t.speed = f(c, "speed_ms")
            t.gear = i(c, "gear")
            t.accX = f(c, "acc_x")
            t.vx = f(c, "vx")
            t.vz = f(c, "vz")
            t.angVelY = f(c, "angvel_y")
            t.ratioFL = f(c, "ratio_fl")
            t.ratioFR = f(c, "ratio_fr")
            t.ratioRL = f(c, "ratio_rl")
            t.ratioRR = f(c, "ratio_rr")
            t.wheelSpeedFL = f(c, "wheel_fl")
            t.wheelSpeedFR = f(c, "wheel_fr")
            t.wheelSpeedRL = f(c, "wheel_rl")
            t.wheelSpeedRR = f(c, "wheel_rr")
            t.slipFL = f(c, "slipang_fl")
            t.slipFR = f(c, "slipang_fr")
            t.slipRL = f(c, "slipang_rl")
            t.slipRR = f(c, "slipang_rr")
            t.combinedFL = f(c, "comb_fl")
            t.combinedFR = f(c, "comb_fr")
            t.combinedRL = f(c, "comb_rl")
            t.combinedRR = f(c, "comb_rr")
            t.timestampMs = monoMs.toInt()

            val padLx = f(c, "pad_lx")
            val padLt = f(c, "pad_lt")
            val padRt = f(c, "pad_rt")

            val dtSec = if (seg == "corner") {
                val d = if (prevCornerMs > 0L) ((monoMs - prevCornerMs) / 1000f).coerceIn(0.004f, 0.05f) else 0.010f
                prevCornerMs = monoMs
                d
            } else {
                val d = if (prevSpinMs > 0L) ((monoMs - prevSpinMs) / 1000f).coerceIn(0.004f, 0.05f) else 0.010f
                prevSpinMs = monoMs
                d
            }

            eng.tick(
                rawBrake = padLt,
                rawThrottle = padRt,
                rawSteer = padLx,
                dtSec = dtSec,
                t = t,
                telemetryFresh = true,
                enabled = true,
                category = CarCategory.FORMULA,
                dataAgeOk = true,
                latencyMs = 40,
                limitsTable = table
            )

            if (seg == "corner") {
                cornerRows++
                if (eng.throttleTrimmed) cornerTrimmed++
            } else if (seg == "spin") {
                if (eng.throttleTrimCause == TrimCause.THR_WHEELSPIN && padRt > 0.5f) {
                    spinWsCaught++
                    if (eng.throttleOut < minSpinThrottleOut) minSpinThrottleOut = eng.throttleOut
                }
            }
        }

        assertTrue("Expected corner samples", cornerRows >= 50)
        assertEquals("Expected zero throttle trims on clean corner rows", 0, cornerTrimmed)
        assertTrue("Expected THR_WHEELSPIN on real spin rows", spinWsCaught >= 1)
        assertTrue("Expected throttleOut >= 0.40, got $minSpinThrottleOut", minSpinThrottleOut >= 0.40f)
    }
}
