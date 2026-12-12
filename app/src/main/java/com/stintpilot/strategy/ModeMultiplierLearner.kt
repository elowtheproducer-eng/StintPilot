package com.stintpilot.strategy

import org.json.JSONArray
import org.json.JSONObject

/**
 * Learns per-game fuel burn and tire wear multipliers for each ([StrategyMode], [ModeLevel])
 * relative to [StrategyMode.PUSH] (base) from clean completed laps (Sections 4, 10D.0, 10E).
 *
 * Rules (10E, 10D.0):
 * - Skips lap 1, partial laps, laps with fuelClean=false / tireClean=false, special laps (SC/VSC/red),
 *   and laps excluded by driver/auto markers.
 * - Requires at least [minPushSamples] (default 2) clean Push laps before learning any multiplier.
 * - Never returns unmeasured default multipliers: unmeasured mode/level returns Float.NaN.
 * - Never extrapolates beyond measured levels.
 * - Uses a sliding window of [windowSize] clean laps per (gameId, mode, level).
 *
 * Pure Kotlin, no Android imports, JSON-serializable.
 */
class ModeMultiplierLearner(
    @Volatile var minPushSamples: Int = DEFAULT_MIN_PUSH_SAMPLES,
    @Volatile var minModeSamples: Int = DEFAULT_MIN_MODE_SAMPLES,
    @Volatile var windowSize: Int = DEFAULT_WINDOW_LAPS
) {
    companion object {
        const val DEFAULT_MIN_PUSH_SAMPLES = 2
        const val DEFAULT_MIN_MODE_SAMPLES = 2
        const val DEFAULT_WINDOW_LAPS = 8
        private const val MIN_MULT = 0.40f
        private const val MAX_MULT = 1.25f
    }

    data class WindowSeries(
        val samples: ArrayList<Float> = ArrayList()
    ) {
        fun add(v: Float, maxLen: Int) {
            samples.add(v)
            val cap = maxLen.coerceIn(2, 50)
            while (samples.size > cap) {
                samples.removeAt(0)
            }
        }

        fun mean(): Float {
            if (samples.isEmpty()) return Float.NaN
            var sum = 0f
            for (i in 0 until samples.size) sum += samples[i]
            return sum / samples.size
        }

        val count: Int get() = samples.size
    }

    data class GameStats(
        val pushFuelWindow: WindowSeries = WindowSeries(),
        val pushTireWindow: WindowSeries = WindowSeries(),
        val fuelMultWindows: MutableMap<String, WindowSeries> = HashMap(),
        val wearMultWindows: MutableMap<String, WindowSeries> = HashMap()
    )

    private val byGame = HashMap<String, GameStats>()

    private fun stats(gameId: String): GameStats = byGame.getOrPut(gameId) { GameStats() }

    private fun levelKey(mode: StrategyMode, level: ModeLevel): String = "${mode.name}:${level.name}"

    /**
     * Records a completed lap for [gameId] driven in [mode] at [level].
     * Returns true if any baseline or learned multiplier was updated.
     */
    fun recordLap(
        gameId: String,
        mode: StrategyMode,
        summary: LapSummary,
        level: ModeLevel = ModeLevel.BASE
    ): Boolean {
        // 10E: skip lap 1, partial laps, special laps, and marker-excluded laps.
        if (summary.lap <= 1 || !summary.counted || summary.specialLap || summary.markerExcluded) {
            return false
        }
        val st = stats(gameId)
        val win = windowSize.coerceIn(2, 50)
        var changed = false

        val validFuel = summary.fuelClean && summary.fuelUsedPct > 0.05f && summary.fuelUsedPct < 50f
        val validTire = summary.tireClean && summary.wearDeltaPct > 0.05f && summary.wearDeltaPct < 50f

        if (mode == StrategyMode.PUSH) {
            if (validFuel) {
                st.pushFuelWindow.add(summary.fuelUsedPct, win)
                changed = true
            }
            if (validTire) {
                st.pushTireWindow.add(summary.wearDeltaPct, win)
                changed = true
            }
            return changed
        }

        val key = levelKey(mode, level)
        val reqPush = minPushSamples.coerceAtLeast(1)

        if (validFuel && st.pushFuelWindow.count >= reqPush) {
            val pushMean = st.pushFuelWindow.mean()
            if (pushMean.isFinite() && pushMean > 0.05f) {
                val obs = (summary.fuelUsedPct / pushMean).coerceIn(MIN_MULT, MAX_MULT)
                st.fuelMultWindows.getOrPut(key) { WindowSeries() }.add(obs, win)
                changed = true
            }
        }
        if (validTire && st.pushTireWindow.count >= reqPush) {
            val pushMean = st.pushTireWindow.mean()
            if (pushMean.isFinite() && pushMean > 0.05f) {
                val obs = (summary.wearDeltaPct / pushMean).coerceIn(MIN_MULT, MAX_MULT)
                st.wearMultWindows.getOrPut(key) { WindowSeries() }.add(obs, win)
                changed = true
            }
        }
        return changed
    }

    /**
     * Returns the measured fuel burn multiplier relative to Push, or [Float.NaN] if unmeasured.
     * Push always returns 1.0f.
     */
    fun fuelMultOrNaN(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Float {
        if (mode == StrategyMode.PUSH) return 1.0f
        val st = byGame[gameId] ?: return Float.NaN
        val w = st.fuelMultWindows[levelKey(mode, level)] ?: return Float.NaN
        return if (w.count >= minModeSamples.coerceAtLeast(1)) w.mean() else Float.NaN
    }

    /**
     * Returns the measured tire wear multiplier relative to Push, or [Float.NaN] if unmeasured.
     * Push always returns 1.0f.
     */
    fun wearMultOrNaN(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Float {
        if (mode == StrategyMode.PUSH) return 1.0f
        val st = byGame[gameId] ?: return Float.NaN
        val w = st.wearMultWindows[levelKey(mode, level)] ?: return Float.NaN
        return if (w.count >= minModeSamples.coerceAtLeast(1)) w.mean() else Float.NaN
    }

    /** Convenience for prediction math when a fallback of 1.0f is required if unmeasured. */
    fun fuelMult(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Float {
        val v = fuelMultOrNaN(gameId, mode, level)
        return if (v.isFinite()) v else 1.0f
    }

    /** Convenience for prediction math when a fallback of 1.0f is required if unmeasured. */
    fun wearMult(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Float {
        val v = wearMultOrNaN(gameId, mode, level)
        return if (v.isFinite()) v else 1.0f
    }

    fun isFuelMeasured(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Boolean =
        mode == StrategyMode.PUSH || fuelMultOrNaN(gameId, mode, level).isFinite()

    fun isWearMeasured(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Boolean =
        mode == StrategyMode.PUSH || wearMultOrNaN(gameId, mode, level).isFinite()

    fun fuelSampleCount(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Int {
        val st = byGame[gameId] ?: return 0
        return if (mode == StrategyMode.PUSH) st.pushFuelWindow.count
        else st.fuelMultWindows[levelKey(mode, level)]?.count ?: 0
    }

    fun wearSampleCount(gameId: String, mode: StrategyMode, level: ModeLevel = ModeLevel.BASE): Int {
        val st = byGame[gameId] ?: return 0
        return if (mode == StrategyMode.PUSH) st.pushTireWindow.count
        else st.wearMultWindows[levelKey(mode, level)]?.count ?: 0
    }

    fun pushFuelBaselinePct(gameId: String): Float = byGame[gameId]?.pushFuelWindow?.mean() ?: Float.NaN
    fun pushTireBaselinePct(gameId: String): Float = byGame[gameId]?.pushTireWindow?.mean() ?: Float.NaN

    fun clearGame(gameId: String) {
        byGame.remove(gameId)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", 2)
        for ((gameId, st) in byGame) {
            put(gameId, JSONObject().apply {
                put("pushFuelWindow", JSONArray().apply { st.pushFuelWindow.samples.forEach { put(it.toDouble()) } })
                put("pushTireWindow", JSONArray().apply { st.pushTireWindow.samples.forEach { put(it.toDouble()) } })
                val fm = JSONObject()
                for ((k, w) in st.fuelMultWindows) {
                    fm.put(k, JSONArray().apply { w.samples.forEach { put(it.toDouble()) } })
                }
                put("fuelMultWindows", fm)
                val wm = JSONObject()
                for ((k, w) in st.wearMultWindows) {
                    wm.put(k, JSONArray().apply { w.samples.forEach { put(it.toDouble()) } })
                }
                put("wearMultWindows", wm)
            })
        }
    }

    fun loadFromJson(root: JSONObject, mergeOnly: Boolean = false) {
        if (!mergeOnly) byGame.clear()
        val keys = root.keys()
        while (keys.hasNext()) {
            val gameId = keys.next()
            if (gameId == "version") continue
            val g = root.optJSONObject(gameId) ?: continue
            val st = if (mergeOnly) stats(gameId) else GameStats()
            g.optJSONArray("pushFuelWindow")?.let { arr ->
                st.pushFuelWindow.samples.clear()
                for (i in 0 until arr.length()) {
                    val v = arr.optDouble(i, Double.NaN).toFloat()
                    if (v.isFinite() && v > 0f) st.pushFuelWindow.add(v, windowSize)
                }
            }
            g.optJSONArray("pushTireWindow")?.let { arr ->
                st.pushTireWindow.samples.clear()
                for (i in 0 until arr.length()) {
                    val v = arr.optDouble(i, Double.NaN).toFloat()
                    if (v.isFinite() && v > 0f) st.pushTireWindow.add(v, windowSize)
                }
            }
            g.optJSONObject("fuelMultWindows")?.let { fm ->
                val fk = fm.keys()
                while (fk.hasNext()) {
                    val k = fk.next()
                    val arr = fm.optJSONArray(k) ?: continue
                    val w = WindowSeries()
                    for (i in 0 until arr.length()) {
                        val v = arr.optDouble(i, Double.NaN).toFloat()
                        if (v.isFinite()) w.add(v.coerceIn(MIN_MULT, MAX_MULT), windowSize)
                    }
                    if (w.count > 0) st.fuelMultWindows[k] = w
                }
            }
            g.optJSONObject("wearMultWindows")?.let { wm ->
                val wk = wm.keys()
                while (wk.hasNext()) {
                    val k = wk.next()
                    val arr = wm.optJSONArray(k) ?: continue
                    val w = WindowSeries()
                    for (i in 0 until arr.length()) {
                        val v = arr.optDouble(i, Double.NaN).toFloat()
                        if (v.isFinite()) w.add(v.coerceIn(MIN_MULT, MAX_MULT), windowSize)
                    }
                    if (w.count > 0) st.wearMultWindows[k] = w
                }
            }
            // Legacy v1 compatibility (no unmeasured defaults fabricated; only restore if samples >= 2)
            if (st.pushFuelWindow.count == 0 && g.has("pushFuelBurnEwma")) {
                val ewma = g.optDouble("pushFuelBurnEwma", 0.0).toFloat()
                val cnt = g.optInt("pushFuelSamples", 0).coerceAtMost(windowSize)
                if (ewma.isFinite() && ewma > 0.05f && cnt > 0) {
                    repeat(cnt) { st.pushFuelWindow.add(ewma, windowSize) }
                }
            }
            if (st.pushTireWindow.count == 0 && g.has("pushTireWearEwma")) {
                val ewma = g.optDouble("pushTireWearEwma", 0.0).toFloat()
                val cnt = g.optInt("pushTireSamples", 0).coerceAtMost(windowSize)
                if (ewma.isFinite() && ewma > 0.05f && cnt > 0) {
                    repeat(cnt) { st.pushTireWindow.add(ewma, windowSize) }
                }
            }
            byGame[gameId] = st
        }
    }
}
