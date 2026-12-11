package com.stintpilot.strategy

import org.json.JSONObject

/**
 * Learns per-game fuel burn and tire wear multipliers for each [StrategyMode] relative to [StrategyMode.PUSH]
 * from clean completed laps (Section 4).
 *
 * Pure Kotlin, no Android imports, JSON-serializable.
 */
class ModeMultiplierLearner {
    companion object {
        const val MIN_PUSH_SAMPLES = 1
        const val MIN_MODE_SAMPLES = 2
        private const val PUSH_EWMA = 0.35f
        private const val MODE_EWMA = 0.30f
        private const val MIN_MULT = 0.55f
        private const val MAX_MULT = 1.15f
    }

    data class GameStats(
        var pushFuelBurnEwma: Float = 0f,
        var pushFuelSamples: Int = 0,
        var pushTireWearEwma: Float = 0f,
        var pushTireSamples: Int = 0,
        val fuelMults: MutableMap<StrategyMode, Float> = HashMap(),
        val fuelSamples: MutableMap<StrategyMode, Int> = HashMap(),
        val wearMults: MutableMap<StrategyMode, Float> = HashMap(),
        val wearSamples: MutableMap<StrategyMode, Int> = HashMap()
    )

    private val byGame = HashMap<String, GameStats>()

    private fun stats(gameId: String): GameStats = byGame.getOrPut(gameId) { GameStats() }

    /**
     * Records a completed lap for [gameId] driven in [mode].
     * Returns true if any baseline or learned multiplier was updated.
     */
    fun recordLap(gameId: String, mode: StrategyMode, summary: LapSummary): Boolean {
        if (!summary.counted) return false
        val st = stats(gameId)
        var changed = false

        if (mode == StrategyMode.PUSH) {
            if (summary.fuelClean && summary.fuelUsedPct > 0.05f && summary.fuelUsedPct < 50f) {
                st.pushFuelBurnEwma = if (st.pushFuelSamples == 0) summary.fuelUsedPct
                else st.pushFuelBurnEwma + PUSH_EWMA * (summary.fuelUsedPct - st.pushFuelBurnEwma)
                st.pushFuelSamples++
                changed = true
            }
            if (summary.tireClean && summary.wearDeltaPct > 0.05f && summary.wearDeltaPct < 50f) {
                st.pushTireWearEwma = if (st.pushTireSamples == 0) summary.wearDeltaPct
                else st.pushTireWearEwma + PUSH_EWMA * (summary.wearDeltaPct - st.pushTireWearEwma)
                st.pushTireSamples++
                changed = true
            }
        } else {
            if (summary.fuelClean && summary.fuelUsedPct > 0.05f && summary.fuelUsedPct < 50f &&
                st.pushFuelSamples >= MIN_PUSH_SAMPLES && st.pushFuelBurnEwma > 0.05f
            ) {
                val obs = (summary.fuelUsedPct / st.pushFuelBurnEwma).coerceIn(MIN_MULT, MAX_MULT)
                val prev = st.fuelMults[mode] ?: mode.fuelBurnMult
                st.fuelMults[mode] = prev + MODE_EWMA * (obs - prev)
                st.fuelSamples[mode] = (st.fuelSamples[mode] ?: 0) + 1
                changed = true
            }
            if (summary.tireClean && summary.wearDeltaPct > 0.05f && summary.wearDeltaPct < 50f &&
                st.pushTireSamples >= MIN_PUSH_SAMPLES && st.pushTireWearEwma > 0.05f
            ) {
                val obs = (summary.wearDeltaPct / st.pushTireWearEwma).coerceIn(MIN_MULT, MAX_MULT)
                val prev = st.wearMults[mode] ?: mode.tireWearMult
                st.wearMults[mode] = prev + MODE_EWMA * (obs - prev)
                st.wearSamples[mode] = (st.wearSamples[mode] ?: 0) + 1
                changed = true
            }
        }
        return changed
    }

    fun fuelMult(gameId: String, mode: StrategyMode): Float {
        if (mode == StrategyMode.PUSH) return StrategyMode.PUSH.fuelBurnMult
        val st = byGame[gameId] ?: return mode.fuelBurnMult
        return if ((st.fuelSamples[mode] ?: 0) >= MIN_MODE_SAMPLES) {
            st.fuelMults[mode] ?: mode.fuelBurnMult
        } else mode.fuelBurnMult
    }

    fun wearMult(gameId: String, mode: StrategyMode): Float {
        if (mode == StrategyMode.PUSH) return StrategyMode.PUSH.tireWearMult
        val st = byGame[gameId] ?: return mode.tireWearMult
        return if ((st.wearSamples[mode] ?: 0) >= MIN_MODE_SAMPLES) {
            st.wearMults[mode] ?: mode.tireWearMult
        } else mode.tireWearMult
    }

    fun fuelSampleCount(gameId: String, mode: StrategyMode): Int {
        val st = byGame[gameId] ?: return 0
        return if (mode == StrategyMode.PUSH) st.pushFuelSamples else (st.fuelSamples[mode] ?: 0)
    }

    fun wearSampleCount(gameId: String, mode: StrategyMode): Int {
        val st = byGame[gameId] ?: return 0
        return if (mode == StrategyMode.PUSH) st.pushTireSamples else (st.wearSamples[mode] ?: 0)
    }

    fun clearGame(gameId: String) {
        byGame.remove(gameId)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        for ((gameId, st) in byGame) {
            put(gameId, JSONObject().apply {
                put("pushFuelBurnEwma", st.pushFuelBurnEwma.toDouble())
                put("pushFuelSamples", st.pushFuelSamples)
                put("pushTireWearEwma", st.pushTireWearEwma.toDouble())
                put("pushTireSamples", st.pushTireSamples)
                val fm = JSONObject(); val fs = JSONObject()
                for ((m, v) in st.fuelMults) fm.put(m.name, v.toDouble())
                for ((m, c) in st.fuelSamples) fs.put(m.name, c)
                put("fuelMults", fm); put("fuelSamples", fs)
                val wm = JSONObject(); val ws = JSONObject()
                for ((m, v) in st.wearMults) wm.put(m.name, v.toDouble())
                for ((m, c) in st.wearSamples) ws.put(m.name, c)
                put("wearMults", wm); put("wearSamples", ws)
            })
        }
    }

    fun loadFromJson(root: JSONObject, mergeOnly: Boolean = false) {
        if (!mergeOnly) byGame.clear()
        val keys = root.keys()
        while (keys.hasNext()) {
            val gameId = keys.next()
            val g = root.optJSONObject(gameId) ?: continue
            val st = GameStats(
                pushFuelBurnEwma = g.optDouble("pushFuelBurnEwma", 0.0).toFloat().let { if (it.isFinite()) it else 0f },
                pushFuelSamples = g.optInt("pushFuelSamples", 0).coerceAtLeast(0),
                pushTireWearEwma = g.optDouble("pushTireWearEwma", 0.0).toFloat().let { if (it.isFinite()) it else 0f },
                pushTireSamples = g.optInt("pushTireSamples", 0).coerceAtLeast(0)
            )
            g.optJSONObject("fuelMults")?.let { fm ->
                for (m in StrategyMode.values()) {
                    if (fm.has(m.name)) {
                        val v = fm.optDouble(m.name, m.fuelBurnMult.toDouble()).toFloat()
                        if (v.isFinite()) st.fuelMults[m] = v.coerceIn(MIN_MULT, MAX_MULT)
                    }
                }
            }
            g.optJSONObject("fuelSamples")?.let { fs ->
                for (m in StrategyMode.values()) {
                    if (fs.has(m.name)) st.fuelSamples[m] = fs.optInt(m.name, 0).coerceAtLeast(0)
                }
            }
            g.optJSONObject("wearMults")?.let { wm ->
                for (m in StrategyMode.values()) {
                    if (wm.has(m.name)) {
                        val v = wm.optDouble(m.name, m.tireWearMult.toDouble()).toFloat()
                        if (v.isFinite()) st.wearMults[m] = v.coerceIn(MIN_MULT, MAX_MULT)
                    }
                }
            }
            g.optJSONObject("wearSamples")?.let { ws ->
                for (m in StrategyMode.values()) {
                    if (ws.has(m.name)) st.wearSamples[m] = ws.optInt(m.name, 0).coerceAtLeast(0)
                }
            }
            byGame[gameId] = st
        }
    }
}
