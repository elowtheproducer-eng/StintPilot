package com.stintpilot.strategy

/**
 * Driving / strategy modes.
 *
 * - [fuelBurnMult], [tireWearMult]: starting estimates for stint forecasting; replaced at runtime
 *   by [ModeMultiplierLearner] once clean laps are recorded in that mode (Section 4).
 * - [brakePeakMult], [throttleRampPerSec], [throttlePeakMult]: pedal shaping applied by
 *   [com.stintpilot.assist.PedalEngine] when pedal assist is active and SessionGuard allows it.
 */
enum class StrategyMode(
    val label: String,
    val fuelBurnMult: Float,
    val tireWearMult: Float,
    val brakePeakMult: Float,
    val throttleRampPerSec: Float,
    val throttlePeakMult: Float
) {
    PUSH("Push", 1.00f, 1.00f, 1.00f, 0.0f, 1.00f),
    TIRE_SAVE("Tire Save", 0.97f, 0.82f, 0.92f, 3.5f, 0.96f),
    FUEL_SAVE("Fuel Save", 0.88f, 0.95f, 0.95f, 2.8f, 0.88f)
}
