package com.stintpilot.assist

import kotlin.math.max

/**
 * Tracks the car's learned lateral grip envelope `|accX|` across 16 speed bins (0..100 m/s) (Section 7F).
 *
 * Pure Kotlin, zero Android imports, fixed arrays only (zero allocation on the input tick path).
 * - Unlearned bins report [isLearned] = false so unlearned speeds never synthesize a lateral cap.
 * - Low-passes `|accX|` (EMA, tau = 0.20 s) per active bin; resets when bin changes, data is not
 *   fresh, spin is detected, or speed < 3 m/s.
 * - Once dwell >= 0.3 s and lowpass > 8.0 m/s^2: marks bin learned and tracks max(env, lowpass).
 * - Floor: 8.0 m/s^2. Decay: 0.2% per second on learned bins only.
 */
class GripEnvelope {
    companion object {
        const val BINS = 16
        const val MAX_SPEED_MS = 100f
        const val BIN_WIDTH_MS = MAX_SPEED_MS / BINS // 6.25 m/s
        const val FLOOR_MPS2 = 8.0f
        const val DECAY_PER_SEC = 0.002f
        const val HOLD_SEC = 0.3f
        const val TAU_SEC = 0.20f
    }

    private val env = FloatArray(BINS) { FLOOR_MPS2 }
    private val learned = BooleanArray(BINS)
    private val lowpass = FloatArray(BINS)
    private val dwellSec = FloatArray(BINS)
    private var activeBin = -1

    fun binForSpeed(speedMs: Float): Int =
        (speedMs / BIN_WIDTH_MS).toInt().coerceIn(0, BINS - 1)

    fun envelope(speedMs: Float): Float = env[binForSpeed(speedMs)]

    fun isLearned(speedMs: Float): Boolean = learned[binForSpeed(speedMs)]

    fun reset() {
        env.fill(FLOOR_MPS2)
        learned.fill(false)
        lowpass.fill(0f)
        dwellSec.fill(0f)
        activeBin = -1
    }

    /**
     * Advances decay on learned bins and updates the active bin's EMA/dwell when [dataAgeOk] is
     * true, [spinDetected] is false, and [speedMs] >= 3 m/s. Zero allocation.
     */
    fun update(speedMs: Float, absAccX: Float, dtSec: Float, dataAgeOk: Boolean, spinDetected: Boolean) {
        val dt = dtSec.coerceIn(0f, 0.2f)
        val decayFactor = (1f - DECAY_PER_SEC * dt).coerceIn(0.9f, 1f)
        for (i in 0 until BINS) {
            if (learned[i]) {
                val decayed = env[i] * decayFactor
                env[i] = if (decayed < FLOOR_MPS2) FLOOR_MPS2 else decayed
            }
        }

        if (!dataAgeOk || spinDetected || speedMs < 3f) {
            if (activeBin >= 0) {
                lowpass[activeBin] = 0f
                dwellSec[activeBin] = 0f
            }
            activeBin = -1
            return
        }

        val b = binForSpeed(speedMs)
        if (b != activeBin && activeBin >= 0) {
            lowpass[activeBin] = 0f
            dwellSec[activeBin] = 0f
        }
        activeBin = b

        val alpha = dt / (TAU_SEC + dt)
        lowpass[b] = if (dwellSec[b] == 0f) absAccX else lowpass[b] + alpha * (absAccX - lowpass[b])
        dwellSec[b] += dt

        if (dwellSec[b] >= HOLD_SEC && lowpass[b] > FLOOR_MPS2) {
            if (!learned[b]) {
                learned[b] = true
                env[b] = lowpass[b]
            } else {
                env[b] = max(env[b], lowpass[b])
            }
        }
    }
}
