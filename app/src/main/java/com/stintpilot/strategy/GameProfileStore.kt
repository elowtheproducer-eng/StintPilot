package com.stintpilot.strategy

import com.stintpilot.assist.BrakeCeiling
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-game profile overrides and learned mode multipliers (Section 4).
 * Pure Kotlin, JSON-serializable, no Android imports.
 */
data class GameProfileOverride(
    val tireCliffWear: Float,
    val tireDeadWear: Float,
    val tireCurvePrior: Float,
    val fuelReserve: Float
)

class GameProfileStore {
    private val overrides = HashMap<String, GameProfileOverride>()
    val learner = ModeMultiplierLearner()
    val brakeCeiling = BrakeCeiling()

    fun effectiveProfile(kind: Int): GameProfile = applyOverride(GameProfiles.forKind(kind))

    fun effectiveProfileById(id: String): GameProfile {
        val base = GameProfiles.all.firstOrNull { it.id == id } ?: GameProfiles.UNSUPPORTED
        return applyOverride(base)
    }

    private fun applyOverride(base: GameProfile): GameProfile {
        val ov = overrides[base.id] ?: return base
        return base.copy(
            tireCliffWear = ov.tireCliffWear.coerceIn(0.10f, 0.99f),
            tireDeadWear = ov.tireDeadWear.coerceIn(ov.tireCliffWear.coerceIn(0.10f, 0.99f), 1.0f),
            tireCurvePrior = ov.tireCurvePrior.coerceIn(0f, 0.50f),
            fuelReserve = ov.fuelReserve.coerceIn(0f, 0.25f)
        )
    }

    fun hasOverride(id: String): Boolean = id in overrides

    fun setOverride(id: String, cliffWear: Float, deadWear: Float, curvePrior: Float, fuelReserve: Float) {
        val cliff = cliffWear.coerceIn(0.10f, 0.99f)
        val dead = deadWear.coerceIn(cliff, 1.0f)
        overrides[id] = GameProfileOverride(
            tireCliffWear = cliff,
            tireDeadWear = dead,
            tireCurvePrior = curvePrior.coerceIn(0f, 0.50f),
            fuelReserve = fuelReserve.coerceIn(0f, 0.25f)
        )
    }

    fun clearOverride(id: String) {
        overrides.remove(id)
    }

    fun toJsonString(): String = JSONObject().apply {
        val ovObj = JSONObject()
        for ((id, ov) in overrides) {
            ovObj.put(id, JSONObject().apply {
                put("tireCliffWear", ov.tireCliffWear.toDouble())
                put("tireDeadWear", ov.tireDeadWear.toDouble())
                put("tireCurvePrior", ov.tireCurvePrior.toDouble())
                put("fuelReserve", ov.fuelReserve.toDouble())
            })
        }
        put("overrides", ovObj)
        put("learned", learner.toJson())
        val bcObj = JSONObject()
        val buf = FloatArray(BrakeCeiling.BINS)
        for (s in 0 until brakeCeiling.slotCount) {
            if (brakeCeiling.exportSlot(s, buf)) {
                val ja = JSONArray()
                for (v in buf) ja.put(v.toDouble())
                bcObj.put(brakeCeiling.slotKey(s), ja)
            }
        }
        put("brakeCeilings", bcObj)
    }.toString()

    fun loadFromJsonString(json: String) {
        if (json.isBlank()) return
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return
        overrides.clear()
        root.optJSONObject("overrides")?.let { ovObj ->
            val keys = ovObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val base = GameProfiles.all.firstOrNull { it.id == id } ?: continue
                val o = ovObj.optJSONObject(id) ?: continue
                setOverride(
                    id = id,
                    cliffWear = o.optDouble("tireCliffWear", base.tireCliffWear.toDouble()).toFloat(),
                    deadWear = o.optDouble("tireDeadWear", base.tireDeadWear.toDouble()).toFloat(),
                    curvePrior = o.optDouble("tireCurvePrior", base.tireCurvePrior.toDouble()).toFloat(),
                    fuelReserve = o.optDouble("fuelReserve", base.fuelReserve.toDouble()).toFloat()
                )
            }
        }
        root.optJSONObject("learned")?.let { learner.loadFromJson(it) }
        root.optJSONObject("brakeCeilings")?.let { bcObj ->
            brakeCeiling.clearAllSilent()
            val buf = FloatArray(BrakeCeiling.BINS)
            val keys = bcObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val ja = bcObj.optJSONArray(k) ?: continue
                val n = minOf(BrakeCeiling.BINS, ja.length())
                for (i in 0 until n) {
                    buf[i] = ja.optDouble(i, BrakeCeiling.MAX_CAP.toDouble()).toFloat()
                }
                brakeCeiling.importSlot(k, buf, n)
            }
            brakeCeiling.dirty = false
        }
    }
}
