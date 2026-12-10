package com.stintpilot.strategy

/**
 * Driving / strategy modes. The multipliers are what the forecast assumes when you switch mode, and
 * (section 3) what the throttle/brake shaping aims to deliver. Starting estimates, to be replaced by
 * values learned from your own logs.
 */
enum class StrategyMode(
    val label: String,
    val fuelBurnMult: Float,
    val tireWearMult: Float
) {
    PUSH("Push", 1.00f, 1.00f),
    TIRE_SAVE("Tire Save", 0.97f, 0.82f),
    FUEL_SAVE("Fuel Save", 0.88f, 0.95f)
}
