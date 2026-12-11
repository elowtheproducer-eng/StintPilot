package com.stintpilot.assist

import com.stintpilot.telemetry.ForzaTelemetry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PedalEngineReplayTest {
    @Test
    fun real20261210LogExcerptWarmsGripEnvelopeAvoidsCleanCornerTrimsAndCatchesWheelspin() {
        val stream = javaClass.classLoader!!.getResourceAsStream("replay_20261210_excerpt.csv")
        assertNotNull("replay_20261210_excerpt.csv missing from test resources", stream)

        val lines = stream!!.bufferedReader().readLines()
        assertTrue(lines.size in 10..201) // header + <= 200 rows

        val header = lines.first().split(",")
        val idx = header.withIndex().associate { it.value to it.index }
        fun f(cols: List<String>, name: String) = cols[idx[name]!!].toFloat()
        fun i(cols: List<String>, name: String) = cols[idx[name]!!].toInt()
        fun l(cols: List<String>, name: String) = cols[idx[name]!!].toLong()

        val eng = PedalEngine()
        val t = ForzaTelemetry()

        var cornerStartMs = -1L
        var prevCornerMs = -1L
        var cleanAfterWarmup = 0
        var cleanTrimmedAfterWarmup = 0

        var prevSpinMs = -1L
        var spinCaught = 0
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
                if (cornerStartMs < 0L) cornerStartMs = monoMs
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
                latencyMs = 40
            )

            if (seg == "corner") {
                // After the first 0.4 s of real cornering warms GripEnvelope, fast clean corners should not trim
                if (monoMs - cornerStartMs >= 400L) {
                    cleanAfterWarmup++
                    if (eng.throttleTrimmed) cleanTrimmedAfterWarmup++
                }
            } else if (seg == "spin") {
                if (eng.throttleTrimmed && padRt > 0.5f) {
                    spinCaught++
                    if (eng.throttleOut < minSpinThrottleOut) minSpinThrottleOut = eng.throttleOut
                }
            }
        }

        // GripEnvelope was warmed naturally by the earlier real rows (no manual pre-warming)
        assertTrue("Expected GripEnvelope > 20 m/s^2 at 91 m/s", eng.gripEnvelope.envelope(91f) > 20f)
        assertTrue("Expected clean corner samples after warmup", cleanAfterWarmup >= 50)
        val trimRate = cleanTrimmedAfterWarmup.toFloat() / cleanAfterWarmup.toFloat()
        assertTrue("Clean corner trim rate too high: $trimRate", trimRate < 0.05f)

        // Wheelspin segment must trigger a bounded throttle cut
        assertTrue("Expected wheelspin trim on real spin rows", spinCaught >= 1)
        assertTrue("Expected bounded throttle cut (>= 0.35), got $minSpinThrottleOut", minSpinThrottleOut >= 0.35f)
    }
}
