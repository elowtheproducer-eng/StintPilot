package com.stintpilot.assist

/**
 * Predictive brake ceiling (Section 7E).
 *
 * One 16-bin speed table per (game, [CarCategory]) pair. A confirmed wheel lock lowers the cap of
 * the speed bin where it started to just under the brake value that was actually on the wire at
 * that moment; sustained clean braking at the cap slowly raises it again. Aero categories
 * (FORMULA / PROTOTYPE) keep the table monotone: low speed (less downforce) never gets a higher
 * cap than a faster bin.
 *
 * Pure Kotlin, no Android imports, all storage preallocated (zero allocation per tick).
 */
class BrakeCeiling {
    private val caps = Array(SLOT_COUNT) { FloatArray(BINS) { MAX_CAP } }
    private val cleanSec = Array(SLOT_COUNT) { FloatArray(BINS) }
    private val keys = Array(SLOT_COUNT) { s -> "${s / CATS}:${CATEGORIES[s % CATS].name}" }

    /** True when the table changed since it was last loaded/saved. */
    @Volatile
    var dirty: Boolean = false

    val slotCount: Int get() = SLOT_COUNT

    private fun slotOf(game: Int, cat: CarCategory): Int {
        if (game < 0 || game >= GAMES || cat == CarCategory.AUTO) return -1
        if (game == 0) return -1 // UNKNOWN game: never learn, never limit
        return game * CATS + cat.ordinal
    }

    private fun binOf(speed: Float): Int {
        val b = (speed / BIN_WIDTH).toInt()
        return if (b < 0) 0 else if (b >= BINS) BINS - 1 else b
    }

    private fun smooth(slot: Int, cat: CarCategory, changedBin: Int) {
        if (cat != CarCategory.FORMULA && cat != CarCategory.PROTOTYPE) return
        val c = caps[slot]
        val ref = c[changedBin]
        for (j in 0 until changedBin) if (c[j] > ref) c[j] = ref
    }

    /** Current cap (0.25..1.0) for this game/category at [speed]; 1.0 when nothing is learned. */
    fun cap(game: Int, cat: CarCategory, speed: Float): Float {
        val s = slotOf(game, cat)
        if (s < 0) return MAX_CAP
        return caps[s][binOf(speed)]
    }

    /**
     * A confirmed lock started at [speed] while [brakeAtLock] was being sent.
     * @return true when the table changed.
     */
    fun onConfirmedLock(game: Int, cat: CarCategory, speed: Float, brakeAtLock: Float): Boolean {
        val s = slotOf(game, cat)
        if (s < 0) return false
        val bin = binOf(speed)
        val target = (brakeAtLock - LOCK_MARGIN).coerceIn(MIN_CAP, MAX_CAP)
        cleanSec[s][bin] = 0f
        if (target >= caps[s][bin] - 0.005f) return false
        caps[s][bin] = target
        smooth(s, cat, bin)
        dirty = true
        return true
    }

    /**
     * Braking without a lock. After [RAISE_AFTER_SEC] of braking at/near the cap the bin cap is
     * raised by [RAISE_STEP].
     * @return true when the table changed.
     */
    fun onCleanBraking(game: Int, cat: CarCategory, speed: Float, brake: Float, dt: Float): Boolean {
        val s = slotOf(game, cat)
        if (s < 0) return false
        val bin = binOf(speed)
        val cur = caps[s][bin]
        if (cur >= MAX_CAP) return false
        if (brake < cur - 0.02f) return false
        val acc = cleanSec[s]
        acc[bin] += dt.coerceIn(0f, 0.1f)
        if (acc[bin] < RAISE_AFTER_SEC) return false
        acc[bin] = 0f
        caps[s][bin] = (cur + RAISE_STEP).coerceAtMost(MAX_CAP)
        dirty = true
        return true
    }

    // ---- persistence helpers (JSON lives in GameProfileStore) ----

    fun slotKey(slot: Int): String = keys[slot]

    /** Copies slot [slot] into [out]; false when the slot has nothing learned. */
    fun exportSlot(slot: Int, out: FloatArray): Boolean {
        val c = caps[slot]
        var any = false
        for (i in 0 until BINS) {
            if (i < out.size) out[i] = c[i]
            if (c[i] < MAX_CAP - 1e-4f) any = true
        }
        return any
    }

    /** Loads [n] bins from [buf] into the slot named [key]; unknown keys are ignored. */
    fun importSlot(key: String, buf: FloatArray, n: Int) {
        val s = keys.indexOf(key)
        if (s < 0) return
        val c = caps[s]
        for (i in 0 until BINS) {
            c[i] = if (i < n && i < buf.size) {
                val v = buf[i]
                if (v.isNaN()) MAX_CAP else v.coerceIn(MIN_CAP, MAX_CAP)
            } else MAX_CAP
            cleanSec[s][i] = 0f
        }
    }

    /** Clears everything without flagging [dirty] (used while loading). */
    fun clearAllSilent() {
        for (s in 0 until SLOT_COUNT) {
            java.util.Arrays.fill(caps[s], MAX_CAP)
            java.util.Arrays.fill(cleanSec[s], 0f)
        }
    }

    /** User-facing "Reset brake learning". */
    fun resetAll() {
        clearAllSilent()
        dirty = true
    }

    companion object {
        const val BINS = 16
        const val MAX_SPEED = 100f
        const val BIN_WIDTH = MAX_SPEED / BINS
        const val MAX_CAP = 1.0f
        const val MIN_CAP = 0.25f
        const val LOCK_MARGIN = 0.04f
        const val RAISE_AFTER_SEC = 1.5f
        const val RAISE_STEP = 0.02f

        private val CATEGORIES = CarCategory.values()
        private val CATS = CATEGORIES.size
        private const val GAMES = 5 // GameKind 0..4
        private val SLOT_COUNT = GAMES * CATS
    }
}
