package com.stintpilot.strategy

/**
 * Mode intensity levels (Section 10D.0).
 * Push and Cruise only use MINUS, BASE, PLUS.
 */
enum class ModeLevel(val symbol: String, val label: String) {
    MINUS("−", "Gentle (−)"),
    BASE("base", "Base"),
    PLUS("+", "+"),
    PLUS2("++", "++"),
    PLUS3("+++", "+++");

    fun step(delta: Int, maxLevel: ModeLevel = PLUS3): ModeLevel {
        val maxIdx = maxLevel.ordinal
        val next = (ordinal + delta).coerceIn(0, maxIdx)
        return entries[next]
    }
}

/**
 * Driving / strategy modes (Sections 4, 10D.0).
 *
 * No unmeasured default fuel/wear multipliers are shown as measured (Section 2.1, 10E).
 * Pedal shaping values are resolved dynamically from [TunablesRegistry] / [ModeLevelTables].
 */
enum class StrategyMode(
    val label: String,
    val maxLevel: ModeLevel,
    val brakePeakMult: Float,
    val throttleRampPerSec: Float,
    val throttlePeakMult: Float
) {
    PUSH("Push", ModeLevel.PLUS, 1.00f, 0.0f, 1.00f),
    TIRE_SAVE("Tire Save", ModeLevel.PLUS3, 0.92f, 3.5f, 0.96f),
    FUEL_SAVE("Fuel Save", ModeLevel.PLUS3, 1.00f, 0.0f, 1.00f),
    BALANCED("Balanced", ModeLevel.PLUS3, 0.96f, 5.0f, 0.98f),
    CRUISE("Cruise", ModeLevel.PLUS, 0.88f, 2.5f, 0.92f),
    TARGET("Target", ModeLevel.PLUS3, 1.00f, 0.0f, 1.00f);

    fun clampLevel(level: ModeLevel): ModeLevel =
        if (level.ordinal > maxLevel.ordinal) maxLevel else level

    companion object {
        val primaryModes: List<StrategyMode> = listOf(PUSH, TIRE_SAVE, FUEL_SAVE, BALANCED, CRUISE, TARGET)
    }
}
