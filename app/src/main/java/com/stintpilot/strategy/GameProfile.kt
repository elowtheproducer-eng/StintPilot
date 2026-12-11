package com.stintpilot.strategy

import com.stintpilot.telemetry.GameKind

/** How a game reports tire wear. */
object TireWearScale {
    const val NONE = 0      // game sends no usable tire wear
    const val FRACTION = 1  // 0 = new .. 1 = worn out
    const val PERCENT = 2   // 0 = new .. 100 = worn out
}

/**
 * Per-game constants for the stint engine. Games differ in how they report fuel and wear and in how
 * tire grip falls off, so nothing here is hard-wired into the predictor.
 *
 * Every number below is a STARTING VALUE: the logger records the wear/fuel/lap data needed to fit
 * them, and the in-app profile screen (section 4) lets you override them per game.
 */
data class GameProfile(
    val id: String,
    val name: String,
    val kind: Int,
    val tireWearScale: Int,
    /** Wear (fraction, 0..1) where grip starts to fall away: the lap you want to be in the pits. */
    val tireCliffWear: Float,
    /** Wear (fraction) where the tire is finished. */
    val tireDeadWear: Float,
    /**
     * Prior for how quickly wear accelerates: wear(k) = a*k + b*k^2 with b = prior * a. Used until the
     * stint has enough laps to fit b from data. 0 = linear.
     */
    val tireCurvePrior: Float,
    val fuelSupported: Boolean,
    /** Fraction of the tank always kept in hand when predicting the fuel-out lap. */
    val fuelReserve: Float,
    /** Value of the game's lap counter on the first lap (Forza counts from 0). */
    val lapCounterBase: Int,
    val hasPitSignals: Boolean = false
) {
    val tireSupported: Boolean get() = tireWearScale != TireWearScale.NONE

    /** Converts the game's wear number to a 0..1 fraction. */
    fun wearFraction(raw: Float): Float {
        val f = when (tireWearScale) {
            TireWearScale.PERCENT -> raw / 100f
            TireWearScale.FRACTION -> raw
            else -> 0f
        }
        return if (f.isFinite()) f.coerceIn(0f, 1.5f) else 0f
    }
}

object GameProfiles {
    val FORZA_MOTORSPORT = GameProfile(
        id = "forza_motorsport", name = "Forza Motorsport", kind = GameKind.FORZA_MOTORSPORT,
        tireWearScale = TireWearScale.FRACTION,
        tireCliffWear = 0.65f, tireDeadWear = 0.90f, tireCurvePrior = 0.04f,
        fuelSupported = true, fuelReserve = 0.02f, lapCounterBase = 0
    )

    /** Horizon sends no wear and does not burn fuel in a way worth forecasting: engine stays quiet. */
    val FORZA_HORIZON = GameProfile(
        id = "forza_horizon", name = "Forza Horizon", kind = GameKind.FORZA_HORIZON,
        tireWearScale = TireWearScale.NONE,
        tireCliffWear = 1f, tireDeadWear = 1f, tireCurvePrior = 0f,
        fuelSupported = false, fuelReserve = 0f, lapCounterBase = 0
    )

    /** F1 reports wear in percent with a sharper cliff (cliff 0.70 / dead 0.85 / prior 0.07 to be set from real wear logs). */
    val F1 = GameProfile(
        id = "f1", name = "EA F1", kind = GameKind.F1,
        tireWearScale = TireWearScale.PERCENT,
        tireCliffWear = 0.70f, tireDeadWear = 0.85f, tireCurvePrior = 0.07f,
        fuelSupported = true, fuelReserve = 0.03f, lapCounterBase = 1, hasPitSignals = true
    )

    val DIRT = GameProfile(
        id = "dirt", name = "DiRT / WRC / GRID", kind = GameKind.DIRT,
        tireWearScale = TireWearScale.NONE,
        tireCliffWear = 1f, tireDeadWear = 1f, tireCurvePrior = 0f,
        fuelSupported = false, fuelReserve = 0f, lapCounterBase = 0
    )

    val UNSUPPORTED = GameProfile(
        id = "generic", name = "Generic", kind = GameKind.UNKNOWN,
        tireWearScale = TireWearScale.NONE,
        tireCliffWear = 1f, tireDeadWear = 1f, tireCurvePrior = 0f,
        fuelSupported = false, fuelReserve = 0f, lapCounterBase = 0
    )

    val all: List<GameProfile> = listOf(FORZA_MOTORSPORT, FORZA_HORIZON, F1, DIRT)

    fun forKind(kind: Int): GameProfile = when (kind) {
        GameKind.FORZA_MOTORSPORT -> FORZA_MOTORSPORT
        GameKind.FORZA_HORIZON -> FORZA_HORIZON
        GameKind.F1 -> F1
        GameKind.DIRT -> DIRT
        else -> UNSUPPORTED
    }
}
