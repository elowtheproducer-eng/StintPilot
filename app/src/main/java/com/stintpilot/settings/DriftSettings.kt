package com.stintpilot.settings

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent
import com.stintpilot.assist.AssistTuning
import com.stintpilot.telemetry.GameKind
import org.json.JSONArray
import org.json.JSONObject

enum class ResolutionTier(val osName: String, val label: String) {
    P720("android", "720p"),
    P1080("windows", "1080p"),
    P1080_HQ_1440("tizen", "1440p60 (HQ)")
}

enum class SteeringStick(val label: String) {
    LEFT_X("Left Stick X"),
    RIGHT_X("Right Stick X")
}

enum class SnapButtonOption(val keyCode: Int, val label: String) {
    L3(KeyEvent.KEYCODE_BUTTON_THUMBL, "L3 (Left Stick Click)"),
    R3(KeyEvent.KEYCODE_BUTTON_THUMBR, "R3 (Right Stick Click)"),
    LB(KeyEvent.KEYCODE_BUTTON_L1, "LB"),
    RB(KeyEvent.KEYCODE_BUTTON_R1, "RB"),
    Y(KeyEvent.KEYCODE_BUTTON_Y, "Y"),
    X(KeyEvent.KEYCODE_BUTTON_X, "X"),
    B(KeyEvent.KEYCODE_BUTTON_B, "B"),
    A(KeyEvent.KEYCODE_BUTTON_A, "A"),
    VIEW(KeyEvent.KEYCODE_BUTTON_SELECT, "View")
}

data class DriftTuning(
    val maxRatePerSec: Float = 2.4f,          // Wheel full-sweep speed at 100% stick (normalized units/s; 2.0 = 1s full lock-to-lock)
    val rateCurveShape: Float = 2.0f,         // Power exponent: >1 gentle near centre, steep near edges
    val stickDeadzone: Float = 0.08f,         // Idle threshold for HOLD
    val crossBoostMultiplier: Float = 1.85f,  // Rate multiplier when pushing against held angle
    val maxLock: Float = 1.0f,                // Cap on virtual wheel value (0.20..1.0)
    val outputCurveGamma: Float = 1.0f,       // Wheel-to-Xbox stick mapping exponent (compensates per-game curve)
    val outputInnerDeadzone: Float = 0.0f,    // Optional per-game inner deadzone lift (0.0..0.25)
    val snapRampMs: Int = 100,                // Center snap ramp duration (0 = instant, default ~100ms)
    val snapStickGateRadius: Float = 0.25f,   // Stick must be within this distance of centre to allow snap
    val snapButton: SnapButtonOption = SnapButtonOption.L3,
    val decayEnabled: Boolean = false,        // Slow return to centre when idle (default OFF per spec)
    val decayDelayMs: Int = 1000,             // 500..2000 ms idle delay before decay starts
    val decaySpeedPerSec: Float = 0.35f,      // Normalized units/s return speed
    val steeringStick: SteeringStick = SteeringStick.LEFT_X,
    val clickEnabled: Boolean = true,
    val clickVolume: Float = 0.65f,
    val borderGlowEnabled: Boolean = true,
    val outputScale: Float = 1.0f,            // Final output gain after curve (0.25..1.5), for games with hot/soft steering
    val invertOutput: Boolean = false,        // Flip steering output direction (display stays unchanged)
    val assist: AssistTuning = AssistTuning(), // Telemetry Drift Assist (Stage 2), saved per preset
    val rumbleEnabled: Boolean = true,        // Master switch for controller rumble
    val rumbleStrength: Float = 1.0f,         // 0..1 master scale on rumble amplitude
    val rumbleBodyEnabled: Boolean = true,    // Play left/right body motor rumble
    val rumbleTriggerEnabled: Boolean = true, // Emulate left/right trigger rumble on body motors
    val rumbleBodyStrength: Float = 1.0f,     // 0..1 body rumble scale
    val rumbleTriggerStrength: Float = 1.0f,  // 0..1 trigger rumble scale
    val rumbleTriggerPulseMs: Int = 30,       // Trigger pulse width (20..120 ms)
    val rumbleMirror: Boolean = false,        // Swap left and right motors
    val invertLeftX: Boolean = false,
    val invertLeftY: Boolean = false,
    val invertRightX: Boolean = false,
    val invertRightY: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("maxRatePerSec", maxRatePerSec.toDouble())
        put("rateCurveShape", rateCurveShape.toDouble())
        put("stickDeadzone", stickDeadzone.toDouble())
        put("crossBoostMultiplier", crossBoostMultiplier.toDouble())
        put("maxLock", maxLock.toDouble())
        put("outputCurveGamma", outputCurveGamma.toDouble())
        put("outputInnerDeadzone", outputInnerDeadzone.toDouble())
        put("snapRampMs", snapRampMs)
        put("snapStickGateRadius", snapStickGateRadius.toDouble())
        put("snapButton", snapButton.name)
        put("decayEnabled", decayEnabled)
        put("decayDelayMs", decayDelayMs)
        put("decaySpeedPerSec", decaySpeedPerSec.toDouble())
        put("steeringStick", steeringStick.name)
        put("clickEnabled", clickEnabled)
        put("clickVolume", clickVolume.toDouble())
        put("borderGlowEnabled", borderGlowEnabled)
        put("outputScale", outputScale.toDouble())
        put("invertOutput", invertOutput)
        put("assist", assist.toJson())
        put("rumbleEnabled", rumbleEnabled)
        put("rumbleStrength", rumbleStrength.toDouble())
        put("rumbleBodyEnabled", rumbleBodyEnabled)
        put("rumbleTriggerEnabled", rumbleTriggerEnabled)
        put("rumbleBodyStrength", rumbleBodyStrength.toDouble())
        put("rumbleTriggerStrength", rumbleTriggerStrength.toDouble())
        put("rumbleTriggerPulseMs", rumbleTriggerPulseMs)
        put("rumbleMirror", rumbleMirror)
        put("invertLeftX", invertLeftX)
        put("invertLeftY", invertLeftY)
        put("invertRightX", invertRightX)
        put("invertRightY", invertRightY)
    }

    companion object {
        fun fromJson(obj: JSONObject): DriftTuning = DriftTuning(
            maxRatePerSec = obj.optDouble("maxRatePerSec", 2.4).toFloat().coerceIn(0.4f, 6.0f),
            rateCurveShape = obj.optDouble("rateCurveShape", 2.0).toFloat().coerceIn(1.0f, 4.0f),
            stickDeadzone = obj.optDouble("stickDeadzone", 0.08).toFloat().coerceIn(0.02f, 0.30f),
            crossBoostMultiplier = obj.optDouble("crossBoostMultiplier", 1.85).toFloat().coerceIn(1.0f, 4.0f),
            maxLock = obj.optDouble("maxLock", 1.0).toFloat().coerceIn(0.20f, 1.0f),
            outputCurveGamma = obj.optDouble("outputCurveGamma", 1.0).toFloat().coerceIn(0.4f, 2.5f),
            outputInnerDeadzone = obj.optDouble("outputInnerDeadzone", 0.0).toFloat().coerceIn(0f, 0.25f),
            snapRampMs = obj.optInt("snapRampMs", 100).coerceIn(0, 400),
            snapStickGateRadius = obj.optDouble("snapStickGateRadius", 0.25).toFloat().coerceIn(0.05f, 1.0f),
            snapButton = runCatching {
                SnapButtonOption.valueOf(obj.optString("snapButton", SnapButtonOption.L3.name))
            }.getOrDefault(SnapButtonOption.L3),
            decayEnabled = obj.optBoolean("decayEnabled", false),
            decayDelayMs = obj.optInt("decayDelayMs", 1000).coerceIn(250, 3000),
            decaySpeedPerSec = obj.optDouble("decaySpeedPerSec", 0.35).toFloat().coerceIn(0.05f, 2.0f),
            steeringStick = runCatching {
                SteeringStick.valueOf(obj.optString("steeringStick", SteeringStick.LEFT_X.name))
            }.getOrDefault(SteeringStick.LEFT_X),
            clickEnabled = obj.optBoolean("clickEnabled", true),
            clickVolume = obj.optDouble("clickVolume", 0.65).toFloat().coerceIn(0f, 1f),
            borderGlowEnabled = obj.optBoolean("borderGlowEnabled", true),
            outputScale = obj.optDouble("outputScale", 1.0).toFloat().coerceIn(0.25f, 1.5f),
            invertOutput = obj.optBoolean("invertOutput", false),
            assist = obj.optJSONObject("assist")?.let { AssistTuning.fromJson(it) } ?: AssistTuning(),
            rumbleEnabled = obj.optBoolean("rumbleEnabled", true),
            rumbleStrength = obj.optDouble("rumbleStrength", 1.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f },
            rumbleBodyEnabled = obj.optBoolean("rumbleBodyEnabled", true),
            rumbleTriggerEnabled = obj.optBoolean("rumbleTriggerEnabled", true),
            rumbleBodyStrength = obj.optDouble("rumbleBodyStrength", 1.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f },
            rumbleTriggerStrength = obj.optDouble("rumbleTriggerStrength", 1.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 1f },
            rumbleTriggerPulseMs = obj.optInt("rumbleTriggerPulseMs", 30).coerceIn(20, 120),
            rumbleMirror = obj.optBoolean("rumbleMirror", false),
            invertLeftX = obj.optBoolean("invertLeftX", false),
            invertLeftY = obj.optBoolean("invertLeftY", false),
            invertRightX = obj.optBoolean("invertRightX", false),
            invertRightY = obj.optBoolean("invertRightY", false)
        )
    }
}

data class DriftPreset(
    val id: String,
    val name: String,
    val tuning: DriftTuning,
    val gameKind: Int = GameKind.UNKNOWN
)

object DriftSettings {
    private const val PREFS_NAME = "driftmode_settings"
    private lateinit var prefs: SharedPreferences

    // Streaming & low-latency pipeline settings (poached from Gyrostream)
    @Volatile var resolutionTier: ResolutionTier = ResolutionTier.P720
    @Volatile var inputRateHz: Int = 250 // 125 or 250 Hz
    @Volatile var inputGateEnabled: Boolean = true
    @Volatile var netTierAEnabled: Boolean = true
    @Volatile var adpfEnabled: Boolean = true
    @Volatile var osHintsEnabled: Boolean = true
    @Volatile var wifiLowLatencyLock: Boolean = true
    @Volatile var mediaDiet: Boolean = true
    @Volatile var videoBitrateCapMbps: Int = 2

    // Active Drift Mode tuning & lock
    @Volatile var tuning: DriftTuning = DriftTuning()
    @Volatile var settingsLocked: Boolean = false
    @Volatile var autoSwitchProfiles: Boolean = true
    @Volatile var activePresetId: String = "forza_horizon"
    @Volatile var presets: List<DriftPreset> = defaultPresets()

    private fun defaultPresets(): List<DriftPreset> = listOf(
        DriftPreset(
            id = "forza_horizon",
            name = "Forza Horizon",
            gameKind = GameKind.FORZA_HORIZON,
            tuning = DriftTuning(
                maxRatePerSec = 2.4f,
                rateCurveShape = 2.0f,
                stickDeadzone = 0.08f,
                crossBoostMultiplier = 1.85f,
                maxLock = 1.0f,
                outputCurveGamma = 1.0f,
                outputInnerDeadzone = 0.0f,
                snapRampMs = 100,
                snapStickGateRadius = 0.25f
            )
        ),
        DriftPreset(
            id = "forza_motorsport",
            name = "Forza Motorsport",
            gameKind = GameKind.FORZA_MOTORSPORT,
            tuning = DriftTuning(
                maxRatePerSec = 2.1f,
                rateCurveShape = 2.2f,
                stickDeadzone = 0.08f,
                crossBoostMultiplier = 2.0f,
                maxLock = 0.90f,
                outputCurveGamma = 0.95f,
                outputInnerDeadzone = 0.02f,
                snapRampMs = 110,
                snapStickGateRadius = 0.22f
            )
        ),
        DriftPreset(
            id = "f1",
            name = "EA F1",
            gameKind = GameKind.F1,
            tuning = DriftTuning(
                assist = AssistTuning(
                    pedalAssistEnabled = true,
                    pedalStrength = 1.0f,
                    brakeAssistScale = 1.0f,
                    throttleAssistScale = 0.90f
                )
            )
        ),
        DriftPreset(
            id = "dirt",
            name = "DiRT / WRC / GRID",
            gameKind = GameKind.DIRT,
            tuning = DriftTuning(
                assist = AssistTuning(
                    pedalAssistEnabled = true,
                    pedalStrength = 0.95f,
                    brakeAssistScale = 0.90f,
                    throttleAssistScale = 0.85f
                )
            )
        ),
        DriftPreset(
            id = "carx_drift",
            name = "CarX Drift Racing",
            tuning = DriftTuning(
                maxRatePerSec = 2.8f,
                rateCurveShape = 1.8f,
                stickDeadzone = 0.07f,
                crossBoostMultiplier = 2.1f,
                maxLock = 1.0f,
                outputCurveGamma = 1.05f,
                outputInnerDeadzone = 0.03f,
                snapRampMs = 90,
                snapStickGateRadius = 0.25f
            )
        ),
        DriftPreset(
            id = "assetto_corsa",
            name = "Assetto Corsa",
            tuning = DriftTuning(
                maxRatePerSec = 1.9f,
                rateCurveShape = 2.3f,
                stickDeadzone = 0.07f,
                crossBoostMultiplier = 1.9f,
                maxLock = 0.95f,
                outputCurveGamma = 0.90f,
                outputInnerDeadzone = 0.04f,
                snapRampMs = 120,
                snapStickGateRadius = 0.20f
            )
        )
    )

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    fun load() {
        if (!::prefs.isInitialized) return
        val resIdx = prefs.getInt("res_tier", 0).coerceIn(0, ResolutionTier.entries.lastIndex)
        resolutionTier = ResolutionTier.entries[resIdx]
        inputRateHz = if (prefs.getInt("input_rate_hz", 250) == 125) 125 else 250
        inputGateEnabled = prefs.getBoolean("input_gate", true)
        netTierAEnabled = prefs.getBoolean("net_tier_a", true)
        adpfEnabled = prefs.getBoolean("adpf", true)
        osHintsEnabled = prefs.getBoolean("os_hints", true)
        wifiLowLatencyLock = prefs.getBoolean("wifi_lock", true)
        mediaDiet = prefs.getBoolean("media_diet", true)
        videoBitrateCapMbps = prefs.getInt("video_bitrate_cap_mbps", 2).coerceIn(1, 150)
        settingsLocked = prefs.getBoolean("settings_locked", false)
        autoSwitchProfiles = prefs.getBoolean("auto_switch_profiles", true)
        activePresetId = prefs.getString("active_preset_id", "forza_horizon") ?: "forza_horizon"

        val tuningStr = prefs.getString("active_tuning", null)
        if (!tuningStr.isNullOrBlank()) {
            runCatching { tuning = DriftTuning.fromJson(JSONObject(tuningStr)) }
        }

        val presetsStr = prefs.getString("presets_json", null)
        if (!presetsStr.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(presetsStr)
                val loaded = ArrayList<DriftPreset>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.getString("id")
                    val gk = if (o.has("gameKind")) o.optInt("gameKind", GameKind.UNKNOWN) else inferGameKind(id)
                    loaded += DriftPreset(
                        id = id,
                        name = o.getString("name"),
                        tuning = DriftTuning.fromJson(o.getJSONObject("tuning")),
                        gameKind = gk
                    )
                }
                for (def in defaultPresets()) {
                    if (def.gameKind != GameKind.UNKNOWN && loaded.none { it.gameKind == def.gameKind }) {
                        loaded += def
                    }
                }
                if (loaded.isNotEmpty()) presets = loaded
            }
        }
    }

    private fun inferGameKind(id: String): Int = when {
        id.contains("horizon") -> GameKind.FORZA_HORIZON
        id.contains("motorsport") -> GameKind.FORZA_MOTORSPORT
        id == "f1" || id.startsWith("f1_") -> GameKind.F1
        id == "dirt" || id.startsWith("dirt_") -> GameKind.DIRT
        else -> GameKind.UNKNOWN
    }

    fun save() {
        if (!::prefs.isInitialized) return
        val presetsArr = JSONArray().apply {
            for (p in presets) {
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("gameKind", p.gameKind)
                    put("tuning", p.tuning.toJson())
                })
            }
        }
        prefs.edit()
            .putInt("res_tier", resolutionTier.ordinal)
            .putInt("input_rate_hz", inputRateHz)
            .putBoolean("input_gate", inputGateEnabled)
            .putBoolean("net_tier_a", netTierAEnabled)
            .putBoolean("adpf", adpfEnabled)
            .putBoolean("os_hints", osHintsEnabled)
            .putBoolean("wifi_lock", wifiLowLatencyLock)
            .putBoolean("media_diet", mediaDiet)
            .putInt("video_bitrate_cap_mbps", videoBitrateCapMbps.coerceIn(1, 150))
            .putBoolean("settings_locked", settingsLocked)
            .putBoolean("auto_switch_profiles", autoSwitchProfiles)
            .putString("active_preset_id", activePresetId)
            .putString("active_tuning", tuning.toJson().toString())
            .putString("presets_json", presetsArr.toString())
            .apply()
    }

    @Synchronized

    fun getConsoleMediaLevel(consoleId: String): Int {
        val def = if (mediaDiet) 0 else 2
        if (!::prefs.isInitialized || consoleId.isBlank()) return def
        return prefs.getInt("media_level_$consoleId", def).coerceIn(0, 2)
    }

    fun setConsoleMediaLevel(consoleId: String, level: Int) {
        if (!::prefs.isInitialized || consoleId.isBlank()) return
        prefs.edit().putInt("media_level_$consoleId", level.coerceIn(0, 2)).apply()
    }

    fun activePreset(): DriftPreset =
        presets.firstOrNull { it.id == activePresetId }
            ?: presets.firstOrNull()
            ?: DriftPreset("custom", "Custom", tuning, GameKind.UNKNOWN)

    @Synchronized
    fun selectPreset(presetId: String) {
        val match = presets.firstOrNull { it.id == presetId } ?: return
        activePresetId = match.id
        tuning = match.tuning
        save()
    }

    @Synchronized
    fun updateActiveTuning(transform: (DriftTuning) -> DriftTuning) {
        val next = transform(tuning)
        tuning = next
        val updated = presets.toMutableList()
        val idx = updated.indexOfFirst { it.id == activePresetId }
        if (idx >= 0) {
            updated[idx] = updated[idx].copy(tuning = next)
            presets = updated
        }
        save()
    }

    @Synchronized
    fun updateActivePreset(name: String, gameKind: Int) {
        val clean = name.trim().ifEmpty { activePreset().name }
        val updated = presets.toMutableList()
        val idx = updated.indexOfFirst { it.id == activePresetId }
        if (idx >= 0) {
            updated[idx] = updated[idx].copy(name = clean, gameKind = gameKind, tuning = tuning)
            presets = updated
            save()
        }
    }

    @Synchronized
    fun copyActivePreset(newName: String, gameKind: Int): DriftPreset {
        val clean = newName.trim().ifEmpty { "${activePreset().name} Copy" }
        val baseId = clean.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "custom" }
        var id = baseId
        var n = 2
        while (presets.any { it.id == id }) {
            id = "${baseId}_${n++}"
        }
        val item = DriftPreset(id = id, name = clean, tuning = tuning, gameKind = gameKind)
        presets = presets + item
        activePresetId = id
        save()
        return item
    }

    @Synchronized
    fun deletePreset(presetId: String): Boolean {
        if (presets.size <= 1) return false
        val updated = presets.filterNot { it.id == presetId }
        if (updated.size == presets.size) return false
        presets = updated
        if (activePresetId == presetId) {
            val first = updated.first()
            activePresetId = first.id
            tuning = first.tuning
        }
        save()
        return true
    }

    @Synchronized
    fun autoSelectForGame(gameKind: Int): DriftPreset? {
        if (!autoSwitchProfiles || gameKind == GameKind.UNKNOWN) return null
        val cur = presets.firstOrNull { it.id == activePresetId }
        if (cur != null && cur.gameKind == gameKind) return null
        val match = presets.firstOrNull { it.gameKind == gameKind }
        if (match != null) {
            activePresetId = match.id
            tuning = match.tuning
            save()
            return match
        }
        val def = defaultPresets().firstOrNull { it.gameKind == gameKind }
            ?: DriftPreset(
                id = "game_$gameKind",
                name = gameKindLabel(gameKind),
                tuning = tuning,
                gameKind = gameKind
            )
        presets = presets + def
        activePresetId = def.id
        tuning = def.tuning
        save()
        return def
    }

    fun gameKindLabel(kind: Int): String = when (kind) {
        GameKind.FORZA_HORIZON -> "Forza Horizon"
        GameKind.FORZA_MOTORSPORT -> "Forza Motorsport"
        GameKind.F1 -> "EA F1"
        GameKind.DIRT -> "DiRT / WRC / GRID"
        else -> "Any / Custom"
    }

    @Synchronized
    fun saveCurrentAsPreset(name: String, gameKind: Int = GameKind.UNKNOWN) {
        val clean = name.trim().ifEmpty { "Custom" }
        val id = clean.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "custom" }
        val updated = presets.toMutableList()
        val existingIdx = updated.indexOfFirst { it.id == id }
        val item = DriftPreset(id = id, name = clean, tuning = tuning, gameKind = gameKind)
        if (existingIdx >= 0) {
            updated[existingIdx] = item
        } else {
            updated.add(item)
        }
        presets = updated
        activePresetId = id
        save()
    }

    @Synchronized
    fun exportControllerJson(): JSONObject = JSONObject().apply {
        put("activePresetId", activePresetId)
        put("autoSwitchProfiles", autoSwitchProfiles)
        put("tuning", tuning.toJson())
        put("presets", JSONArray().apply {
            for (p in presets) {
                put(JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("gameKind", p.gameKind)
                    put("tuning", p.tuning.toJson())
                })
            }
        })
    }

    @Synchronized
    fun applyControllerJson(obj: JSONObject, replace: Boolean) {
        if (replace) {
            presets = defaultPresets()
            activePresetId = "forza_horizon"
            tuning = DriftTuning()
            autoSwitchProfiles = true
        }
        if (obj.has("autoSwitchProfiles")) {
            autoSwitchProfiles = obj.optBoolean("autoSwitchProfiles", autoSwitchProfiles)
        }
        obj.optJSONArray("presets")?.let { arr ->
            val current = if (replace) mutableListOf<DriftPreset>() else presets.toMutableList()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isBlank()) continue
                val name = o.optString("name", id)
                val gk = if (o.has("gameKind")) o.optInt("gameKind", GameKind.UNKNOWN) else inferGameKind(id)
                val tObj = o.optJSONObject("tuning") ?: continue
                val item = DriftPreset(id = id, name = name, tuning = DriftTuning.fromJson(tObj), gameKind = gk)
                val idx = current.indexOfFirst { it.id == id }
                if (idx >= 0) current[idx] = item else current += item
            }
            if (current.isNotEmpty()) presets = current
        }
        val reqActive = obj.optString("activePresetId", "")
        if (reqActive.isNotBlank() && presets.any { it.id == reqActive }) {
            activePresetId = reqActive
        }
        obj.optJSONObject("tuning")?.let { tObj ->
            tuning = DriftTuning.fromJson(tObj)
        }
        save()
    }

    @Synchronized
    fun resetControllerSettings() {
        presets = defaultPresets()
        activePresetId = "forza_horizon"
        tuning = presets.first().tuning
        autoSwitchProfiles = true
        save()
    }
}
