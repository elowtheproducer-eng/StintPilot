package com.stintpilot.strategy

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared pure-Kotlin types for run identification, stints, markers, setup card,
 * and per-lap race checkpointing (Sections 10A, 10B, 10C, 10H, 2.5).
 */
enum class MarkerKind(val label: String, val excludesFromLearner: Boolean, val autoDetectedDefault: Boolean = false) {
    CRASH("Crashed / hit wall", true),
    OFF_TRACK("Off track / cut corner", true),
    SPIN("Spun / lost the car", true),
    TYRES_FELL_OFF("Tyres just fell off", false),
    TYRES_GOOD("Tyres feel good", false),
    TYRES_WORN("Tyres feel worn", false),
    TYRES_GONE("Tyres feel gone", false),
    FELT_UNDERSTEER("Felt understeer", false),
    FELT_OVERSTEER("Felt oversteer", false),
    FELT_LOCKUP("Felt lock-up", false),
    FELT_WHEELSPIN("Felt wheelspin", false),
    ASSIST_HELPED("Assist helped", false),
    ASSIST_WRONG_BRAKE("Assist felt wrong (brake)", false),
    ASSIST_WRONG_THROTTLE("Assist felt wrong (throttle)", false),
    ASSIST_WRONG_STEER("Assist felt wrong (steering)", false),
    SHIFT_EARLY("Shift too early", false),
    SHIFT_LATE("Shift too late", false),
    SHIFT_MISSED("Shift missed", false),
    SHIFT_WRONG("Wrong shift", false),
    CLUTCH_MACRO_FAILED("Clutch macro failed", false),
    INPUT_LAG_FELT("Input lag felt", false),
    LIFTED_ON_PURPOSE("Lifted / coasted on purpose", true),
    SLOW_ON_PURPOSE("Slow on purpose", true),
    IGNORE_LAP("Ignore this lap", true),
    PAUSED_OR_AWAY("Paused or away", true),
    RESTART_OR_REWIND("Restarted or rewound", true),
    FREE_NOTE("Note", false),
    AUTO_COLLISION("Auto: collision", true, autoDetectedDefault = true),
    AUTO_DAMAGE("Auto: damage jump", true, autoDetectedDefault = true),
    AUTO_INVALID_LAP("Auto: invalid lap", true, autoDetectedDefault = true),
    AUTO_FLASHBACK("Auto: flashback", true, autoDetectedDefault = true)
}

data class DriverMarker(
    val id: Long,
    val kind: MarkerKind,
    val wallMs: Long,
    val sessionTimeS: Float,
    val lookbackS: Int,
    val effectiveSessionTimeS: Float,
    val lapNumber: Int,
    val lapDistanceM: Float,
    val note: String = "",
    val autoDetected: Boolean = kind.autoDetectedDefault,
    val confirmed: Boolean = !kind.autoDetectedDefault
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("kind", kind.name)
        put("wallMs", wallMs)
        put("sessionTimeS", sessionTimeS.toDouble())
        put("lookbackS", lookbackS)
        put("effectiveSessionTimeS", effectiveSessionTimeS.toDouble())
        put("lapNumber", lapNumber)
        put("lapDistanceM", lapDistanceM.toDouble())
        if (note.isNotEmpty()) put("note", note)
        put("autoDetected", autoDetected)
        put("confirmed", confirmed)
    }

    companion object {
        fun fromJson(obj: JSONObject): DriverMarker? {
            val kind = runCatching { MarkerKind.valueOf(obj.optString("kind", "")) }.getOrNull() ?: return null
            return DriverMarker(
                id = obj.optLong("id", 0L),
                kind = kind,
                wallMs = obj.optLong("wallMs", 0L),
                sessionTimeS = obj.optDouble("sessionTimeS", 0.0).toFloat(),
                lookbackS = obj.optInt("lookbackS", 0),
                effectiveSessionTimeS = obj.optDouble("effectiveSessionTimeS", 0.0).toFloat(),
                lapNumber = obj.optInt("lapNumber", 0),
                lapDistanceM = obj.optDouble("lapDistanceM", 0.0).toFloat(),
                note = obj.optString("note", ""),
                autoDetected = obj.optBoolean("autoDetected", kind.autoDetectedDefault),
                confirmed = obj.optBoolean("confirmed", !kind.autoDetectedDefault)
            )
        }
    }
}

data class SessionSetupCard(
    val runId: String = "",
    val controllerType: String = "Controller", // "Controller" or "Wheel"
    val inputStreamed: Boolean = true,
    val gameTireWearSetting: String = "Standard",
    val gameFuelBurnSetting: String = "Standard",
    val gameDamageSetting: String = "Standard",
    val aiDifficulty: String = "",
    val trackConditionsNote: String = "",
    val runPurpose: String = "Race", // "Race", "Test", "Soak"
    val manualTotalLaps: Int = 0,
    val manualCompound: String = "",
    val manualTrackId: Int = -1
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("runId", runId)
        put("controllerType", controllerType)
        put("inputStreamed", inputStreamed)
        put("gameTireWearSetting", gameTireWearSetting)
        put("gameFuelBurnSetting", gameFuelBurnSetting)
        put("gameDamageSetting", gameDamageSetting)
        put("aiDifficulty", aiDifficulty)
        put("trackConditionsNote", trackConditionsNote)
        put("runPurpose", runPurpose)
        put("manualTotalLaps", manualTotalLaps)
        put("manualCompound", manualCompound)
        put("manualTrackId", manualTrackId)
    }

    companion object {
        fun fromJson(obj: JSONObject?): SessionSetupCard {
            if (obj == null) return SessionSetupCard()
            return SessionSetupCard(
                runId = obj.optString("runId", ""),
                controllerType = obj.optString("controllerType", "Controller"),
                inputStreamed = obj.optBoolean("inputStreamed", true),
                gameTireWearSetting = obj.optString("gameTireWearSetting", "Standard"),
                gameFuelBurnSetting = obj.optString("gameFuelBurnSetting", "Standard"),
                gameDamageSetting = obj.optString("gameDamageSetting", "Standard"),
                aiDifficulty = obj.optString("aiDifficulty", ""),
                trackConditionsNote = obj.optString("trackConditionsNote", ""),
                runPurpose = obj.optString("runPurpose", "Race"),
                manualTotalLaps = obj.optInt("manualTotalLaps", 0),
                manualCompound = obj.optString("manualCompound", ""),
                manualTrackId = obj.optInt("manualTrackId", -1)
            )
        }
    }
}

data class StintRecord(
    val stintNumber: Int,
    val startLap: Int,
    val endLap: Int,
    val compound: String,
    val startWearPct: Float,
    val endWearPct: Float,
    val cleanLaps: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("stintNumber", stintNumber)
        put("startLap", startLap)
        put("endLap", endLap)
        put("compound", compound)
        put("startWearPct", startWearPct.toDouble())
        put("endWearPct", endWearPct.toDouble())
        put("cleanLaps", cleanLaps)
    }

    companion object {
        fun fromJson(obj: JSONObject): StintRecord = StintRecord(
            stintNumber = obj.optInt("stintNumber", 1),
            startLap = obj.optInt("startLap", 1),
            endLap = obj.optInt("endLap", 1),
            compound = obj.optString("compound", ""),
            startWearPct = obj.optDouble("startWearPct", 0.0).toFloat(),
            endWearPct = obj.optDouble("endWearPct", 0.0).toFloat(),
            cleanLaps = obj.optInt("cleanLaps", 0)
        )
    }
}

/**
 * Per-lap race checkpoint (2.5 rule 8, 10H) saved off the input thread.
 */
data class RaceCheckpoint(
    val runId: String,
    val partNumber: Int,
    val gameKind: Int,
    val trackId: Int,
    val sessionUid: Long,
    val currentLap: Int,
    val totalLaps: Int,
    val mode: StrategyMode,
    val modeLevel: ModeLevel,
    val fuelBaselinePct: Float,
    val wearBaselinePct: Float,
    val shiftSessionOffsetRpm: Int,
    val plannedStops: Int,
    val plannedStopLaps: List<Int>,
    val targetStintLaps: Int,
    val stints: List<StintRecord>,
    val savedAtWallMs: Long
) {
    fun toJsonString(): String = JSONObject().apply {
        put("runId", runId)
        put("partNumber", partNumber)
        put("gameKind", gameKind)
        put("trackId", trackId)
        put("sessionUid", sessionUid)
        put("currentLap", currentLap)
        put("totalLaps", totalLaps)
        put("mode", mode.name)
        put("modeLevel", modeLevel.name)
        put("fuelBaselinePct", fuelBaselinePct.toDouble())
        put("wearBaselinePct", wearBaselinePct.toDouble())
        put("shiftSessionOffsetRpm", shiftSessionOffsetRpm)
        put("plannedStops", plannedStops)
        put("plannedStopLaps", JSONArray(plannedStopLaps))
        put("targetStintLaps", targetStintLaps)
        put("stints", JSONArray().apply { stints.forEach { put(it.toJson()) } })
        put("savedAtWallMs", savedAtWallMs)
    }.toString(2)

    companion object {
        fun fromJsonString(raw: String): RaceCheckpoint? = runCatching {
            val obj = JSONObject(raw)
            val runId = obj.optString("runId", "").trim()
            if (runId.isEmpty()) return null
            val stopLaps = ArrayList<Int>()
            obj.optJSONArray("plannedStopLaps")?.let { arr ->
                for (i in 0 until arr.length()) stopLaps += arr.optInt(i, 0)
            }
            val stintList = ArrayList<StintRecord>()
            obj.optJSONArray("stints")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { stintList += StintRecord.fromJson(it) }
                }
            }
            RaceCheckpoint(
                runId = runId,
                partNumber = obj.optInt("partNumber", 1),
                gameKind = obj.optInt("gameKind", 0),
                trackId = obj.optInt("trackId", -1),
                sessionUid = obj.optLong("sessionUid", 0L),
                currentLap = obj.optInt("currentLap", 0),
                totalLaps = obj.optInt("totalLaps", 0),
                mode = runCatching { StrategyMode.valueOf(obj.optString("mode", "PUSH")) }.getOrDefault(StrategyMode.PUSH),
                modeLevel = runCatching { ModeLevel.valueOf(obj.optString("modeLevel", "BASE")) }.getOrDefault(ModeLevel.BASE),
                fuelBaselinePct = obj.optDouble("fuelBaselinePct", 0.0).toFloat(),
                wearBaselinePct = obj.optDouble("wearBaselinePct", 0.0).toFloat(),
                shiftSessionOffsetRpm = obj.optInt("shiftSessionOffsetRpm", 0),
                plannedStops = obj.optInt("plannedStops", 0),
                plannedStopLaps = stopLaps,
                targetStintLaps = obj.optInt("targetStintLaps", 0),
                stints = stintList,
                savedAtWallMs = obj.optLong("savedAtWallMs", 0L)
            )
        }.getOrNull()
    }
}
