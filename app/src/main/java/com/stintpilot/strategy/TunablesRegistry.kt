package com.stintpilot.strategy

import com.stintpilot.assist.AssistLimits
import org.json.JSONArray
import org.json.JSONObject

enum class TunableType { BOOL, INT, FLOAT, STRING, ENUM }

enum class DefaultSource(val label: String) {
    MEASURED("measured from logs"),
    GAME_DATA("from game data"),
    COMMUNITY_UNVERIFIED("community value, unverified"),
    DESIGN_DEFAULT("design default, not yet measured")
}

enum class AppliesWhen(val label: String) {
    LIVE("live"),
    NEXT_LAP("next lap"),
    NEXT_SESSION("next session")
}

enum class TunableGroup(val label: String) {
    AUTO_SHIFT("Auto-shift"),
    CLUTCH_MACRO("Clutch & macro (Forza)"),
    CONTROLS("Controls"),
    MODES_LEVELS("Modes & levels"),
    FUEL("Fuel"),
    TYRES("Tyres"),
    RACE_PLAN("Race plan"),
    SAFETY_TRIMS("Safety trims"),
    LINK_LATENCY("Link & latency"),
    HUD_VOICE("HUD & voice"),
    PHONE_HEALTH("Phone health"),
    MARKERS_TEST("Markers & test"),
    LOGGING_STORAGE("Logging & storage"),
    BACKUP_RESTORE("Backup & restore")
}

data class TunableDef(
    val key: String,
    val group: TunableGroup,
    val label: String,
    val unit: String,
    val type: TunableType,
    val defaultValue: Any,
    val min: Double = 0.0,
    val max: Double = 1.0,
    val step: Double = 1.0,
    val defaultSource: DefaultSource = DefaultSource.DESIGN_DEFAULT,
    val sourceNote: String = "",
    val applies: AppliesWhen = AppliesWhen.LIVE,
    val safeWhileDriving: Boolean = true,
    val description: String = "",
    val usedBy: String = "",
    val enumOptions: List<String> = emptyList(),
    val carScoped: Boolean = false
) {
    fun clamp(raw: Any): Any = when (type) {
        TunableType.BOOL -> when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> raw.equals("true", ignoreCase = true) || raw == "1"
            else -> defaultValue as Boolean
        }
        TunableType.INT -> {
            val v = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.toDoubleOrNull() ?: (defaultValue as Number).toDouble()
                else -> (defaultValue as Number).toDouble()
            }
            val safe = if (v.isFinite()) v else (defaultValue as Number).toDouble()
            safe.coerceIn(min, max).toInt()
        }
        TunableType.FLOAT -> {
            val v = when (raw) {
                is Number -> raw.toDouble()
                is String -> raw.toDoubleOrNull() ?: (defaultValue as Number).toDouble()
                else -> (defaultValue as Number).toDouble()
            }
            val safe = if (v.isFinite()) v else (defaultValue as Number).toDouble()
            safe.coerceIn(min, max).toFloat()
        }
        TunableType.STRING -> raw.toString()
        TunableType.ENUM -> {
            val s = raw.toString()
            if (enumOptions.isEmpty() || s in enumOptions) s else defaultValue.toString()
        }
    }

    fun formatDefault(): String {
        val base = when (type) {
            TunableType.FLOAT -> String.format(java.util.Locale.US, "%.2f", (defaultValue as Number).toDouble())
            else -> defaultValue.toString()
        }
        val u = if (unit.isNotEmpty()) " $unit" else ""
        val note = if (sourceNote.isNotEmpty()) " ($sourceNote)" else ""
        return "$base$u — ${defaultSource.label}$note"
    }
}

data class TunableChange(
    val key: String,
    val oldValue: String,
    val newValue: String,
    val source: String, // "screen", "file", "nudge", "calibrate", "reset", "restore"
    val timestampMs: Long
)

/**
 * Immutable zero-allocation snapshot of all tunable values for the input thread (`drift-input`).
 * Swapped atomically when any value changes.
 */
class TunableSnapshot(
    private val floats: FloatArray,
    private val ints: IntArray,
    private val bools: BooleanArray,
    private val strings: Array<String>,
    private val floatIndex: Map<String, Int>,
    private val intIndex: Map<String, Int>,
    private val boolIndex: Map<String, Int>,
    private val stringIndex: Map<String, Int>
) {
    fun getFloat(key: String, fallback: Float = 0f): Float {
        val idx = floatIndex[key] ?: return fallback
        return floats[idx]
    }

    fun getInt(key: String, fallback: Int = 0): Int {
        val idx = intIndex[key] ?: return fallback
        return ints[idx]
    }

    fun getBool(key: String, fallback: Boolean = false): Boolean {
        val idx = boolIndex[key] ?: return fallback
        return bools[idx]
    }

    fun getString(key: String, fallback: String = ""): String {
        val idx = stringIndex[key] ?: return fallback
        return strings[idx]
    }
}

/**
 * Single source of truth for every tunable in StintPilot (Part 2.2, Part 5, 10G).
 * Pure Kotlin, zero Android imports, unit-tested.
 */
object TunablesRegistry {
    private val defsList = ArrayList<TunableDef>(160)
    private val defsMap = LinkedHashMap<String, TunableDef>(160)

    private fun reg(def: TunableDef) {
        defsList += def
        defsMap[def.key] = def
    }

    init {
        registerAll()
    }

    val all: List<TunableDef> get() = defsList
    fun get(key: String): TunableDef? = defsMap[key]
    fun byGroup(group: TunableGroup): List<TunableDef> = defsList.filter { it.group == group }

    private fun registerAll() {
        // ---- 1. Auto-shift (11A, 11B, 11E, 11G) ----
        reg(TunableDef("autoshift.enabled", TunableGroup.AUTO_SHIFT, "Auto-shift enabled", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Master switch for automatic upshifts (upshift only; downshifts remain manual).", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.rpm_offset", TunableGroup.AUTO_SHIFT, "Global RPM offset", "rpm", TunableType.INT, 0, -1500.0, 1500.0, 25.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Global offset added to the learned crossover or fallback upshift RPM.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.nudge_step_rpm", TunableGroup.AUTO_SHIFT, "RPM nudge step", "rpm", TunableType.INT, 100, 25.0, 500.0, 25.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Step size for live Earlier / Later shift nudge buttons.", usedBy = "Auto-shifter / HUD"))
        reg(TunableDef("autoshift.min_throttle", TunableGroup.AUTO_SHIFT, "Minimum throttle gate", "%", TunableType.FLOAT, 90f, 30.0, 100.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Auto-upshift only fires above this throttle unless rev limiter protection triggers.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.min_speed_mps", TunableGroup.AUTO_SHIFT, "Minimum speed", "m/s", TunableType.FLOAT, 8f, 0.0, 60.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum car speed required for auto-upshift.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.min_interval_ms", TunableGroup.AUTO_SHIFT, "Minimum shift interval", "ms", TunableType.INT, 250, 80.0, 1500.0, 25.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum lockout time between consecutive upshifts.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.downshift_hold_ms", TunableGroup.AUTO_SHIFT, "Hold after manual downshift", "ms", TunableType.INT, 450, 100.0, 2000.0, 50.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Wait time after your manual downshift before auto-upshift can fire.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.confirm_timeout_ms", TunableGroup.AUTO_SHIFT, "Shift confirm timeout", "ms", TunableType.INT, 450, 120.0, 1500.0, 25.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Time to wait for telemetry gear change before logging a missed shift.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.latency_override_ms", TunableGroup.AUTO_SHIFT, "Actuation delay override", "ms", TunableType.INT, 0, 0.0, 500.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "0 = use measured press-to-gear-change median; >0 forces fixed prediction delay.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.limiter_protect", TunableGroup.AUTO_SHIFT, "Rev limiter protection", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Upshift at rev limiter margin even below minimum throttle gate.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.limiter_margin_rpm", TunableGroup.AUTO_SHIFT, "Rev limiter margin", "rpm", TunableType.INT, 180, 0.0, 1000.0, 20.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "RPM below maxRPM where limiter protection triggers.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.braking_zone_check", TunableGroup.AUTO_SHIFT, "Braking-zone upshift block", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Suppress auto-upshift right before a learned braking zone unless at the limiter.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.braking_zone_dist_m", TunableGroup.AUTO_SHIFT, "Braking-zone check distance", "m", TunableType.FLOAT, 45f, 10.0, 150.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Distance ahead of a learned braking point to hold gear.", usedBy = "Auto-shifter"))
        reg(TunableDef("autoshift.allowed_gears_mask", TunableGroup.AUTO_SHIFT, "Allowed gears bitmask", "", TunableType.INT, 0b11111110, 0.0, 255.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Bitmask of gears (bit 1 = gear 1..2, etc.) eligible for auto-upshift.", usedBy = "Auto-shifter"))
        for (g in 1..7) {
            reg(TunableDef("autoshift.fallback_rpm_g$g", TunableGroup.AUTO_SHIFT, "Fallback RPM G$g->G${g + 1}", "rpm", TunableType.INT, 12500, 4000.0, 16000.0, 100.0,
                defaultSource = DefaultSource.MEASURED, sourceNote = "F1 ~12,500 rpm from logs", applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Fallback upshift RPM for gear $g when power curve / ratio is not yet learned.", usedBy = "Auto-shifter", carScoped = true))
        }
        reg(TunableDef("autoshift.tire_save_short_shift_rpm", TunableGroup.AUTO_SHIFT, "Tire Save wheelspin short-shift", "rpm", TunableType.INT, 450, 0.0, 2000.0, 50.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Earlier upshift offset in low gears (1-3) while wheelspin trims are firing in Tire Save.", usedBy = "Auto-shifter + Tire Save"))
        reg(TunableDef("autoshift.fuel_save_short_shift_rpm", TunableGroup.AUTO_SHIFT, "Fuel Save short-shift offset", "rpm", TunableType.INT, 0, 0.0, 2000.0, 50.0,
            defaultSource = DefaultSource.MEASURED, sourceNote = "0 default; F1 burn flat at full throttle", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Optional earlier upshift offset in Fuel Save (0 by default).", usedBy = "Auto-shifter + Fuel Save"))
        // 11G Self-audit
        reg(TunableDef("autoshift.audit_enabled", TunableGroup.AUTO_SHIFT, "Self-audit adaptation", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Enable bounded session offset adaptation from shift power error.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_frozen", TunableGroup.AUTO_SHIFT, "Freeze audit offset", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Freeze the current session RPM offset while continuing to log audits.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_pool_size", TunableGroup.AUTO_SHIFT, "Audit pool size (short race)", "shifts", TunableType.INT, 12, 4.0, 60.0, 2.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Valid shifts collected before evaluating an offset adjustment.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_pool_size_long", TunableGroup.AUTO_SHIFT, "Audit pool size (long race 20+ laps)", "shifts", TunableType.INT, 24, 6.0, 100.0, 2.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Audit pool size used when race total laps >= 20.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_dead_band", TunableGroup.AUTO_SHIFT, "Audit dead band", "", TunableType.FLOAT, 0.015f, 0.002, 0.10, 0.002,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Median relative power error within +/- dead band produces no offset change.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_before_window_ms", TunableGroup.AUTO_SHIFT, "Power-before window", "ms", TunableType.INT, 45, 15.0, 150.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Averaging window ending just before the shift press.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_after_window_ms", TunableGroup.AUTO_SHIFT, "Power-after window", "ms", TunableType.INT, 80, 20.0, 250.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Averaging window starting after the gear change has settled.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_min_throttle", TunableGroup.AUTO_SHIFT, "Audit min throttle", "%", TunableType.FLOAT, 95f, 70.0, 100.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum throttle in both windows for a shift to be a valid audit sample.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_gain_rpm", TunableGroup.AUTO_SHIFT, "Audit gain", "rpm", TunableType.FLOAT, 1800f, 200.0, 6000.0, 100.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Proportional RPM step per unit median shift error.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_max_step_rpm", TunableGroup.AUTO_SHIFT, "Max step per adjustment", "rpm", TunableType.INT, 120, 20.0, 400.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Maximum single RPM adjustment per audit check.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_cooldown_s", TunableGroup.AUTO_SHIFT, "Audit cooldown", "s", TunableType.INT, 20, 5.0, 120.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum seconds between offset adjustments.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_offset_range_rpm", TunableGroup.AUTO_SHIFT, "Session offset range (+/-)", "rpm", TunableType.INT, 500, 100.0, 1500.0, 50.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Maximum +/- RPM the self-audit can move from baseline.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.audit_per_gear_min_samples", TunableGroup.AUTO_SHIFT, "Per-gear trim min samples", "shifts", TunableType.INT, 25, 10.0, 100.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum audited shifts in a single gear before small per-gear trims are allowed.", usedBy = "Shift Self-Audit"))
        reg(TunableDef("autoshift.drift_tolerance", TunableGroup.AUTO_SHIFT, "Curve drift tolerance", "", TunableType.FLOAT, 0.04f, 0.01, 0.20, 0.005,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "High-vs-mid RPM power ratio drift threshold.", usedBy = "Curve Drift Audit"))
        reg(TunableDef("autoshift.drift_consecutive_checks", TunableGroup.AUTO_SHIFT, "Curve drift checks", "", TunableType.INT, 3, 2.0, 10.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Consecutive drift checks required before adjusting crossover.", usedBy = "Curve Drift Audit"))
        reg(TunableDef("autoshift.missed_shift_suspend_rate", TunableGroup.AUTO_SHIFT, "Missed shift suspend rate", "", TunableType.FLOAT, 0.25f, 0.05, 0.80, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Missed-shift fraction above which adaptation suspends.", usedBy = "Shift Self-Audit"))

        // ---- 2. Clutch & macro (Forza, 11D, 11D.1) ----
        reg(TunableDef("clutch.forza_mode", TunableGroup.CLUTCH_MACRO, "Forza transmission mode", "", TunableType.ENUM, "MANUAL",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = false,
            description = "Select Manual or Manual with Clutch to match your Forza setting.", usedBy = "Clutch Macro",
            enumOptions = listOf("MANUAL", "MANUAL_CLUTCH")))
        reg(TunableDef("clutch.preset", TunableGroup.CLUTCH_MACRO, "Gearbox timing preset", "", TunableType.ENUM, "RACE",
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, sourceNote = "community values, replaced by calibration",
            applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Starting timing preset for Forza Manual with Clutch.", usedBy = "Clutch Macro",
            enumOptions = listOf("RACE", "SPORT", "STREET", "CUSTOM")))
        reg(TunableDef("clutch.macro_enabled", TunableGroup.CLUTCH_MACRO, "Clutch macro enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Master switch for Forza clutch macro (off = direct shift button only).", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.closed_loop", TunableGroup.CLUTCH_MACRO, "Closed-loop telemetry confirm", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Wait for telemetry clutch value and gear change before releasing.", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.lead_ms", TunableGroup.CLUTCH_MACRO, "1. Clutch lead", "ms", TunableType.INT, 20, 8.0, 250.0, 4.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Clutch pressed, then wait this long before shift press.", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.shift_hold_ms", TunableGroup.CLUTCH_MACRO, "2. Shift hold", "ms", TunableType.INT, 50, 24.0, 200.0, 4.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "How long the shift button is held down.", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.release_delay_ms", TunableGroup.CLUTCH_MACRO, "3. Clutch release delay", "ms", TunableType.INT, 80, 20.0, 350.0, 4.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Time from shift press to releasing the clutch.", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.release_ramp_ms", TunableGroup.CLUTCH_MACRO, "4. Clutch release ramp (trigger)", "ms", TunableType.INT, 0, 0.0, 250.0, 4.0,
            defaultSource = DefaultSource.GAME_DATA, sourceNote = "0 for digital button", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Analog trigger release ramp duration (only when clutch is bound to LT/RT).", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.downshift_lead_ms", TunableGroup.CLUTCH_MACRO, "5. Downshift clutch lead", "ms", TunableType.INT, 30, 8.0, 250.0, 4.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Clutch lead time when intercepting your manual downshift.", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.throttle_lift_ms", TunableGroup.CLUTCH_MACRO, "6a. Upshift throttle lift duration", "ms", TunableType.INT, 0, 0.0, 150.0, 4.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Optional brief throttle lift while clutch is down (0 = off).", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.throttle_lift_amount", TunableGroup.CLUTCH_MACRO, "6b. Upshift throttle lift amount", "", TunableType.FLOAT, 0f, 0.0, 1.0, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Fraction of throttle cut during upshift lift (0..1).", usedBy = "Clutch Macro", carScoped = true))
        reg(TunableDef("clutch.confirm_threshold", TunableGroup.CLUTCH_MACRO, "7. Closed-loop clutch threshold", "", TunableType.FLOAT, 0.70f, 0.20, 0.98, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Normalized clutch reading above which shift press is allowed.", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.timeout_ms", TunableGroup.CLUTCH_MACRO, "8. Macro timeout", "ms", TunableType.INT, 350, 100.0, 1000.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Release all outputs and log macro failed after this timeout.", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.cooldown_ms", TunableGroup.CLUTCH_MACRO, "9. Cooldown after macro", "ms", TunableType.INT, 120, 20.0, 500.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Lockout after a clutch macro finishes.", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.min_hold_floor_ms", TunableGroup.CLUTCH_MACRO, "Shortest allowed hold floor", "ms", TunableType.INT, 30, 16.0, 80.0, 2.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum shift hold floor (~2 game frames at 60 Hz).", usedBy = "Clutch Macro"))
        reg(TunableDef("clutch.nudge_step_ms", TunableGroup.CLUTCH_MACRO, "Release delay nudge step", "ms", TunableType.INT, 10, 4.0, 40.0, 2.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Step for HUD Release Earlier / Later nudge.", usedBy = "Clutch Macro"))

        // ---- 4. Modes & levels (10D.0) ----
        reg(TunableDef("modes.level_blend_s", TunableGroup.MODES_LEVELS, "Level change blend time", "s", TunableType.FLOAT, 1.0f, 0.0, 3.0, 0.25,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Smooth transition time when changing mode or level.", usedBy = "PedalEngine"))
        reg(TunableDef("modes.suggestions_enabled", TunableGroup.MODES_LEVELS, "Mode suggestions on HUD", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Show one-tap mode/level suggestions from forecasts (never switches automatically).", usedBy = "Strategy / HUD"))
        reg(TunableDef("modes.target_min_level", TunableGroup.MODES_LEVELS, "Target mode min level", "", TunableType.ENUM, "MINUS",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Lowest level Target mode may select automatically.", usedBy = "Target Mode",
            enumOptions = listOf("MINUS", "BASE", "PLUS", "PLUS2", "PLUS3")))
        reg(TunableDef("modes.target_max_level", TunableGroup.MODES_LEVELS, "Target mode max level", "", TunableType.ENUM, "PLUS2",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Highest level Target mode may select automatically.", usedBy = "Target Mode",
            enumOptions = listOf("MINUS", "BASE", "PLUS", "PLUS2", "PLUS3")))
        reg(TunableDef("modes.target_avg_laps", TunableGroup.MODES_LEVELS, "Target mode averaging laps", "laps", TunableType.INT, 2, 1.0, 5.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Clean laps averaged before Target mode steps level by 1.", usedBy = "Target Mode"))

        // Fuel Save level grid (10D.0)
        val fsTargets = floatArrayOf(2f, 4f, 8f, 12f, 16f)
        val fsMaxLift = floatArrayOf(2f, 3.5f, 7f, 10.5f, 14f)
        val fsBudget = floatArrayOf(0.10f, 0.15f, 0.30f, 0.50f, 0.80f)
        val lvlKeys = arrayOf("minus", "base", "plus", "plus2", "plus3")
        val lvlLabels = arrayOf("−", "base", "+", "++", "+++")
        for (i in 0..4) {
            val lk = lvlKeys[i]; val ll = lvlLabels[i]
            reg(TunableDef("mode.fuel_save.$lk.saving_pct", TunableGroup.MODES_LEVELS, "Fuel Save $ll target saving", "%", TunableType.FLOAT, fsTargets[i], 0.5, 30.0, 0.5,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Target fuel saving vs Push burn for Fuel Save $ll.", usedBy = "Fuel Save Controller"))
            reg(TunableDef("mode.fuel_save.$lk.max_lift_pct", TunableGroup.MODES_LEVELS, "Fuel Save $ll max lift share", "% lap", TunableType.FLOAT, fsMaxLift[i], 0.5, 30.0, 0.5,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Maximum share of reference lap time spent lifting.", usedBy = "Fuel Save Controller"))
            reg(TunableDef("mode.fuel_save.$lk.pace_budget_pct", TunableGroup.MODES_LEVELS, "Fuel Save $ll pace budget", "% lap", TunableType.FLOAT, fsBudget[i], 0.02, 5.0, 0.05,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Maximum lap time loss allowed as share of reference lap.", usedBy = "Fuel Save Controller"))
        }

        // Tire Save level grid (10D.0)
        val tsThrPeak = floatArrayOf(0.98f, 0.96f, 0.94f, 0.92f, 0.90f)
        val tsThrRamp = floatArrayOf(5.0f, 3.5f, 3.0f, 2.5f, 2.0f)
        val tsBrkPeak = floatArrayOf(0.96f, 0.92f, 0.90f, 0.88f, 0.85f)
        val tsExitGain = floatArrayOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)
        val tsSteerSmooth = arrayOf("OFF", "OFF", "OFF", "LIGHT", "MEDIUM")
        for (i in 0..4) {
            val lk = lvlKeys[i]; val ll = lvlLabels[i]
            val src = if (i == 1) DefaultSource.MEASURED else DefaultSource.DESIGN_DEFAULT
            val note = if (i == 1) "from Session B logs" else ""
            reg(TunableDef("mode.tire_save.$lk.throttle_peak", TunableGroup.MODES_LEVELS, "Tire Save $ll corner throttle peak", "x", TunableType.FLOAT, tsThrPeak[i], 0.70, 1.00, 0.01,
                defaultSource = src, sourceNote = note, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Cornering throttle peak multiplier for Tire Save $ll.", usedBy = "PedalEngine"))
            reg(TunableDef("mode.tire_save.$lk.throttle_ramp", TunableGroup.MODES_LEVELS, "Tire Save $ll throttle ramp", "/s", TunableType.FLOAT, tsThrRamp[i], 0.5, 12.0, 0.25,
                defaultSource = src, sourceNote = note, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Upward throttle ramp rate for Tire Save $ll.", usedBy = "PedalEngine"))
            reg(TunableDef("mode.tire_save.$lk.brake_peak", TunableGroup.MODES_LEVELS, "Tire Save $ll brake peak", "x", TunableType.FLOAT, tsBrkPeak[i], 0.70, 1.00, 0.01,
                defaultSource = src, sourceNote = note, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Brake peak multiplier for Tire Save $ll.", usedBy = "PedalEngine"))
            reg(TunableDef("mode.tire_save.$lk.exit_gain", TunableGroup.MODES_LEVELS, "Tire Save $ll exit shaping", "x", TunableType.FLOAT, tsExitGain[i], 0.0, 3.0, 0.1,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Exit shaping strength by steering angle and rear slip.", usedBy = "PedalEngine"))
            reg(TunableDef("mode.tire_save.$lk.steer_smooth", TunableGroup.MODES_LEVELS, "Tire Save $ll steering smoothing", "", TunableType.ENUM, tsSteerSmooth[i],
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Optional steering rate limit for Tire Save $ll.", usedBy = "Steering Smoother",
                enumOptions = listOf("OFF", "LIGHT", "MEDIUM")))
        }

        // Push & Cruise levels (10D.0)
        val pushMult = floatArrayOf(0.90f, 1.00f, 1.10f)
        for (i in 0..2) {
            val lk = lvlKeys[i]; val ll = lvlLabels[i]
            reg(TunableDef("mode.push.$lk.trim_scale", TunableGroup.MODES_LEVELS, "Push $ll trim threshold scale", "x", TunableType.FLOAT, pushMult[i], 0.80, 1.15, 0.05,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Scales lock/wheelspin/spin thresholds in Push $ll.", usedBy = "PedalEngine"))
        }
        val cruiseBudget = floatArrayOf(3f, 5f, 8f)
        for (i in 0..2) {
            val lk = lvlKeys[i]; val ll = lvlLabels[i]
            reg(TunableDef("mode.cruise.$lk.pace_budget_pct", TunableGroup.MODES_LEVELS, "Cruise $ll pace budget", "% lap", TunableType.FLOAT, cruiseBudget[i], 1.0, 15.0, 0.5,
                defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
                description = "Pace budget for Cruise $ll (SC/VSC/in-out lap).", usedBy = "Fuel Save Controller"))
        }

        // ---- 5. Fuel & Lift-and-Coast (10D.1) ----
        reg(TunableDef("fuel.reserve_f1_pct", TunableGroup.FUEL, "F1 fuel reserve", "%", TunableType.FLOAT, 3.0f, 0.0, 15.0, 0.5,
            defaultSource = DefaultSource.GAME_DATA, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Tank reserve kept in hand for F1 fuel-out forecasts.", usedBy = "StintTracker / Planner"))
        reg(TunableDef("fuel.finish_margin_laps", TunableGroup.FUEL, "Finish fuel margin", "laps", TunableType.FLOAT, 0.3f, 0.0, 3.0, 0.1,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Extra laps of fuel margin aimed at the finish.", usedBy = "StintPlanner / Fuel Save"))
        reg(TunableDef("fuel.pace_ref_laps", TunableGroup.FUEL, "Pace reference clean laps (X)", "laps", TunableType.INT, 5, 2.0, 15.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Number of clean laps on current set used for median pace reference.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.pace_budget_override_s", TunableGroup.FUEL, "Pace budget override", "s", TunableType.FLOAT, 0f, 0.0, 10.0, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "0 = use level table %; >0 overrides pace budget in seconds per lap.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.lift_enabled", TunableGroup.FUEL, "Lift-and-coast enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Enable lift-and-coast zones in Fuel Save / Cruise.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.lift_min_m", TunableGroup.FUEL, "Min lift distance per zone", "m", TunableType.FLOAT, 15f, 5.0, 100.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Shortest lift zone distance before braking point.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.lift_max_m", TunableGroup.FUEL, "Max lift distance per zone", "m", TunableType.FLOAT, 140f, 30.0, 300.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Longest lift zone distance before braking point.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.lift_nudge_step_m", TunableGroup.FUEL, "Lift distance nudge step", "m", TunableType.FLOAT, 10f, 2.0, 40.0, 2.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Step size for manual lift distance nudge.", usedBy = "Fuel Save / HUD"))
        reg(TunableDef("fuel.lift_manual_m", TunableGroup.FUEL, "Manual fixed lift distance", "m", TunableType.FLOAT, 0f, 0.0, 200.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "0 = automatic target controller; >0 = fixed lift distance fallback.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.lift_ramp_ms", TunableGroup.FUEL, "Lift throttle ramp time", "ms", TunableType.INT, 80, 0.0, 300.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Smooth ramp off throttle entering a lift zone.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.defend_gap_s", TunableGroup.FUEL, "Defending gap behind threshold", "s", TunableType.FLOAT, 1.2f, 0.0, 5.0, 0.1,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Suppress lift-and-coast when car behind is closer than this gap.", usedBy = "Fuel Save Controller"))
        reg(TunableDef("fuel.legacy_cap_debug", TunableGroup.FUEL, "Legacy Fuel Save 0.88 cap (debug)", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Debug switch to run the old 0.88 throttle cap for A/B comparison.", usedBy = "PedalEngine"))

        // ---- 6. Tyres & Learner (10B, 10D.2, 10E, 2.5) ----
        reg(TunableDef("tyres.learner_window_laps", TunableGroup.TYRES, "Learner window (N clean laps)", "laps", TunableType.INT, 8, 3.0, 30.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Sliding window of clean laps on current set used for burn, wear, and pace.", usedBy = "StintTracker / Learner"))
        reg(TunableDef("tyres.min_push_samples", TunableGroup.TYRES, "Min Push laps before learning", "laps", TunableType.INT, 2, 1.0, 10.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Minimum clean Push laps required before learning mode multipliers.", usedBy = "ModeMultiplierLearner"))
        reg(TunableDef("tyres.f1_soft_prior_pct", TunableGroup.TYRES, "F1 Soft wear prior", "%/lap", TunableType.FLOAT, 5.0f, 0.5, 15.0, 0.25,
            defaultSource = DefaultSource.MEASURED, sourceNote = "5%/lap Red Bull Ring", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Starting wear/lap prior for F1 Soft before live calibration.", usedBy = "TyreModel"))
        reg(TunableDef("tyres.f1_med_prior_pct", TunableGroup.TYRES, "F1 Medium wear prior", "%/lap", TunableType.FLOAT, 3.2f, 0.5, 15.0, 0.25,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Starting wear/lap prior for F1 Medium before live calibration.", usedBy = "TyreModel"))
        reg(TunableDef("tyres.f1_hard_prior_pct", TunableGroup.TYRES, "F1 Hard wear prior", "%/lap", TunableType.FLOAT, 2.2f, 0.5, 15.0, 0.25,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Starting wear/lap prior for F1 Hard before live calibration.", usedBy = "TyreModel"))
        reg(TunableDef("tyres.f1_cliff_pct", TunableGroup.TYRES, "F1 tyre cliff wear", "%", TunableType.FLOAT, 70f, 30.0, 95.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, sourceNote = "F1 baseline prior; auto-adapts on live cliff", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Wear % where tyre grip cliff is expected.", usedBy = "TyreModel / Planner"))
        reg(TunableDef("tyres.f1_dead_pct", TunableGroup.TYRES, "F1 dead tyre wear", "%", TunableType.FLOAT, 85f, 40.0, 100.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, sourceNote = "F1 baseline prior; auto-adapts on live cliff", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Wear % where tyre is considered finished.", usedBy = "TyreModel / Planner"))
        reg(TunableDef("tyres.temp_opt_min_c", TunableGroup.TYRES, "Tyre optimal temp min", "C", TunableType.FLOAT, 85f, 40.0, 120.0, 1.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Lower bound of tyre working temperature range.", usedBy = "Tire Save Temp Shaping"))
        reg(TunableDef("tyres.temp_opt_max_c", TunableGroup.TYRES, "Tyre optimal temp max", "C", TunableType.FLOAT, 105f, 60.0, 140.0, 1.0,
            defaultSource = DefaultSource.COMMUNITY_UNVERIFIED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Upper bound of tyre working temperature range.", usedBy = "Tire Save Temp Shaping"))
        reg(TunableDef("tyres.exit_shaping_enabled", TunableGroup.TYRES, "Exit shaping (steer/slip)", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Schedule Tire Save throttle peak smoothly by steering and rear slip.", usedBy = "PedalEngine"))
        reg(TunableDef("tyres.temp_aware_enabled", TunableGroup.TYRES, "Temperature-aware Tire Save", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Tighten Tire Save shaping when tyres run above optimal temp.", usedBy = "PedalEngine"))
        reg(TunableDef("tyres.brake_release_smooth", TunableGroup.TYRES, "Entry brake-release smoothing", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Smooth trail-brake release on corner entry in Tire Save.", usedBy = "PedalEngine"))
        reg(TunableDef("tyres.steering_smooth_enabled", TunableGroup.TYRES, "Steering smoothing switch", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Optional steering rate limiter in Tire Save (off by default).", usedBy = "Steering Smoother"))
        reg(TunableDef("tyres.fuel_time_slope_s_per_pct", TunableGroup.TYRES, "Fuel weight lap-time slope", "s/%", TunableType.FLOAT, 0.03f, 0.0, 0.20, 0.005,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Approximate lap time gain per % of fuel burned (used until learned).", usedBy = "Fuel-corrected Pace"))

        // ---- 7. Race plan (10B) ----
        reg(TunableDef("plan.default_stops", TunableGroup.RACE_PLAN, "Default planned stops", "stops", TunableType.INT, 0, 0.0, 10.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Default planned pit stops when no manual plan is entered.", usedBy = "StintPlanner"))
        reg(TunableDef("plan.sc_exclude_from_baseline", TunableGroup.RACE_PLAN, "Exclude SC/VSC from baseline", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Flag safety car / VSC / red flag laps out of push baselines.", usedBy = "StintTracker"))

        // ---- 8. Safety trims (10G) ----
        reg(TunableDef("safety.pedal_assist_enabled", TunableGroup.SAFETY_TRIMS, "Pedal assist master switch", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Enable surgical brake lock, wheelspin, spin catch, and understeer trims.", usedBy = "PedalEngine"))
        reg(TunableDef("safety.confirm_ms", TunableGroup.SAFETY_TRIMS, "Lock/spin confirm window", "ms", TunableType.INT, 60, 0.0, 200.0, 10.0,
            defaultSource = DefaultSource.MEASURED, sourceNote = "60 ms F1 baseline", applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Game-time confirmation window before lock or wheelspin trim engages.", usedBy = "PedalEngine"))
        reg(TunableDef("safety.strength", TunableGroup.SAFETY_TRIMS, "Overall assist strength", "", TunableType.FLOAT, 1.0f, 0.0, 1.0, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Master scale for all safety trims.", usedBy = "PedalEngine"))
        reg(TunableDef("safety.wheelspin_enabled", TunableGroup.SAFETY_TRIMS, "Wheelspin trim enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Enable rear-wheelspin throttle trim for the active game/category.", usedBy = "PedalEngine / AssistLimits"))
        reg(TunableDef("safety.wheelspin_slip_threshold", TunableGroup.SAFETY_TRIMS, "Wheelspin slip threshold", "", TunableType.FLOAT, 0.18f, 0.05, 0.60, 0.02,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Combined rear slip ratio threshold that triggers wheelspin trim.", usedBy = "PedalEngine / AssistLimits"))
        reg(TunableDef("safety.wheelspin_confirm_ms", TunableGroup.SAFETY_TRIMS, "Wheelspin confirm window", "ms", TunableType.INT, 40, 0.0, 200.0, 10.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Confirmation window before wheelspin throttle trim engages.", usedBy = "PedalEngine / AssistLimits"))

        // ---- 9. Link & latency (10G) ----
        reg(TunableDef("link.mute_stream_audio", TunableGroup.LINK_LATENCY, "Mute stream audio", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Mute Xbox Remote Play stream audio without muting StintPilot voice callouts.", usedBy = "PeerManager"))
        reg(TunableDef("link.late_pause_ms", TunableGroup.LINK_LATENCY, "Latency pause threshold", "ms", TunableType.INT, 150, 50.0, 500.0, 10.0,
            defaultSource = DefaultSource.MEASURED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Pause reactive assists above this telemetry lag.", usedBy = "LatencyEstimator"))
        reg(TunableDef("link.late_cutoff_ms", TunableGroup.LINK_LATENCY, "Latency full passthrough cutoff", "ms", TunableType.INT, 400, 150.0, 1500.0, 25.0,
            defaultSource = DefaultSource.MEASURED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Pass pedals through completely above this lag.", usedBy = "PedalEngine"))
        reg(TunableDef("link.late_recover_ms", TunableGroup.LINK_LATENCY, "Latency recovery threshold", "ms", TunableType.INT, 100, 30.0, 300.0, 10.0,
            defaultSource = DefaultSource.MEASURED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Lag must stay below this threshold for recovery window.", usedBy = "LatencyEstimator"))
        reg(TunableDef("link.late_recover_hold_ms", TunableGroup.LINK_LATENCY, "Latency recovery hold", "ms", TunableType.INT, 2000, 500.0, 5000.0, 250.0,
            defaultSource = DefaultSource.MEASURED, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Time below recovery threshold before assists re-arm.", usedBy = "LatencyEstimator"))
        reg(TunableDef("link.input_rate_hz", TunableGroup.LINK_LATENCY, "Input loop rate", "Hz", TunableType.ENUM, "250",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = false,
            description = "Xbox input send rate (125 or 250 Hz).", usedBy = "DriftInputLoop",
            enumOptions = listOf("125", "250")))
        reg(TunableDef("link.media_diet", TunableGroup.LINK_LATENCY, "Media diet enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = false,
            description = "Keep video/audio minimal to protect input/telemetry latency.", usedBy = "PeerManager"))
        reg(TunableDef("link.video_bitrate_mbps", TunableGroup.LINK_LATENCY, "Video bitrate cap", "Mbps", TunableType.INT, 2, 1.0, 150.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = false,
            description = "Maximum WebRTC video bitrate.", usedBy = "PeerManager"))
        reg(TunableDef("link.udp_port", TunableGroup.LINK_LATENCY, "UDP telemetry port", "", TunableType.INT, 20440, 1024.0, 65535.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = false,
            description = "UDP Data Out port (5200-5300 reserved).", usedBy = "TelemetryReceiver"))
        reg(TunableDef("link.udp_bind_ip", TunableGroup.LINK_LATENCY, "UDP bind IP", "", TunableType.STRING, "",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = false,
            description = "Optional local IPv4 bind address (blank = all interfaces).", usedBy = "TelemetryReceiver"))

        // ---- 10. HUD & voice (10G) ----
        reg(TunableDef("hud.speed_unit", TunableGroup.HUD_VOICE, "Speed unit", "", TunableType.ENUM, "KMH",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Speed display unit on HUD.", usedBy = "HudModel",
            enumOptions = listOf("KMH", "MPS")))
        reg(TunableDef("hud.fuel_unit", TunableGroup.HUD_VOICE, "Fuel display unit", "", TunableType.ENUM, "PCT",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Fuel display unit on HUD.", usedBy = "HudModel",
            enumOptions = listOf("PCT", "KG")))
        reg(TunableDef("hud.fuel_watch_laps", TunableGroup.HUD_VOICE, "Fuel WATCH threshold", "laps", TunableType.FLOAT, 4.0f, 1.0, 15.0, 0.5,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Amber warning threshold for fuel laps remaining.", usedBy = "HudModel + Voice"))
        reg(TunableDef("hud.fuel_crit_laps", TunableGroup.HUD_VOICE, "Fuel CRITICAL threshold", "laps", TunableType.FLOAT, 2.0f, 0.5, 10.0, 0.5,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Red warning & voice callout threshold for fuel laps remaining.", usedBy = "HudModel + Voice"))
        reg(TunableDef("hud.tire_watch_laps", TunableGroup.HUD_VOICE, "Tyre WATCH threshold", "laps", TunableType.FLOAT, 3.0f, 1.0, 15.0, 0.5,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Amber warning threshold for laps to tyre cliff.", usedBy = "HudModel + Voice"))
        reg(TunableDef("hud.tire_crit_laps", TunableGroup.HUD_VOICE, "Tyre CRITICAL threshold", "laps", TunableType.FLOAT, 1.0f, 0.5, 8.0, 0.5,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Red warning & voice callout threshold for laps to tyre cliff.", usedBy = "HudModel + Voice"))
        reg(TunableDef("hud.shift_light_pct", TunableGroup.HUD_VOICE, "Shift light threshold", "%", TunableType.FLOAT, 92f, 70.0, 100.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "RPM percentage of crossover where shift indicator lights up.", usedBy = "RaceHud"))
        reg(TunableDef("hud.haptics_enabled", TunableGroup.HUD_VOICE, "HUD haptics enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Haptic tick on mode or level changes.", usedBy = "RaceHud"))
        reg(TunableDef("hud.voice_enabled", TunableGroup.HUD_VOICE, "Voice callouts enabled", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Enable spoken strategy callouts.", usedBy = "VoicePlayer"))
        reg(TunableDef("hud.voice_volume", TunableGroup.HUD_VOICE, "Voice callout volume", "", TunableType.FLOAT, 0.90f, 0.0, 1.0, 0.05,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Volume for StintPilot voice callouts.", usedBy = "VoicePlayer"))
        reg(TunableDef("hud.keep_screen_on", TunableGroup.HUD_VOICE, "Keep screen awake while racing", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Prevent screen sleep during active races.", usedBy = "DriftActivity"))

        // ---- 11. Phone health (2.5 rule 9) ----
        reg(TunableDef("phone.battery_warn_pct", TunableGroup.PHONE_HEALTH, "Low battery warning", "%", TunableType.INT, 20, 5.0, 50.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Warn on HUD when phone battery drops below this %.", usedBy = "PhoneHealth"))
        reg(TunableDef("phone.temp_warn_c", TunableGroup.PHONE_HEALTH, "Phone temperature warning", "C", TunableType.FLOAT, 42.0f, 35.0, 55.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Warn on HUD when battery temperature exceeds this value.", usedBy = "PhoneHealth"))

        // ---- 12. Markers & test (10C) ----
        reg(TunableDef("markers.default_lookback_s", TunableGroup.MARKERS_TEST, "Default marker lookback", "s", TunableType.ENUM, "10",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Default lookback seconds applied to one-tap driver markers.", usedBy = "MarkerStore",
            enumOptions = listOf("5", "10", "30")))
        reg(TunableDef("markers.exclusion_radius_s", TunableGroup.MARKERS_TEST, "Marker learner exclusion window", "s", TunableType.FLOAT, 6.0f, 1.0, 30.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Window around crash/off-track/spin markers excluded from learners.", usedBy = "MarkerStore"))
        reg(TunableDef("markers.condition_schedule_enabled", TunableGroup.MARKERS_TEST, "Random condition schedule", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Optional lap-by-lap randomized mode alternation to eliminate order bias.", usedBy = "ConditionSchedule"))
        reg(TunableDef("markers.show_raw_detectors", TunableGroup.MARKERS_TEST, "Show raw detector inputs", "", TunableType.BOOL, false,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Display raw slip/beta/accel detector values on HUD/test screen.", usedBy = "TestScreen"))

        // ---- 13. Logging & storage (2.5 rule 7, 10A, 10H) ----
        reg(TunableDef("log.raw_capture_policy", TunableGroup.LOGGING_STORAGE, "Raw UDP capture policy", "", TunableType.ENUM, "AUTO",
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "AUTO uses FULL under full-capture limit and WINDOWED for longer races.", usedBy = "StintSessionLog",
            enumOptions = listOf("AUTO", "FULL", "WINDOWED", "PARSED_ONLY")))
        reg(TunableDef("log.full_capture_limit_min", TunableGroup.LOGGING_STORAGE, "Full capture race-time limit", "min", TunableType.INT, 20, 5.0, 120.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "Races shorter than this use full raw capture when policy is AUTO.", usedBy = "StintSessionLog"))
        reg(TunableDef("log.raw_cap_mb", TunableGroup.LOGGING_STORAGE, "Raw capture size cap", "MB", TunableType.INT, 150, 10.0, 2000.0, 25.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "Maximum compressed raw capture size per run.", usedBy = "StintSessionLog"))
        reg(TunableDef("log.raw_event_window_s", TunableGroup.LOGGING_STORAGE, "Raw window around markers/events", "s", TunableType.INT, 30, 5.0, 120.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "Seconds kept before and after markers, collisions, flashbacks, SC, and unexplained shift exclusions.", usedBy = "StintSessionLog"))
        reg(TunableDef("log.csv_part_minutes", TunableGroup.LOGGING_STORAGE, "CSV split interval", "min", TunableType.INT, 30, 5.0, 120.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "Rotate gzip-compressed CSV to a new part every N minutes or at pit stops.", usedBy = "StintSessionLog"))
        reg(TunableDef("log.csv_gzip", TunableGroup.LOGGING_STORAGE, "Compress packet CSV (.csv.gz)", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "Write packet CSV parts gzip-compressed.", usedBy = "StintSessionLog"))
        reg(TunableDef("log.free_space_warn_mb", TunableGroup.LOGGING_STORAGE, "Low free-space warning", "MB", TunableType.INT, 500, 100.0, 5000.0, 100.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Warn and shed raw capture first when free storage drops below this threshold.", usedBy = "StorageGuard"))
        reg(TunableDef("log.auto_delete_days", TunableGroup.LOGGING_STORAGE, "Auto-delete runs older than", "days", TunableType.INT, 30, 0.0, 365.0, 5.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.NEXT_SESSION, safeWhileDriving = true,
            description = "0 = never auto-delete; >0 prunes old run folders automatically.", usedBy = "StorageManager"))
        reg(TunableDef("log.checkpoint_enabled", TunableGroup.LOGGING_STORAGE, "Per-lap race checkpoint", "", TunableType.BOOL, true,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Save race state at the end of every lap for mid-race resume.", usedBy = "RaceCheckpoint"))

        // ---- 14. Backup & restore (10H) ----
        reg(TunableDef("backup.auto_keep_count", TunableGroup.BACKUP_RESTORE, "Auto-backups to keep", "", TunableType.INT, 10, 3.0, 50.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = false,
            description = "Number of recent auto-backups retained in backups/.", usedBy = "BackupManager"))
        reg(TunableDef("backup.auto_daily_days", TunableGroup.BACKUP_RESTORE, "Daily backup retention", "days", TunableType.INT, 14, 1.0, 90.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = false,
            description = "Keep one auto-backup per day for this many days.", usedBy = "BackupManager"))

        // ---- Driving lock threshold (10G) ----
        reg(TunableDef("hud.lock_while_driving_mps", TunableGroup.HUD_VOICE, "Driving lock speed threshold", "m/s", TunableType.FLOAT, 5.0f, 1.0, 30.0, 1.0,
            defaultSource = DefaultSource.DESIGN_DEFAULT, applies = AppliesWhen.LIVE, safeWhileDriving = true,
            description = "Above this speed while racing, unsafe settings (controls, binds, backup) are locked.", usedBy = "SettingsScreen"))
    }
}

/**
 * Pure-Kotlin value store for all tunables in [TunablesRegistry].
 * Supports per-game and per-car overrides, atomic [TunableSnapshot] publishing,
 * undo / session revert, change history, and favourites (up to 8).
 */
class TunablesStore {
    companion object {
        const val MAX_FAVOURITES = 8
        const val MAX_CHANGE_LOG = 256
    }

    private val values = LinkedHashMap<String, Any>()
    private val sessionStartValues = LinkedHashMap<String, Any>()
    private val carOverrides = HashMap<String, MutableMap<String, Any>>() // carKey -> key -> value
    private val favourites = ArrayList<String>(MAX_FAVOURITES)
    private val undoStack = ArrayList<TunableChange>()
    private val changeLog = ArrayList<TunableChange>()
    private val floatIndex: Map<String, Int>
    private val intIndex: Map<String, Int>
    private val boolIndex: Map<String, Int>
    private val stringIndex: Map<String, Int>

    @Volatile var snapshot: TunableSnapshot
        private set

    var activeCarKey: String = ""
        private set

    init {
        val fi = HashMap<String, Int>()
        val ii = HashMap<String, Int>()
        val bi = HashMap<String, Int>()
        val si = HashMap<String, Int>()
        for (def in TunablesRegistry.all) {
            values[def.key] = def.defaultValue
            sessionStartValues[def.key] = def.defaultValue
            when (def.type) {
                TunableType.FLOAT -> fi[def.key] = fi.size
                TunableType.INT -> ii[def.key] = ii.size
                TunableType.BOOL -> bi[def.key] = bi.size
                TunableType.STRING, TunableType.ENUM -> si[def.key] = si.size
            }
        }
        floatIndex = fi
        intIndex = ii
        boolIndex = bi
        stringIndex = si
        snapshot = buildSnapshot()
    }

    private fun buildSnapshot(): TunableSnapshot {
        val fa = FloatArray(floatIndex.size)
        val ia = IntArray(intIndex.size)
        val ba = BooleanArray(boolIndex.size)
        val sa = Array(stringIndex.size) { "" }
        val carMap = if (activeCarKey.isNotEmpty()) carOverrides[activeCarKey] else null
        for (def in TunablesRegistry.all) {
            val v = (if (def.carScoped && carMap != null) carMap[def.key] else null)
                ?: values[def.key]
                ?: def.defaultValue
            when (def.type) {
                TunableType.FLOAT -> fa[floatIndex.getValue(def.key)] = (v as Number).toFloat()
                TunableType.INT -> ia[intIndex.getValue(def.key)] = (v as Number).toInt()
                TunableType.BOOL -> ba[boolIndex.getValue(def.key)] = v as Boolean
                TunableType.STRING, TunableType.ENUM -> sa[stringIndex.getValue(def.key)] = v.toString()
            }
        }
        return TunableSnapshot(fa, ia, ba, sa, floatIndex, intIndex, boolIndex, stringIndex)
    }

    fun setActiveCar(carKey: String) {
        if (activeCarKey != carKey) {
            activeCarKey = carKey
            snapshot = buildSnapshot()
        }
    }

    fun getValue(key: String, useCarScope: Boolean = true): Any? {
        val def = TunablesRegistry.get(key) ?: return null
        if (useCarScope && def.carScoped && activeCarKey.isNotEmpty()) {
            carOverrides[activeCarKey]?.get(key)?.let { return it }
        }
        return values[key] ?: def.defaultValue
    }

    fun isChanged(key: String): Boolean {
        val def = TunablesRegistry.get(key) ?: return false
        return getValue(key) != def.defaultValue
    }

    fun setValue(
        key: String,
        rawValue: Any,
        source: String = "screen",
        timestampMs: Long = 0L,
        carScope: Boolean = false
    ): TunableChange? {
        val def = TunablesRegistry.get(key) ?: return null
        val clamped = def.clamp(rawValue)
        val old = getValue(key, useCarScope = carScope && def.carScoped) ?: def.defaultValue
        if (old == clamped) return null

        if (carScope && def.carScoped && activeCarKey.isNotEmpty()) {
            carOverrides.getOrPut(activeCarKey) { HashMap() }[key] = clamped
        } else {
            values[key] = clamped
        }
        val change = TunableChange(key, old.toString(), clamped.toString(), source, timestampMs)
        undoStack.add(change)
        changeLog.add(change)
        if (changeLog.size > MAX_CHANGE_LOG) changeLog.removeAt(0)
        snapshot = buildSnapshot()
        return change
    }

    fun undoLast(timestampMs: Long = 0L): TunableChange? {
        if (undoStack.isEmpty()) return null
        val last = undoStack.removeAt(undoStack.lastIndex)
        val def = TunablesRegistry.get(last.key) ?: return null
        val restored = def.clamp(last.oldValue)
        val cur = getValue(last.key) ?: def.defaultValue
        values[last.key] = restored
        if (def.carScoped && activeCarKey.isNotEmpty()) {
            carOverrides[activeCarKey]?.remove(last.key)
        }
        val change = TunableChange(last.key, cur.toString(), restored.toString(), "undo", timestampMs)
        changeLog.add(change)
        if (changeLog.size > MAX_CHANGE_LOG) changeLog.removeAt(0)
        snapshot = buildSnapshot()
        return change
    }

    fun markSessionStart() {
        sessionStartValues.clear()
        for (def in TunablesRegistry.all) {
            sessionStartValues[def.key] = values[def.key] ?: def.defaultValue
        }
    }

    fun revertToSessionStart(timestampMs: Long = 0L): List<TunableChange> {
        val changes = ArrayList<TunableChange>()
        for (def in TunablesRegistry.all) {
            val target = sessionStartValues[def.key] ?: def.defaultValue
            setValue(def.key, target, source = "revert_session", timestampMs = timestampMs)?.let { changes += it }
        }
        return changes
    }

    fun resetKey(key: String, source: String = "reset", timestampMs: Long = 0L): TunableChange? {
        val def = TunablesRegistry.get(key) ?: return null
        if (def.carScoped && activeCarKey.isNotEmpty()) {
            carOverrides[activeCarKey]?.remove(key)
        }
        return setValue(key, def.defaultValue, source = source, timestampMs = timestampMs, carScope = false)
    }

    fun resetGroup(group: TunableGroup, source: String = "reset_group", timestampMs: Long = 0L): List<TunableChange> {
        val changes = ArrayList<TunableChange>()
        for (def in TunablesRegistry.byGroup(group)) {
            resetKey(def.key, source, timestampMs)?.let { changes += it }
        }
        return changes
    }

    fun resetAll(source: String = "reset_all", timestampMs: Long = 0L): List<TunableChange> {
        val changes = ArrayList<TunableChange>()
        carOverrides.clear()
        for (def in TunablesRegistry.all) {
            setValue(def.key, def.defaultValue, source = source, timestampMs = timestampMs, carScope = false)?.let { changes += it }
        }
        return changes
    }

    fun getFavourites(): List<String> = favourites.toList()

    fun isFavourite(key: String): Boolean = key in favourites

    fun toggleFavourite(key: String): Boolean {
        if (key in favourites) {
            favourites.remove(key)
            return false
        }
        if (TunablesRegistry.get(key) == null || favourites.size >= MAX_FAVOURITES) return false
        favourites.add(key)
        return true
    }

    fun setFavourites(keys: List<String>) {
        favourites.clear()
        for (k in keys) {
            if (TunablesRegistry.get(k) != null && k !in favourites && favourites.size < MAX_FAVOURITES) {
                favourites.add(k)
            }
        }
    }

    fun drainRecentChanges(): List<TunableChange> {
        if (changeLog.isEmpty()) return emptyList()
        val copy = changeLog.toList()
        changeLog.clear()
        return copy
    }

    fun toJsonObject(): JSONObject = JSONObject().apply {
        val valsObj = JSONObject()
        for (def in TunablesRegistry.all) {
            val v = values[def.key] ?: def.defaultValue
            if (v != def.defaultValue) {
                valsObj.put(def.key, if (v is Float) v.toDouble() else v)
            }
        }
        put("values", valsObj)
        val carsObj = JSONObject()
        for ((car, map) in carOverrides) {
            if (map.isEmpty()) continue
            val cObj = JSONObject()
            for ((k, v) in map) cObj.put(k, if (v is Float) v.toDouble() else v)
            carsObj.put(car, cObj)
        }
        put("carOverrides", carsObj)
        put("favourites", JSONArray(favourites))
    }

    fun loadFromJsonObject(root: JSONObject, mergeOnly: Boolean = false) {
        if (!mergeOnly) {
            for (def in TunablesRegistry.all) values[def.key] = def.defaultValue
            carOverrides.clear()
            favourites.clear()
        }
        root.optJSONObject("values")?.let { valsObj ->
            val it = valsObj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val def = TunablesRegistry.get(k) ?: continue
                val raw = valsObj.opt(k) ?: continue
                values[k] = def.clamp(raw)
            }
        }
        root.optJSONObject("carOverrides")?.let { carsObj ->
            val cit = carsObj.keys()
            while (cit.hasNext()) {
                val car = cit.next()
                val cObj = carsObj.optJSONObject(car) ?: continue
                val map = carOverrides.getOrPut(car) { HashMap() }
                val kit = cObj.keys()
                while (kit.hasNext()) {
                    val k = kit.next()
                    val def = TunablesRegistry.get(k) ?: continue
                    val raw = cObj.opt(k) ?: continue
                    map[k] = def.clamp(raw)
                }
            }
        }
        root.optJSONArray("favourites")?.let { arr ->
            val list = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotBlank()) list += s
            }
            setFavourites(list)
        }
        snapshot = buildSnapshot()
    }

    /** Full snapshot JSON for session start event (10A). */
    fun fullSnapshotJson(): JSONObject = JSONObject().apply {
        for (def in TunablesRegistry.all) {
            val v = getValue(def.key) ?: def.defaultValue
            put(def.key, if (v is Float) v.toDouble() else v)
        }
    }
}
