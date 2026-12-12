package com.stintpilot.assist

import com.stintpilot.input.BindTable
import com.stintpilot.input.GamepadState
import com.stintpilot.input.OutputAction
import com.stintpilot.input.TriggerSide
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.strategy.TunableSnapshot
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

interface ShiftLogSink {
    fun onShiftEvent(line: String)
}

/**
 * Upshift-only Auto-Shifter, Forza Manual-with-Clutch Macro, and 11G Self-Audit engine
 * (Sections 11B, 11C, 11D, 11D.1, 11E, 11F, 11G).
 *
 * Pure Kotlin, zero Android imports, zero heap allocation on the `drift-input` tick hot path.
 */
class AutoShifter(val learner: ShiftLearner = ShiftLearner()) {
    companion object {
        private const val POWER_RING_SIZE = 64
        private const val MAX_AUDIT_POOL = 128
        private const val MAX_MACRO_HISTORY = 5
    }

    enum class MacroPhase {
        IDLE,
        CLUTCH_LEAD,
        SHIFT_HOLD,
        WAIT_RELEASE,
        CLUTCH_RELEASE_RAMP,
        COOLDOWN
    }

    enum class AuditState(val label: String) {
        LEARNING("Learning"),
        LOCKED("Locked"),
        AT_RANGE_LIMIT("At range limit"),
        OSCILLATING("Oscillating"),
        SUSPENDED("Suspended")
    }

    // ---- Runtime shift state (zero-alloc) ----
    private var prevGear = 0
    private var prevRpm = 0f
    private var prevRpmNs = 0L
    private var rpmRatePerSec = 0f

    private var lastManualDownshiftMs = 0L
    private var prevManualDownPressed = false
    private var prevManualUpPressed = false

    private var lastShiftSentMs = 0L
    private var pendingShiftFromGear = 0
    private var pendingShiftToGear = 0
    private var pendingShiftSentMs = 0L
    private var pendingShiftIsAuto = false
    private var pendingShiftDecisionRpm = 0f
    private var pendingShiftPredictedRpm = 0
    private var pendingShiftCrossoverRpm = 0
    private var pendingShiftModeOffset = 0
    private var pendingShiftClutchVal = 0f

    // ---- Clutch macro state (11D, 11D.1) ----
    var macroPhase: MacroPhase = MacroPhase.IDLE
        private set
    private var macroPhaseStartMs = 0L
    private var macroStartMs = 0L
    private var macroAction: OutputAction = OutputAction.SHIFT_UP
    private var macroIsDownshift = false
    private var macroStartGear = 0
    private var outShiftUpActive = false
    private var outShiftDownActive = false
    private var outClutchActive = false
    private var suppressManualDown = false
    private val last5MacroTimings = Array(MAX_MACRO_HISTORY) { "" }
    private var macroHistHead = 0

    // ---- Calibration state (11D) ----
    var calibrating: Boolean = false
        private set
    private var calStepIndex = 0
    private var calBestLeadMs = 0
    private var calBestReleaseMs = 0

    // ---- Power ring buffer for 11G Self-Audit ----
    private val ringMs = LongArray(POWER_RING_SIZE)
    private val ringPowerW = FloatArray(POWER_RING_SIZE)
    private val ringThrottle = FloatArray(POWER_RING_SIZE)
    private val ringBrake = FloatArray(POWER_RING_SIZE)
    private val ringSpeed = FloatArray(POWER_RING_SIZE)
    private val ringFuelMix = IntArray(POWER_RING_SIZE)
    private val ringErs = IntArray(POWER_RING_SIZE)
    private val ringDrs = IntArray(POWER_RING_SIZE)
    private var ringHead = 0
    private var ringCount = 0

    // Pending audit after gear change
    private var auditPending = false
    private var auditShiftMs = 0L
    private var auditGearChangeMs = 0L
    private var auditGearFrom = 0
    private var auditGearTo = 0
    private var auditIsManual = false
    private var auditModeOffset = 0
    private var auditExcludedReason: String? = null
    private var auditPBefore = 0f
    private var auditFuelMixBefore = 0
    private var auditErsBefore = 0
    private var auditDrsBefore = 0

    // ---- 11G Audit Pool & Session Offset ----
    private val auditPool = FloatArray(MAX_AUDIT_POOL)
    var auditPoolCount: Int = 0
        private set
    var auditPoolTarget: Int = 12
        private set
    var sessionOffsetRpm: Int = 0
        private set
    var auditState: AuditState = AuditState.LEARNING
        private set
    var lastAdjustReason: String = ""
        private set
    private var lastAdjustMs = 0L
    private var lastAdjustSign = 0
    private var gainDampFactor = 1.0f
    private var totalShiftsSinceReset = 0
    private var missedShiftsSinceReset = 0

    // ---- Published HUD / status fields ----
    @Volatile var suspendedReason: String? = null
    @Volatile var lastDecisionText: String = ""
    @Volatile var lastCrossoverRpm: Int = 0
    @Volatile var lastDelayMedianMs: Int = 65
    @Volatile var macroTimelineSummary: String = ""

    fun reset() {
        prevGear = 0
        prevRpm = 0f
        prevRpmNs = 0L
        rpmRatePerSec = 0f
        lastManualDownshiftMs = 0L
        prevManualDownPressed = false
        prevManualUpPressed = false
        lastShiftSentMs = 0L
        pendingShiftToGear = 0
        macroPhase = MacroPhase.IDLE
        macroAction = OutputAction.SHIFT_UP
        outShiftUpActive = false
        outShiftDownActive = false
        outClutchActive = false
        suppressManualDown = false
        auditPending = false
        ringHead = 0
        ringCount = 0
        auditPoolCount = 0
        totalShiftsSinceReset = 0
        missedShiftsSinceReset = 0
        suspendedReason = null
        lastDecisionText = ""
    }

    fun resetAuditOffset() {
        sessionOffsetRpm = 0
        auditPoolCount = 0
        gainDampFactor = 1.0f
        lastAdjustSign = 0
        auditState = AuditState.LEARNING
        lastAdjustReason = "Reset to baseline"
    }

    fun nudgeOffset(deltaRpm: Int) {
        sessionOffsetRpm = (sessionOffsetRpm + deltaRpm).coerceIn(-1500, 1500)
        auditPoolCount = 0
        lastAdjustReason = "Driver nudge ${if (deltaRpm >= 0) "+" else ""}$deltaRpm rpm"
    }

    fun startCalibration() {
        calibrating = true
        calStepIndex = 0
        calBestLeadMs = 0
        calBestReleaseMs = 0
        lastDecisionText = "Calibration armed"
    }

    fun stopCalibration() {
        calibrating = false
    }

    fun recentMacroHistory(): List<String> = last5MacroTimings.filter { it.isNotEmpty() }

    /**
     * Requests a stationary/pit-lane test shift (11D.1). Enforced by speed < 2 m/s and pit/neutral.
     */
    fun triggerTestShift(
        t: ForzaTelemetry?,
        nowMs: Long,
        log: ShiftLogSink?
    ): Boolean {
        if (t != null && t.speed > 2.0f && t.pitStatus == 0) {
            lastDecisionText = "Test shift blocked (car moving)"
            return false
        }
        if (macroPhase != MacroPhase.IDLE) return false
        startMacro(OutputAction.SHIFT_UP, isDownshift = false, gear = t?.gear ?: 0, nowMs = nowMs)
        log?.onShiftEvent("test_shift_started speed=${t?.speed ?: 0f} gear=${t?.gear ?: 0}")
        lastDecisionText = "Test shift fired"
        return true
    }

    /**
     * Critical-path tick on `drift-input`. Modifies [outState.buttons] via [BindTable.applyOutputMask]
     * and optionally [outState.lt]/[outState.rt] for trigger clutch or throttle lift. Zero heap allocations.
     */
    fun tick(
        nowNs: Long,
        t: ForzaTelemetry?,
        telemetryFresh: Boolean,
        dataAgeOk: Boolean,
        latencyMs: Int,
        spAllowed: Boolean,
        carId: String,
        mode: StrategyMode,
        pedalEngine: PedalEngine,
        binds: BindTable,
        manualUpPressed: Boolean,
        manualDownPressed: Boolean,
        brakingZoneDistAheadM: Float,
        totalLaps: Int,
        markerExcluded: Boolean,
        tunables: TunableSnapshot?,
        outState: GamepadState,
        log: ShiftLogSink?
    ) {
        val nowMs = nowNs / 1_000_000L
        val enabled = tunables?.getBool("autoshift.enabled", false) ?: false
        val isForza = t != null && (t.game == GameKind.FORZA_MOTORSPORT || t.game == GameKind.FORZA_HORIZON)
        val forzaMode = tunables?.getString("clutch.forza_mode", "MANUAL") ?: "MANUAL"
        val useClutchMacro = isForza && forzaMode == "MANUAL_CLUTCH" &&
            (tunables?.getBool("clutch.macro_enabled", true) ?: true)
        val clutchBound = binds.clutchIsTrigger || binds.clutchOutBit != 0

        outShiftUpActive = false
        outShiftDownActive = false
        outClutchActive = false
        suppressManualDown = false

        // Track manual downshift & upshift edges
        val downEdge = manualDownPressed && !prevManualDownPressed
        val upEdge = manualUpPressed && !prevManualUpPressed
        prevManualDownPressed = manualDownPressed
        prevManualUpPressed = manualUpPressed

        if (downEdge) {
            lastManualDownshiftMs = nowMs
            // 11D: Intercept manual downshift in Manual-with-Clutch mode
            if (useClutchMacro && clutchBound && binds.shiftDownOutBit != 0) {
                startMacro(OutputAction.SHIFT_DOWN, isDownshift = true, gear = t?.gear ?: 0, nowMs = nowMs)
                lastDecisionText = "Downshift clutch macro"
            }
        }

        // 11C: Manual upshift ALWAYS wins in any state
        if (upEdge) {
            if (macroPhase != MacroPhase.IDLE && !macroIsDownshift) {
                macroPhase = MacroPhase.IDLE
            }
            lastShiftSentMs = nowMs
            if (t != null) {
                beginPendingShift(t.gear, t.gear + 1, nowMs, false, t.rpm, t.rpm.toInt(), 0, 0, t.clutch / 100f)
            }
            lastDecisionText = "Manual upshift"
        }

        // Record telemetry power ring & learner
        if (t != null && telemetryFresh && t.raceOn != 0) {
            recordTelemetry(nowNs, nowMs, t, carId, pedalEngine, totalLaps, markerExcluded, tunables, log)
        }

        // Advance active clutch macro if running
        if (macroPhase != MacroPhase.IDLE) {
            stepMacro(nowMs, t, useClutchMacro, binds, tunables, outState, log)
        } else if (pendingShiftToGear > 0 && nowMs - pendingShiftSentMs > (tunables?.getInt("autoshift.confirm_timeout_ms", 450) ?: 450)) {
            missedShiftsSinceReset++
            log?.onShiftEvent("shift_missed from=$pendingShiftFromGear to=$pendingShiftToGear rpm=${pendingShiftDecisionRpm.toInt()}")
            pendingShiftToGear = 0
            checkMissedShiftSuspend(tunables)
        }

        // Check suspension reasons (11C)
        val missingList = binds.missingForAutoShift(useClutchMacro)
        suspendedReason = when {
            !enabled -> null
            !spAllowed -> "Online / unconfirmed SP"
            missingList.isNotEmpty() -> "Bind missing: ${missingList[0]}"
            t == null || !telemetryFresh || t.raceOn == 0 -> "Paused / no telemetry"
            !dataAgeOk -> "Stale telemetry (${latencyMs}ms)"
            else -> null
        }

        if (suspendedReason == null && enabled && t != null && !upEdge && macroPhase == MacroPhase.IDLE) {
            evaluateAutoUpshift(
                nowMs = nowMs,
                t = t,
                latencyMs = latencyMs,
                carId = carId,
                mode = mode,
                pedalEngine = pedalEngine,
                useClutchMacro = useClutchMacro,
                clutchBound = clutchBound,
                brakingZoneDistAheadM = brakingZoneDistAheadM,
                tunables = tunables,
                log = log
            )
            // Re-step if we just entered SHIFT_HOLD or CLUTCH_LEAD this tick
            if (macroPhase != MacroPhase.IDLE) {
                stepMacro(nowMs, t, useClutchMacro, binds, tunables, outState, log)
            }
        }

        outState.buttons = binds.applyOutputMask(
            baseMask = outState.buttons,
            shiftUpActive = outShiftUpActive,
            shiftDownActive = outShiftDownActive,
            clutchButtonActive = outClutchActive && !binds.clutchIsTrigger,
            suppressManualShiftDown = suppressManualDown
        )
    }

    private fun evaluateAutoUpshift(
        nowMs: Long,
        t: ForzaTelemetry,
        latencyMs: Int,
        carId: String,
        mode: StrategyMode,
        pedalEngine: PedalEngine,
        useClutchMacro: Boolean,
        clutchBound: Boolean,
        brakingZoneDistAheadM: Float,
        tunables: TunableSnapshot?,
        log: ShiftLogSink?
    ) {
        val gear = t.gear
        val maxGears = if (t.maxGears in 2..8) t.maxGears else 8
        if (gear !in 1 until maxGears) return
        val allowedMask = tunables?.getInt("autoshift.allowed_gears_mask", 0b11111110) ?: 0b11111110
        if ((allowedMask and (1 shl gear)) == 0) return

        val minSpeed = tunables?.getFloat("autoshift.min_speed_mps", 8f) ?: 8f
        if (t.speed < minSpeed) return

        val thrPct = (t.accel / 255f) * 100f
        val brkNorm = t.brake / 255f
        if (brkNorm > 0.05f) return

        val minInterval = (tunables?.getInt("autoshift.min_interval_ms", 250) ?: 250).toLong()
        if (nowMs - lastShiftSentMs < minInterval) return

        val downHold = (tunables?.getInt("autoshift.downshift_hold_ms", 450) ?: 450).toLong()
        if (nowMs - lastManualDownshiftMs < downHold || thrPct < 25f) return

        val maxRpm = if (t.rpmMax > 3000f) t.rpmMax else learner.carData(carId).observedMaxRpm.toFloat()
        val limiterProtect = tunables?.getBool("autoshift.limiter_protect", true) ?: true
        val limiterMargin = tunables?.getInt("autoshift.limiter_margin_rpm", 180) ?: 180
        val atLimiter = limiterProtect && maxRpm > 3000f && t.rpm >= (maxRpm - limiterMargin)

        val minThr = tunables?.getFloat("autoshift.min_throttle", 90f) ?: 90f
        if (thrPct < minThr && !atLimiter) return

        val bzCheck = tunables?.getBool("autoshift.braking_zone_check", true) ?: true
        val bzDist = tunables?.getFloat("autoshift.braking_zone_dist_m", 45f) ?: 45f
        if (bzCheck && !atLimiter && brakingZoneDistAheadM in 0f..bzDist) return

        val isF1 = t.game == GameKind.F1
        val ersDeploying = t.ersDeployMode >= 2
        val learnedCross = learner.crossoverRpm(carId, gear, t.fuelMix, ersDeploying, maxRpm)
        val fallbackKey = "autoshift.fallback_rpm_g$gear"
        val fallbackTunable = tunables?.getInt(fallbackKey, 12500) ?: 12500
        val baseRpm = if (learnedCross > 0) learnedCross else learner.fallbackRpmForGear(carId, gear, isF1, fallbackTunable)

        var modeOffset = 0
        if (mode == StrategyMode.TIRE_SAVE && gear <= 3 && pedalEngine.wheelspinTrimActive) {
            modeOffset = -(tunables?.getInt("autoshift.tire_save_short_shift_rpm", 450) ?: 450)
        } else if (mode == StrategyMode.FUEL_SAVE) {
            modeOffset = -(tunables?.getInt("autoshift.fuel_save_short_shift_rpm", 0) ?: 0)
        }
        val globalOffset = tunables?.getInt("autoshift.rpm_offset", 0) ?: 0
        val targetRpm = baseRpm + globalOffset + sessionOffsetRpm + modeOffset
        lastCrossoverRpm = baseRpm

        val delayOverride = tunables?.getInt("autoshift.latency_override_ms", 0) ?: 0
        val pressDelayMs = learner.carData(carId).medianDelayMs(65)
        lastDelayMedianMs = pressDelayMs
        val totalDelayMs = if (delayOverride > 0) delayOverride else (latencyMs.coerceAtLeast(0) + pressDelayMs)
        val predictedRpm = (t.rpm + rpmRatePerSec * (totalDelayMs / 1000f)).toInt()

        if (predictedRpm >= targetRpm || atLimiter) {
            lastShiftSentMs = nowMs
            totalShiftsSinceReset++
            beginPendingShift(
                fromGear = gear,
                toGear = gear + 1,
                nowMs = nowMs,
                isAuto = true,
                decRpm = t.rpm,
                predRpm = predictedRpm,
                crossRpm = baseRpm,
                modeOffset = modeOffset,
                clutchVal = t.clutch / 100f
            )
            if (useClutchMacro && clutchBound) {
                startMacro(OutputAction.SHIFT_UP, isDownshift = false, gear = gear, nowMs = nowMs)
            } else {
                macroAction = OutputAction.SHIFT_UP
                macroIsDownshift = false
                macroPhase = MacroPhase.SHIFT_HOLD
                macroPhaseStartMs = nowMs
                macroStartMs = nowMs
                macroStartGear = gear
            }
            lastDecisionText = "Upshift G$gear->G${gear + 1} @${t.rpm.toInt()} (pred $predictedRpm, target $targetRpm)"
            log?.onShiftEvent(
                "shift auto=1 from=$gear to=${gear + 1} rpm=${t.rpm.toInt()} pred_rpm=$predictedRpm " +
                    "crossover=$baseRpm offset=${globalOffset + sessionOffsetRpm} mode_offset=$modeOffset " +
                    "mode=${mode.name} thr=${thrPct.toInt()} spd=${t.speed.toInt()} delay_med=$pressDelayMs"
            )
        }
    }

    private fun beginPendingShift(
        fromGear: Int,
        toGear: Int,
        nowMs: Long,
        isAuto: Boolean,
        decRpm: Float,
        predRpm: Int,
        crossRpm: Int,
        modeOffset: Int,
        clutchVal: Float
    ) {
        pendingShiftFromGear = fromGear
        pendingShiftToGear = toGear
        pendingShiftSentMs = nowMs
        pendingShiftIsAuto = isAuto
        pendingShiftDecisionRpm = decRpm
        pendingShiftPredictedRpm = predRpm
        pendingShiftCrossoverRpm = crossRpm
        pendingShiftModeOffset = modeOffset
        pendingShiftClutchVal = clutchVal
    }

    private fun startMacro(
        action: OutputAction,
        isDownshift: Boolean,
        gear: Int,
        nowMs: Long
    ) {
        macroAction = action
        macroIsDownshift = isDownshift
        macroStartGear = gear
        macroStartMs = nowMs
        macroPhaseStartMs = nowMs
        macroPhase = MacroPhase.CLUTCH_LEAD
    }

    private fun setMacroShiftOut(active: Boolean) {
        if (macroAction == OutputAction.SHIFT_DOWN) outShiftDownActive = active
        else outShiftUpActive = active
    }

    private fun setMacroClutchTrigger(outState: GamepadState, binds: BindTable, amount: Float) {
        if (!binds.clutchIsTrigger) return
        when (binds.clutchTriggerSide) {
            TriggerSide.LT -> outState.lt = max(outState.lt, amount)
            TriggerSide.RT -> outState.rt = max(outState.rt, amount)
        }
    }

    private fun stepMacro(
        nowMs: Long,
        t: ForzaTelemetry?,
        useClutch: Boolean,
        binds: BindTable,
        tunables: TunableSnapshot?,
        outState: GamepadState,
        log: ShiftLogSink?
    ) {
        val minHoldFloor = tunables?.getInt("clutch.min_hold_floor_ms", 30) ?: 30
        val leadMs = if (macroIsDownshift) (tunables?.getInt("clutch.downshift_lead_ms", 30) ?: 30)
        else (tunables?.getInt("clutch.lead_ms", 20) ?: 20)
        val shiftHoldMs = max(minHoldFloor, tunables?.getInt("clutch.shift_hold_ms", 50) ?: 50)
        val releaseDelayMs = tunables?.getInt("clutch.release_delay_ms", 80) ?: 80
        val releaseRampMs = tunables?.getInt("clutch.release_ramp_ms", 0) ?: 0
        val timeoutMs = tunables?.getInt("clutch.timeout_ms", 350) ?: 350
        val cooldownMs = tunables?.getInt("clutch.cooldown_ms", 120) ?: 120
        val closedLoop = tunables?.getBool("clutch.closed_loop", true) ?: true
        val clutchThresh = tunables?.getFloat("clutch.confirm_threshold", 0.70f) ?: 0.70f
        val liftMs = tunables?.getInt("clutch.throttle_lift_ms", 0) ?: 0
        val liftAmt = tunables?.getFloat("clutch.throttle_lift_amount", 0f) ?: 0f

        macroTimelineSummary = "lead=${leadMs}ms hold=${shiftHoldMs}ms rel=${releaseDelayMs}ms ramp=${releaseRampMs}ms"

        if (macroPhase != MacroPhase.COOLDOWN && nowMs - macroStartMs > timeoutMs) {
            val snap = "timeout=${timeoutMs}ms lead=$leadMs hold=$shiftHoldMs rel=$releaseDelayMs gear=${t?.gear ?: -1}"
            last5MacroTimings[macroHistHead] = snap
            macroHistHead = (macroHistHead + 1) % MAX_MACRO_HISTORY
            log?.onShiftEvent("clutch_macro_failed $snap")
            macroPhase = MacroPhase.COOLDOWN
            macroPhaseStartMs = nowMs
            return
        }

        val elapsed = nowMs - macroPhaseStartMs
        when (macroPhase) {
            MacroPhase.CLUTCH_LEAD -> {
                if (useClutch) {
                    outClutchActive = true
                    setMacroClutchTrigger(outState, binds, 1f)
                }
                if (macroIsDownshift) suppressManualDown = true
                val clutchNorm = (t?.clutch ?: 0) / 100f
                val clutchConfirmed = closedLoop && clutchNorm >= clutchThresh
                if (elapsed >= leadMs || clutchConfirmed) {
                    macroPhase = MacroPhase.SHIFT_HOLD
                    macroPhaseStartMs = nowMs
                    setMacroShiftOut(true)
                }
            }
            MacroPhase.SHIFT_HOLD -> {
                if (useClutch) {
                    outClutchActive = true
                    setMacroClutchTrigger(outState, binds, 1f)
                }
                setMacroShiftOut(true)
                if (!macroIsDownshift && liftMs > 0 && liftAmt > 0f && elapsed < liftMs) {
                    outState.rt = (outState.rt * (1f - liftAmt)).coerceIn(0f, 1f)
                }
                if (elapsed >= shiftHoldMs) {
                    setMacroShiftOut(false)
                    if (!useClutch) {
                        macroPhase = MacroPhase.COOLDOWN
                        macroPhaseStartMs = nowMs
                    } else {
                        macroPhase = MacroPhase.WAIT_RELEASE
                        macroPhaseStartMs = nowMs
                    }
                }
            }
            MacroPhase.WAIT_RELEASE -> {
                outClutchActive = true
                setMacroClutchTrigger(outState, binds, 1f)
                val gearChanged = closedLoop && t != null && t.gear != macroStartGear && t.gear > 0
                if (elapsed >= releaseDelayMs || gearChanged) {
                    if (releaseRampMs > 0 && binds.clutchIsTrigger) {
                        macroPhase = MacroPhase.CLUTCH_RELEASE_RAMP
                        macroPhaseStartMs = nowMs
                    } else {
                        outClutchActive = false
                        macroPhase = MacroPhase.COOLDOWN
                        macroPhaseStartMs = nowMs
                    }
                }
            }
            MacroPhase.CLUTCH_RELEASE_RAMP -> {
                val frac = (1f - elapsed.toFloat() / max(1, releaseRampMs)).coerceIn(0f, 1f)
                setMacroClutchTrigger(outState, binds, frac)
                if (elapsed >= releaseRampMs) {
                    macroPhase = MacroPhase.COOLDOWN
                    macroPhaseStartMs = nowMs
                }
            }
            MacroPhase.COOLDOWN -> {
                if (elapsed >= cooldownMs) {
                    macroPhase = MacroPhase.IDLE
                }
            }
            MacroPhase.IDLE -> {}
        }
    }

    private fun recordTelemetry(
        nowNs: Long,
        nowMs: Long,
        t: ForzaTelemetry,
        carId: String,
        pedalEngine: PedalEngine,
        totalLaps: Int,
        markerExcluded: Boolean,
        tunables: TunableSnapshot?,
        log: ShiftLogSink?
    ) {
        if (prevRpmNs > 0L && nowNs > prevRpmNs) {
            val dt = (nowNs - prevRpmNs) / 1_000_000_000f
            if (dt in 0.002f..0.25f) {
                val rawRate = (t.rpm - prevRpm) / dt
                rpmRatePerSec += 0.35f * (rawRate - rpmRatePerSec)
            }
        }
        prevRpm = t.rpm
        prevRpmNs = nowNs

        learner.onTelemetrySample(
            carId = carId,
            gear = t.gear,
            rpm = t.rpm,
            maxRpm = t.rpmMax,
            speedMps = t.speed,
            throttle = t.accel / 255f,
            brake = t.brake / 255f,
            clutchNorm = t.clutch / 100f,
            powerW = t.power,
            fuelMix = t.fuelMix,
            ersDeploying = t.ersDeployMode >= 2,
            wheelspinTrimActive = pedalEngine.wheelspinTrimActive,
            lockTrimActive = pedalEngine.lockTrimActive
        )

        ringMs[ringHead] = nowMs
        ringPowerW[ringHead] = t.power
        ringThrottle[ringHead] = (t.accel / 255f) * 100f
        ringBrake[ringHead] = t.brake / 255f
        ringSpeed[ringHead] = t.speed
        ringFuelMix[ringHead] = t.fuelMix
        ringErs[ringHead] = t.ersDeployMode
        ringDrs[ringHead] = t.drsActive
        ringHead = (ringHead + 1) % POWER_RING_SIZE
        if (ringCount < POWER_RING_SIZE) ringCount++

        if (prevGear in 1..8 && t.gear > prevGear && t.gear in 2..8) {
            if (pendingShiftToGear == t.gear) {
                val delayMs = (nowMs - pendingShiftSentMs).toInt()
                learner.carData(carId).recordDelayMs(delayMs)
                pendingShiftToGear = 0
            }
            startShiftAuditCapture(
                nowMs = nowMs,
                fromGear = prevGear,
                toGear = t.gear,
                t = t,
                pedalEngine = pedalEngine,
                markerExcluded = markerExcluded,
                tunables = tunables
            )
        }
        prevGear = t.gear

        if (auditPending) {
            val afterWinMs = (tunables?.getInt("autoshift.audit_after_window_ms", 80) ?: 80).toLong()
            if (nowMs - auditGearChangeMs >= afterWinMs + 25L) {
                finishShiftAuditCapture(t, totalLaps, tunables, log)
            }
        }
    }

    private fun startShiftAuditCapture(
        nowMs: Long,
        fromGear: Int,
        toGear: Int,
        t: ForzaTelemetry,
        pedalEngine: PedalEngine,
        markerExcluded: Boolean,
        tunables: TunableSnapshot?
    ) {
        val beforeWinMs = (tunables?.getInt("autoshift.audit_before_window_ms", 45) ?: 45).toLong()
        val minThr = tunables?.getFloat("autoshift.audit_min_throttle", 95f) ?: 95f
        val shiftT = if (pendingShiftSentMs > 0L && nowMs - pendingShiftSentMs < 500L) pendingShiftSentMs else nowMs

        var sumP = 0f
        var cnt = 0
        var thrOk = true
        var brkOk = true
        for (i in 0 until ringCount) {
            val idx = (ringHead - 1 - i + POWER_RING_SIZE) % POWER_RING_SIZE
            val ts = ringMs[idx]
            if (ts in (shiftT - beforeWinMs)..shiftT) {
                if (ringThrottle[idx] < minThr) thrOk = false
                if (ringBrake[idx] > 0.05f) brkOk = false
                sumP += ringPowerW[idx]
                cnt++
            }
        }

        var excl: String? = null
        if (cnt == 0 || sumP <= 100f) excl = "no_power_before"
        else if (!thrOk) excl = "partial_throttle_before"
        else if (!brkOk) excl = "braking_before"
        else if (pedalEngine.wheelspinTrimActive) excl = "wheelspin_trim"
        else if (pedalEngine.lockTrimActive) excl = "lock_trim"
        else if (markerExcluded) excl = "marker_excluded"
        else if (t.safetyCarStatus > 0) excl = "safety_car"
        else if (t.pitStatus != 0) excl = "pit_lane"
        else if (pendingShiftModeOffset != 0) excl = "mode_offset"

        auditPending = true
        auditShiftMs = shiftT
        auditGearChangeMs = nowMs
        auditGearFrom = fromGear
        auditGearTo = toGear
        auditIsManual = !pendingShiftIsAuto
        auditModeOffset = pendingShiftModeOffset
        auditExcludedReason = excl
        auditPBefore = if (cnt > 0) sumP / cnt else 0f
        auditFuelMixBefore = t.fuelMix
        auditErsBefore = t.ersDeployMode
        auditDrsBefore = t.drsActive
    }

    private fun finishShiftAuditCapture(
        t: ForzaTelemetry,
        totalLaps: Int,
        tunables: TunableSnapshot?,
        log: ShiftLogSink?
    ) {
        auditPending = false
        val afterWinMs = (tunables?.getInt("autoshift.audit_after_window_ms", 80) ?: 80).toLong()
        val minThr = tunables?.getFloat("autoshift.audit_min_throttle", 95f) ?: 95f

        var sumP = 0f
        var cnt = 0
        var thrOk = true
        var brkOk = true
        for (i in 0 until ringCount) {
            val idx = (ringHead - 1 - i + POWER_RING_SIZE) % POWER_RING_SIZE
            val ts = ringMs[idx]
            if (ts in (auditGearChangeMs + 20L)..(auditGearChangeMs + 20L + afterWinMs)) {
                if (ringThrottle[idx] < minThr) thrOk = false
                if (ringBrake[idx] > 0.05f) brkOk = false
                sumP += ringPowerW[idx]
                cnt++
            }
        }

        var excl = auditExcludedReason
        if (excl == null) {
            excl = when {
                cnt == 0 || sumP <= 100f -> "no_power_after"
                !thrOk -> "partial_throttle_after"
                !brkOk -> "braking_after"
                t.fuelMix != auditFuelMixBefore -> "fuel_mix_changed"
                t.ersDeployMode != auditErsBefore -> "ers_changed"
                t.drsActive != auditDrsBefore -> "drs_changed"
                else -> null
            }
        }

        val pAfter = if (cnt > 0) sumP / cnt else 0f
        val err = if (auditPBefore > 100f && pAfter > 100f) (pAfter - auditPBefore) / auditPBefore else Float.NaN
        val valid = excl == null && err.isFinite()

        log?.onShiftEvent(
            "shift_audit gear=${auditGearFrom}->${auditGearTo} manual=${if (auditIsManual) 1 else 0} " +
                "err=${if (err.isFinite()) "%.4f".format(err) else "nan"} valid=${if (valid) 1 else 0} " +
                "reason=${excl ?: "ok"} ice_wear=${t.engineIceWear} mguk_wear=${t.engineMgukWear} offset=$sessionOffsetRpm"
        )

        if (!valid) return
        val enabled = tunables?.getBool("autoshift.audit_enabled", true) ?: true
        val frozen = tunables?.getBool("autoshift.audit_frozen", false) ?: false
        if (!enabled || frozen) {
            auditState = if (frozen) AuditState.LOCKED else AuditState.LEARNING
            return
        }
        if (auditState == AuditState.SUSPENDED) return

        val poolTarget = if (totalLaps >= 20) {
            (tunables?.getInt("autoshift.audit_pool_size_long", 24) ?: 24).coerceIn(4, MAX_AUDIT_POOL)
        } else {
            (tunables?.getInt("autoshift.audit_pool_size", 12) ?: 12).coerceIn(4, MAX_AUDIT_POOL)
        }
        auditPoolTarget = poolTarget
        if (auditPoolCount < poolTarget) {
            auditPool[auditPoolCount++] = err
        }
        if (auditPoolCount < poolTarget) return

        val medianErr = medianOfPool(auditPoolCount)
        val deadBand = tunables?.getFloat("autoshift.audit_dead_band", 0.015f) ?: 0.015f
        val cooldownMs = (tunables?.getInt("autoshift.audit_cooldown_s", 20) ?: 20) * 1000L
        val nowMs = auditGearChangeMs

        if (abs(medianErr) <= deadBand) {
            auditPoolCount = 0
            auditState = AuditState.LEARNING
            return
        }
        if (nowMs - lastAdjustMs < cooldownMs) return

        val gain = (tunables?.getFloat("autoshift.audit_gain_rpm", 1800f) ?: 1800f) * gainDampFactor
        val maxStep = tunables?.getInt("autoshift.audit_max_step_rpm", 120) ?: 120
        val range = tunables?.getInt("autoshift.audit_offset_range_rpm", 500) ?: 500

        val rawDelta = (-medianErr * gain).toInt().coerceIn(-maxStep, maxStep)
        if (rawDelta == 0) {
            auditPoolCount = 0
            return
        }
        val sign = if (rawDelta > 0) 1 else -1
        if (lastAdjustSign != 0 && sign != lastAdjustSign) {
            gainDampFactor = (gainDampFactor * 0.5f).coerceAtLeast(0.25f)
            auditState = AuditState.OSCILLATING
        } else {
            auditState = AuditState.LEARNING
        }
        lastAdjustSign = sign

        val oldOffset = sessionOffsetRpm
        val newOffset = (oldOffset + rawDelta).coerceIn(-range, range)
        if (abs(newOffset) >= range) {
            auditState = AuditState.AT_RANGE_LIMIT
        }
        sessionOffsetRpm = newOffset
        lastAdjustMs = nowMs
        auditPoolCount = 0
        lastAdjustReason = "med_err=${"%.3f".format(medianErr)} step=${newOffset - oldOffset}rpm"
        log?.onShiftEvent(
            "shift_adjust pool=$poolTarget med_err=${"%.4f".format(medianErr)} " +
                "old_offset=$oldOffset new_offset=$newOffset reason=$lastAdjustReason"
        )
    }

    private fun checkMissedShiftSuspend(tunables: TunableSnapshot?) {
        if (totalShiftsSinceReset < 5) return
        val limit = tunables?.getFloat("autoshift.missed_shift_suspend_rate", 0.25f) ?: 0.25f
        val rate = missedShiftsSinceReset.toFloat() / totalShiftsSinceReset.toFloat()
        if (rate > limit) {
            auditState = AuditState.SUSPENDED
            lastAdjustReason = "Missed shift rate ${(rate * 100).toInt()}% > ${(limit * 100).toInt()}%"
        }
    }

    private fun medianOfPool(n: Int): Float {
        if (n <= 0) return 0f
        for (i in 1 until n) {
            val key = auditPool[i]
            var j = i - 1
            while (j >= 0 && auditPool[j] > key) {
                auditPool[j + 1] = auditPool[j]
                j--
            }
            auditPool[j + 1] = key
        }
        return auditPool[n / 2]
    }
}
