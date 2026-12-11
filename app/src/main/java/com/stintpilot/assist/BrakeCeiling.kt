package com.stintpilot.assist

/**
 * Predictive brake ceiling per (gameKind, CarCategory) over 16 speed bins (0..100 m/s) (Section 7E).
 *
 * Pure Kotlin, zero Android imports, fixed arrays only (zero allocation on the input tick path).
 * - Starts every bin at 1.0.
 * - Lowers the bin at lock speed to `brakeAtLockStart - 0.04` (clamped 0.35..1.0) on confirmed lock.
 * - Raises a bin by 0.01 after 2.0 s of clean braking above 0.9 * cap.
 * - Keeps FORMULA and PROTOTYPE curves monotone non-decreasing with speed (aero smoothing).
 */
class BrakeCeiling {
    companion object {
        const val BINS = 16
        const val MAX_SPEED_MS = 100f
        const val BIN_WIDTH_MS = MAX_SPEED_MS / BINS // 6.25 m/s
        const val MIN_CAP = 0.35f
        const val MAX_CAP = 1.0f
        const val LEARN_DOWN_MARGIN = 0.04f
        const val LEARN_UP_STEP = 0.01f
        const val LEARN_UP_HOLD_SEC = 2.0f
        private const val MAX_GAMES = 5
        private val CATS = CarCategory.values()
    }

    private val curves = Array(MAX_GAMES * CATS.size) { FloatArray(BINS) { MAX_CAP } }
    private val holdSec = Array(MAX_GAMES * CATS.size) { FloatArray(BINS) }

    @Volatile var dirty: Boolean = false

    private fun slot(gameKind: Int, category: CarCategory): Int {
        val g = gameKind.coerceIn(0, MAX_GAMES - 1)
        val c = category.ordinal.coerceIn(0, CATS.size - 1)
        return g * CATS.size + c
    }

    fun binForSpeed(speedMs: Float): Int =
        (speedMs / BIN_WIDTH_MS).toInt().coerceIn(0, BINS - 1)

    /** Returns the learned brake cap in 0.35..1.0 for the given game, category, and speed. */
    fun cap(gameKind: Int, category: CarCategory, speedMs: Float): Float {
        return curves[slot(gameKind, category)][binForSpeed(speedMs)]
    }

    /**
     * Lowers the ceiling at [speedMs] when a confirmed lock starts on fresh data.
     * Returns true if the curve changed.
     */
    fun onConfirmedLock(
        gameKind: Int,
        category: CarCategory,
        speedMs: Float,
        brakeAtLockStart: Float
    ): Boolean {
        val s = slot(gameKind, category)
        val b = binForSpeed(speedMs)
        val c = curves[s]
        val target = (brakeAtLockStart - LEARN_DOWN_MARGIN).coerceIn(MIN_CAP, MAX_CAP)
        holdSec[s][b] = 0f
        if (target >= c[b]) return false

        c[b] = target
        if (isAero(category)) {
            for (i in b - 1 downTo 0) {
                if (c[i] > c[i + 1]) c[i] = c[i + 1]
            }
        }
        dirty = true
        return true
    }

    /**
     * Tracks clean braking above 0.9 * cap; raises the bin by 0.01 after 2 s with no lock.
     * Returns true if the curve changed.
     */
    fun onCleanBraking(
        gameKind: Int,
        category: CarCategory,
        speedMs: Float,
        inBrake: Float,
        dtSec: Float
    ): Boolean {
        val s = slot(gameKind, category)
        val b = binForSpeed(speedMs)
        val c = curves[s]
        val cur = c[b]
        if (cur >= MAX_CAP || inBrake <= 0.9f * cur) {
            holdSec[s][b] = 0f
            return false
        }
        val h = holdSec[s][b] + dtSec
        if (h < LEARN_UP_HOLD_SEC) {
            holdSec[s][b] = h
            return false
        }
        holdSec[s][b] = 0f
        var raised = (cur + LEARN_UP_STEP).coerceIn(MIN_CAP, MAX_CAP)
        if (isAero(category) && b < BINS - 1 && raised > c[b + 1]) {
            raised = c[b + 1]
        }
        if (raised <= cur) return false
        c[b] = raised
        dirty = true
        return true
    }

    fun resetAll() {
        for (i in curves.indices) {
            curves[i].fill(MAX_CAP)
            holdSec[i].fill(0f)
        }
        dirty = true
    }

    fun reset(gameKind: Int, category: CarCategory) {
        val s = slot(gameKind, category)
        curves[s].fill(MAX_CAP)
        holdSec[s].fill(0f)
        dirty = true
    }

    private fun isAero(category: CarCategory): Boolean =
        category == CarCategory.FORMULA || category == CarCategory.PROTOTYPE

    val slotCount: Int get() = curves.size

    fun slotKey(slotIndex: Int): String {
        val g = slotIndex / CATS.size
        val c = CATS[slotIndex % CATS.size]
        return "${g}_${c.name}"
    }

    /** Copies slot [slotIndex] into [dst] and returns true if any bin is below [MAX_CAP]. */
    fun exportSlot(slotIndex: Int, dst: FloatArray): Boolean {
        val arr = curves[slotIndex]
        var anyLearned = false
        for (i in 0 until BINS) {
            dst[i] = arr[i]
            if (arr[i] < MAX_CAP - 1e-4f) anyLearned = true
        }
        return anyLearned
    }

    fun clearAllSilent() {
        for (i in curves.indices) {
            curves[i].fill(MAX_CAP)
            holdSec[i].fill(0f)
        }
    }

    fun importSlot(key: String, values: FloatArray, count: Int = values.size) {
        val parts = key.split('_', limit = 2)
        if (parts.size != 2) return
        val g = parts[0].toIntOrNull() ?: return
        val c = runCatching { CarCategory.valueOf(parts[1]) }.getOrNull() ?: return
        val dst = curves[slot(g, c)]
        val n = minOf(BINS, count, values.size)
        for (i in 0 until n) {
            dst[i] = values[i].coerceIn(MIN_CAP, MAX_CAP)
        }
    }
}
