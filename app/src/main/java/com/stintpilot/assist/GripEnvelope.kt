package com.stintpilot.assist

import kotlin.math.exp
import kotlin.math.max

/**
 * Speed-indexed lateral grip envelope (Section 7F).
 *
 * 16 speed bins over 0..[MAX_SPEED] m/s. Each bin remembers the highest *sustained* |accX|
 * (EMA tau = 0.20 s, held for >= 0.3 s) seen on clean data, and slowly decays (0.2 %/s) toward
 * an 8 m/s^2 floor. A bin only counts as [isLearned] once it has been raised by a sustained
 * corner, so callers never divide by an un-warmed envelope.
 *
 * Pure Kotlin, no Android imports, zero allocation per tick.
 */
class GripEnvelope {
    private val env = FloatArray(BINS) { FLOOR }
    private val learned = BooleanArray(BINS)

    private var ema = 0f
    private var dwellSec = 0f

    fun reset() {
        for (i in 0 until BINS) {
            env[i] = FLOOR
            learned[i] = false
        }
        ema = 0f
        dwellSec = 0f
    }

    private fun binOf(speed: Float): Int {
        val b = (speed / BIN_WIDTH).toInt()
        return if (b < 0) 0 else if (b >= BINS) BINS - 1 else b
    }

    fun envelope(speed: Float): Float = max(FLOOR, env[binOf(speed)])

    fun isLearned(speed: Float): Boolean = learned[binOf(speed)]

    fun update(speed: Float, absAccX: Float, dt: Float, dataAgeOk: Boolean, spinDetected: Boolean) {
        val d = dt.coerceIn(0.001f, 0.1f)
        if (!dataAgeOk || spinDetected || speed < MIN_LEARN_SPEED) {
            // Untrusted sample: do not learn, drop the in-progress sustain window.
            dwellSec = 0f
            ema = 0f
            return
        }

        val a = absAccX.coerceIn(0f, MAX_ACC)
        ema += (1f - exp(-d / TAU_SEC)) * (a - ema)

        val bin = binOf(speed)

        // Slow decay toward the floor.
        val decayed = env[bin] * (1f - DECAY_PER_SEC * d)
        env[bin] = max(FLOOR, decayed)

        if (ema > FLOOR) dwellSec += d else dwellSec = 0f

        if (dwellSec >= DWELL_SEC && ema > env[bin]) {
            env[bin] = ema
            learned[bin] = true
        } else if (dwellSec >= DWELL_SEC && ema > FLOOR) {
            // Sustained cornering at or below the known envelope still confirms the bin.
            learned[bin] = true
        }
    }

    companion object {
        const val BINS = 16
        const val MAX_SPEED = 100f
        const val BIN_WIDTH = MAX_SPEED / BINS
        const val FLOOR = 8f
        const val MAX_ACC = 60f
        const val TAU_SEC = 0.20f
        const val DWELL_SEC = 0.3f
        const val DECAY_PER_SEC = 0.002f
        private const val MIN_LEARN_SPEED = 8f
    }
}
