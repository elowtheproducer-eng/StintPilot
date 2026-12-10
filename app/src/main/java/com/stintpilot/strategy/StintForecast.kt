package com.stintpilot.strategy

/** What limits the stint right now. */
enum class Limiter { NONE, FUEL, TIRES }

/**
 * Snapshot of the stint predictions. Unknown numbers are NaN (floats) or -1 (lap numbers); the UI
 * shows a dash for them. Lap numbers are what the game shows on screen (first lap = 1).
 */
data class StintForecast(
    val supportedFuel: Boolean,
    val supportedTires: Boolean,
    val lap: Int,
    val lapProgress: Float,
    val validFuelLaps: Int,
    val validTireLaps: Int,
    /** 0..1, grows with the number of clean laps behind the numbers. */
    val confidence: Float,

    val fuelPct: Float,
    val fuelBurnPctPerLap: Float,
    val fuelLapsLeft: Float,
    /** Lap you run dry on (you cannot finish it). */
    val fuelOutLap: Int,
    val lastFullLapOnFuel: Int,

    val tireWorstPct: Float,
    val tireWearPctPerLap: Float,
    /** Laps from here until the grip cliff. 0 = already past it. */
    val tireCliffLapsLeft: Float,
    /** Lap on which the tires reach the cliff. */
    val tireCliffLap: Int,
    val tireDeadLap: Int,

    val limiter: Limiter,
    /** Last lap you should box on to keep both fuel and tires in hand. */
    val pitByLap: Int,
    val mode: StrategyMode
) {
    companion object {
        val EMPTY = StintForecast(
            false, false, 0, 0f, 0, 0, 0f,
            Float.NaN, Float.NaN, Float.NaN, -1, -1,
            Float.NaN, Float.NaN, Float.NaN, -1, -1,
            Limiter.NONE, -1, StrategyMode.PUSH
        )
    }
}
