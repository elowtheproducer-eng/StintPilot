package com.stintpilot.strategy

import com.stintpilot.assist.AssistLimitSet
import com.stintpilot.assist.AssistLimitTable
import com.stintpilot.assist.AssistLimits
import com.stintpilot.assist.CarCategory
import com.stintpilot.telemetry.GameKind
import org.json.JSONObject

/**
 * Per-game profile overrides, static assist limits, and learned mode multipliers (Sections 4, 8A, 8B).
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
    val assistLimits = AssistLimitTable()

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

    fun resetGameAll(gameKind: Int) {
        val id = GameProfiles.forKind(gameKind).id
        overrides.remove(id)
        learner.clearGame(id)
        assistLimits.resetGame(gameKind)
    }

    fun resetAll() {
        overrides.clear()
        for (gp in GameProfiles.all) {
            learner.clearGame(gp.id)
        }
        assistLimits.resetAll()
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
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
        put("assistLimits", assistLimitsToJson())
    }

    fun toJsonString(): String = toJsonObject().toString()

    fun assistLimitsToJson(onlyGameKind: Int? = null): JSONObject {
        val root = JSONObject()
        val cats = CarCategory.values()
        for (g in 1 until AssistLimits.GAME_COUNT) {
            if (onlyGameKind != null && g != onlyGameKind) continue
            val gKey = gameKey(g) ?: continue
            val gObj = JSONObject()
            for (c in cats) {
                if (!assistLimits.isDefault(g, c)) {
                    gObj.put(c.name, limitSetToJson(assistLimits.get(g, c)))
                }
            }
            if (gObj.length() > 0) {
                root.put(gKey, gObj)
            }
        }
        return root
    }

    fun loadAssistLimitsFromJson(limObj: JSONObject, mergeOnly: Boolean = false, targetGameKind: Int? = null) {
        if (!mergeOnly && targetGameKind == null) {
            assistLimits.resetAll()
        } else if (!mergeOnly && targetGameKind != null) {
            assistLimits.resetGame(targetGameKind)
        }
        val keys = limObj.keys()
        while (keys.hasNext()) {
            val gKey = keys.next()
            val g = gameKindFromKey(gKey) ?: continue
            if (targetGameKind != null && g != targetGameKind) continue
            val gObj = limObj.optJSONObject(gKey) ?: continue
            val cKeys = gObj.keys()
            while (cKeys.hasNext()) {
                val cName = cKeys.next()
                val cat = runCatching { CarCategory.valueOf(cName) }.getOrNull() ?: continue
                val cObj = gObj.optJSONObject(cName) ?: continue
                val def = AssistLimits.defaultFor(g, cat)
                val parsed = limitSetFromJson(cObj, def)
                assistLimits.set(g, cat, parsed)
            }
        }
    }

    fun loadFromJsonString(json: String) {
        if (json.isBlank()) return
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return
        loadFromJsonObject(root)
    }

    fun loadFromJsonObject(root: JSONObject) {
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
        assistLimits.resetAll()
        root.optJSONObject("assistLimits")?.let { loadAssistLimitsFromJson(it) }
        // Legacy "brakeCeilings" key is intentionally ignored and dropped on next save (Section 8A).
    }

    companion object {
        fun gameKey(kind: Int): String? = when (kind) {
            GameKind.FORZA_HORIZON -> "forza_horizon"
            GameKind.FORZA_MOTORSPORT -> "forza_motorsport"
            GameKind.F1 -> "f1"
            GameKind.DIRT -> "dirt"
            else -> null
        }

        fun gameKindFromKey(key: String): Int? = when (key) {
            "forza_horizon" -> GameKind.FORZA_HORIZON
            "forza_motorsport" -> GameKind.FORZA_MOTORSPORT
            "f1" -> GameKind.F1
            "dirt" -> GameKind.DIRT
            else -> null
        }

        fun limitSetToJson(l: AssistLimitSet): JSONObject = JSONObject().apply {
            put("brakeMaxPressureEnabled", l.brakeMaxPressureEnabled)
            put("brakeMaxPressure", l.brakeMaxPressure.toDouble())
            put("lockEnabled", l.lockEnabled)
            put("lockWheelSpeedRatio", l.lockWheelSpeedRatio.toDouble())
            put("lockConfirmMs", l.lockConfirmMs)
            put("brakeLiftStrength", l.brakeLiftStrength.toDouble())
            put("brakeReleasePerSec", l.brakeReleasePerSec.toDouble())
            put("wheelspinEnabled", l.wheelspinEnabled)
            put("wheelspinSlipThreshold", l.wheelspinSlipThreshold.toDouble())
            put("wheelspinConfirmMs", l.wheelspinConfirmMs)
            put("lateralEnabled", l.lateralEnabled)
            put("lateralLimitLow", l.lateralLimitLow.toDouble())
            put("lateralLimitMid", l.lateralLimitMid.toDouble())
            put("lateralLimitHigh", l.lateralLimitHigh.toDouble())
            put("spinCatchEnabled", l.spinCatchEnabled)
            put("spinCatchBetaThreshold", l.spinCatchBetaThreshold.toDouble())
            put("throttleCutStrength", l.throttleCutStrength.toDouble())
            put("throttleReleasePerSec", l.throttleReleasePerSec.toDouble())
        }

        fun limitSetFromJson(o: JSONObject, def: AssistLimitSet): AssistLimitSet = AssistLimitSet(
            brakeMaxPressureEnabled = o.optBoolean("brakeMaxPressureEnabled", def.brakeMaxPressureEnabled),
            brakeMaxPressure = o.optDouble("brakeMaxPressure", def.brakeMaxPressure.toDouble()).toFloat(),
            lockEnabled = o.optBoolean("lockEnabled", def.lockEnabled),
            lockWheelSpeedRatio = o.optDouble("lockWheelSpeedRatio", def.lockWheelSpeedRatio.toDouble()).toFloat(),
            lockConfirmMs = o.optInt("lockConfirmMs", def.lockConfirmMs),
            brakeLiftStrength = o.optDouble("brakeLiftStrength", def.brakeLiftStrength.toDouble()).toFloat(),
            brakeReleasePerSec = o.optDouble("brakeReleasePerSec", def.brakeReleasePerSec.toDouble()).toFloat(),
            wheelspinEnabled = o.optBoolean("wheelspinEnabled", def.wheelspinEnabled),
            wheelspinSlipThreshold = o.optDouble("wheelspinSlipThreshold", def.wheelspinSlipThreshold.toDouble()).toFloat(),
            wheelspinConfirmMs = o.optInt("wheelspinConfirmMs", def.wheelspinConfirmMs),
            lateralEnabled = o.optBoolean("lateralEnabled", def.lateralEnabled),
            lateralLimitLow = o.optDouble("lateralLimitLow", def.lateralLimitLow.toDouble()).toFloat(),
            lateralLimitMid = o.optDouble("lateralLimitMid", def.lateralLimitMid.toDouble()).toFloat(),
            lateralLimitHigh = o.optDouble("lateralLimitHigh", def.lateralLimitHigh.toDouble()).toFloat(),
            spinCatchEnabled = o.optBoolean("spinCatchEnabled", def.spinCatchEnabled),
            spinCatchBetaThreshold = o.optDouble("spinCatchBetaThreshold", def.spinCatchBetaThreshold.toDouble()).toFloat(),
            throttleCutStrength = o.optDouble("throttleCutStrength", def.throttleCutStrength.toDouble()).toFloat(),
            throttleReleasePerSec = o.optDouble("throttleReleasePerSec", def.throttleReleasePerSec.toDouble()).toFloat()
        )
    }
}
