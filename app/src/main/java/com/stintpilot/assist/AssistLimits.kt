package com.stintpilot.assist

import com.stintpilot.telemetry.GameKind

/**
 * Priority-ordered trim cause constants for brake and throttle assists (Section 8A).
 */
object TrimCause {
    const val NONE = 0
    const val BRAKE_MAX_PRESSURE = 1
    const val BRAKE_LOCK = 2
    const val BRAKE_SPIN = 3
    const val BRAKE_UNDERSTEER = 4
    const val THR_WHEELSPIN = 5
    const val THR_LATERAL = 6
    const val THR_SPIN = 7
    const val THR_UNDERSTEER = 8
    const val LATE_DATA = 9

    const val COUNT = 10

    fun codeName(cause: Int): String = when (cause) {
        BRAKE_MAX_PRESSURE -> "BRAKE_MAX_PRESSURE"
        BRAKE_LOCK -> "BRAKE_LOCK"
        BRAKE_SPIN -> "BRAKE_SPIN"
        BRAKE_UNDERSTEER -> "BRAKE_UNDERSTEER"
        THR_WHEELSPIN -> "THR_WHEELSPIN"
        THR_LATERAL -> "THR_LATERAL"
        THR_SPIN -> "THR_SPIN"
        THR_UNDERSTEER -> "THR_UNDERSTEER"
        LATE_DATA -> "LATE_DATA"
        else -> "NONE"
    }

    fun hudLabel(cause: Int): String = when (cause) {
        BRAKE_MAX_PRESSURE -> "BRAKE MAX"
        BRAKE_LOCK -> "BRAKE LOCK"
        BRAKE_SPIN -> "BRAKE SPIN"
        BRAKE_UNDERSTEER -> "BRAKE UNDERSTEER"
        THR_WHEELSPIN -> "THR WHEELSPIN"
        THR_LATERAL -> "THR LATERAL"
        THR_SPIN -> "THR SPIN"
        THR_UNDERSTEER -> "THR UNDERSTEER"
        LATE_DATA -> "LATE DATA"
        else -> ""
    }
}

/**
 * Static assist limits for one `(GameKind, CarCategory)` slot (Sections 8A, 8B).
 * Pure Kotlin, zero Android imports, no org.json.
 */
data class AssistLimitSet(
    val brakeMaxPressureEnabled: Boolean,
    val brakeMaxPressure: Float,
    val lockEnabled: Boolean,
    val lockWheelSpeedRatio: Float,
    val lockConfirmMs: Int,
    val brakeLiftStrength: Float,
    val brakeReleasePerSec: Float,
    val wheelspinEnabled: Boolean,
    val wheelspinSlipThreshold: Float,
    val wheelspinConfirmMs: Int,
    val lateralEnabled: Boolean,
    val lateralLimitLow: Float,
    val lateralLimitMid: Float,
    val lateralLimitHigh: Float,
    val spinCatchEnabled: Boolean,
    val spinCatchBetaThreshold: Float,
    val throttleCutStrength: Float,
    val throttleReleasePerSec: Float
) {
    fun validated(gameKind: Int, category: CarCategory): AssistLimitSet {
        val def = AssistLimits.defaultFor(gameKind, category)
        if (gameKind == GameKind.UNKNOWN) return def
        val minLockConfirm = if (gameKind == GameKind.F1) 20 else 0
        return AssistLimitSet(
            brakeMaxPressureEnabled = brakeMaxPressureEnabled,
            brakeMaxPressure = finiteClamp(brakeMaxPressure, 0.30f, 1.00f, def.brakeMaxPressure),
            lockEnabled = lockEnabled,
            lockWheelSpeedRatio = finiteClamp(lockWheelSpeedRatio, 0.40f, 0.95f, def.lockWheelSpeedRatio),
            lockConfirmMs = lockConfirmMs.coerceIn(minLockConfirm, 200),
            brakeLiftStrength = finiteClamp(brakeLiftStrength, 0f, 1f, def.brakeLiftStrength),
            brakeReleasePerSec = finiteClamp(brakeReleasePerSec, 0.5f, 60f, def.brakeReleasePerSec),
            wheelspinEnabled = wheelspinEnabled,
            wheelspinSlipThreshold = finiteClamp(wheelspinSlipThreshold, 0.05f, 0.60f, def.wheelspinSlipThreshold),
            wheelspinConfirmMs = wheelspinConfirmMs.coerceIn(0, 200),
            lateralEnabled = lateralEnabled,
            lateralLimitLow = finiteClamp(lateralLimitLow, 10f, 70f, def.lateralLimitLow),
            lateralLimitMid = finiteClamp(lateralLimitMid, 10f, 70f, def.lateralLimitMid),
            lateralLimitHigh = finiteClamp(lateralLimitHigh, 10f, 70f, def.lateralLimitHigh),
            spinCatchEnabled = spinCatchEnabled,
            spinCatchBetaThreshold = finiteClamp(spinCatchBetaThreshold, 0.08f, 0.50f, def.spinCatchBetaThreshold),
            throttleCutStrength = finiteClamp(throttleCutStrength, 0f, 1f, def.throttleCutStrength),
            throttleReleasePerSec = finiteClamp(throttleReleasePerSec, 0.5f, 60f, def.throttleReleasePerSec)
        )
    }

    companion object {
        private fun finiteClamp(v: Float, lo: Float, hi: Float, fallback: Float): Float =
            if (v.isFinite()) v.coerceIn(lo, hi) else fallback
    }
}

/**
 * Per-game and per-category static assist limit defaults and fixed-size lookup table.
 * Each game owns its own copy of defaults; UNKNOWN is always passthrough.
 */
object AssistLimits {
    const val GAME_COUNT = 5 // UNKNOWN=0, FORZA_HORIZON=1, FORZA_MOTORSPORT=2, F1=3, DIRT=4
    val CATEGORY_COUNT: Int = CarCategory.values().size

    val UNKNOWN_PASSTHROUGH = AssistLimitSet(
        brakeMaxPressureEnabled = false,
        brakeMaxPressure = 1.00f,
        lockEnabled = false,
        lockWheelSpeedRatio = 0.70f,
        lockConfirmMs = 0,
        brakeLiftStrength = 0f,
        brakeReleasePerSec = 4.0f,
        wheelspinEnabled = false,
        wheelspinSlipThreshold = 0.20f,
        wheelspinConfirmMs = 0,
        lateralEnabled = false,
        lateralLimitLow = 27f,
        lateralLimitMid = 41f,
        lateralLimitHigh = 45f,
        spinCatchEnabled = false,
        spinCatchBetaThreshold = 0.15f,
        throttleCutStrength = 0f,
        throttleReleasePerSec = 3.0f
    )

    private val F1_DEFAULT = AssistLimitSet(
        brakeMaxPressureEnabled = false,
        brakeMaxPressure = 1.00f,
        lockEnabled = true,
        lockWheelSpeedRatio = 0.70f,
        lockConfirmMs = 60,
        brakeLiftStrength = 0.50f,
        brakeReleasePerSec = 4.0f,
        wheelspinEnabled = true,
        wheelspinSlipThreshold = 0.20f,
        wheelspinConfirmMs = 60,
        lateralEnabled = false,
        lateralLimitLow = 27f,
        lateralLimitMid = 41f,
        lateralLimitHigh = 45f,
        spinCatchEnabled = true,
        spinCatchBetaThreshold = 0.15f,
        throttleCutStrength = 0.60f,
        throttleReleasePerSec = 3.0f
    )

    private fun legacyDefault(category: CarCategory): AssistLimitSet {
        val brakeRel = when (category) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 12f
            CarCategory.ROAD -> 6f
            CarCategory.RALLY -> 10f
            else -> 8f
        }
        val thrThresh = when (category) {
            CarCategory.FORMULA -> 0.16f
            CarCategory.PROTOTYPE -> 0.15f
            CarCategory.GT -> 0.13f
            CarCategory.TOURING -> 0.12f
            CarCategory.ROAD -> 0.10f
            CarCategory.RALLY -> 0.28f
            CarCategory.AUTO -> 0.12f
        }
        val spinBeta = when (category) {
            CarCategory.FORMULA -> 0.22f
            CarCategory.PROTOTYPE -> 0.20f
            CarCategory.RALLY -> 0.34f
            CarCategory.ROAD -> 0.16f
            else -> 0.18f
        }
        val thrRel = when (category) {
            CarCategory.FORMULA, CarCategory.PROTOTYPE -> 12f
            CarCategory.ROAD -> 5.5f
            CarCategory.RALLY -> 9f
            else -> 8f
        }
        return AssistLimitSet(
            brakeMaxPressureEnabled = false,
            brakeMaxPressure = 1.00f,
            lockEnabled = true,
            lockWheelSpeedRatio = 0.70f,
            lockConfirmMs = 30,
            brakeLiftStrength = 1.0f,
            brakeReleasePerSec = brakeRel,
            wheelspinEnabled = true,
            wheelspinSlipThreshold = thrThresh,
            wheelspinConfirmMs = 0,
            lateralEnabled = false,
            lateralLimitLow = 27f,
            lateralLimitMid = 41f,
            lateralLimitHigh = 45f,
            spinCatchEnabled = true,
            spinCatchBetaThreshold = spinBeta,
            throttleCutStrength = 1.0f,
            throttleReleasePerSec = thrRel
        )
    }

    fun defaultFor(gameKind: Int, category: CarCategory): AssistLimitSet = when (gameKind) {
        GameKind.F1 -> F1_DEFAULT
        GameKind.FORZA_HORIZON -> legacyDefault(category)
        GameKind.FORZA_MOTORSPORT -> legacyDefault(category)
        GameKind.DIRT -> legacyDefault(category)
        else -> UNKNOWN_PASSTHROUGH
    }
}

/**
 * Fixed-size array table of [AssistLimitSet]s indexed by `(GameKind, CarCategory)`.
 * Zero allocation on lookup ([get]).
 */
class AssistLimitTable {
    private val cats = CarCategory.values()
    private val table = Array(AssistLimits.GAME_COUNT * cats.size) { idx ->
        val g = idx / cats.size
        val c = cats[idx % cats.size]
        AssistLimits.defaultFor(g, c)
    }

    private fun slotIndex(gameKind: Int, category: CarCategory): Int =
        gameKind * cats.size + category.ordinal

    fun get(gameKind: Int, category: CarCategory): AssistLimitSet {
        if (gameKind !in 0 until AssistLimits.GAME_COUNT) return AssistLimits.UNKNOWN_PASSTHROUGH
        return table[slotIndex(gameKind, category)]
    }

    fun set(gameKind: Int, category: CarCategory, limits: AssistLimitSet) {
        if (gameKind !in 1 until AssistLimits.GAME_COUNT) return
        table[slotIndex(gameKind, category)] = limits.validated(gameKind, category)
    }

    fun resetCategory(gameKind: Int, category: CarCategory) {
        if (gameKind !in 0 until AssistLimits.GAME_COUNT) return
        table[slotIndex(gameKind, category)] = AssistLimits.defaultFor(gameKind, category)
    }

    fun resetGame(gameKind: Int) {
        if (gameKind !in 0 until AssistLimits.GAME_COUNT) return
        for (c in cats) {
            table[slotIndex(gameKind, c)] = AssistLimits.defaultFor(gameKind, c)
        }
    }

    fun resetAll() {
        for (g in 0 until AssistLimits.GAME_COUNT) {
            resetGame(g)
        }
    }

    fun isDefault(gameKind: Int, category: CarCategory): Boolean {
        if (gameKind !in 0 until AssistLimits.GAME_COUNT) return true
        return table[slotIndex(gameKind, category)] == AssistLimits.defaultFor(gameKind, category)
    }
}
