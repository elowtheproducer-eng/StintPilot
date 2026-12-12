package com.stintpilot.input

import android.os.Process
import com.stintpilot.assist.AssistLimitTable
import com.stintpilot.assist.AutoShifter
import com.stintpilot.assist.FuelSaveController
import com.stintpilot.assist.LatencyEstimator
import com.stintpilot.assist.PedalEngine
import com.stintpilot.assist.PedalShaping
import com.stintpilot.assist.ShiftLogSink
import com.stintpilot.assist.TrimCause
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.DriftTuning
import com.stintpilot.settings.SteeringStick
import com.stintpilot.strategy.ConditionSchedule
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.LapSummary
import com.stintpilot.strategy.MarkerStore
import com.stintpilot.strategy.ModeLevel
import com.stintpilot.strategy.RaceCheckpoint
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.StintListener
import com.stintpilot.strategy.StintSessionLog
import com.stintpilot.strategy.StintTracker
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.strategy.TargetModeController
import com.stintpilot.strategy.TunableSnapshot
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import com.stintpilot.telemetry.TelemetryReceiver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs
import kotlin.math.min

/**
 * Zero-allocation mode shaping cache with smooth level-change blending (Sections 7C, 10D.0, 10D.2, 10D.3).
 */
internal class PedalShapingCache {
    val active = PedalShaping()
    private val target = PedalShaping()
    private var initialized = false
    var refreshCount: Int = 0
        private set

    fun selectAndBlend(
        tuning: DriftTuning,
        mode: StrategyMode,
        level: ModeLevel,
        tunables: TunableSnapshot?,
        dtSec: Float
    ): PedalShaping {
        resolveTarget(tuning, mode, level, tunables)
        if (!initialized) {
            copyInto(target, active)
            initialized = true
            refreshCount++
            return active
        }
        val blendSec = (tunables?.getFloat("modes.level_blend_s", 1.0f) ?: 1.0f).coerceIn(0f, 3.0f)
        if (blendSec <= 0.01f) {
            copyInto(target, active)
        } else {
            val alpha = min(1f, dtSec / blendSec)
            active.brakePeakMult += (target.brakePeakMult - active.brakePeakMult) * alpha
            active.throttleRampPerSec += (target.throttleRampPerSec - active.throttleRampPerSec) * alpha
            active.throttlePeakMult += (target.throttlePeakMult - active.throttlePeakMult) * alpha
            active.exitShapingGain += (target.exitShapingGain - active.exitShapingGain) * alpha
            active.trimThresholdScale += (target.trimThresholdScale - active.trimThresholdScale) * alpha
            active.steerSmoothLevel = target.steerSmoothLevel
            active.tempAwareEnabled = target.tempAwareEnabled
            active.exitShapingEnabled = target.exitShapingEnabled
            active.brakeReleaseSmoothEnabled = target.brakeReleaseSmoothEnabled
            active.steeringSmoothEnabled = target.steeringSmoothEnabled
            active.tempOptMinC = target.tempOptMinC
            active.tempOptMaxC = target.tempOptMaxC
        }
        return active
    }

    /** Compatibility helper for unit tests that only pass tuning and mode. */
    fun select(tuning: DriftTuning, mode: StrategyMode): PedalShaping {
        resolveTarget(tuning, mode, ModeLevel.BASE, null)
        copyInto(target, active)
        initialized = true
        refreshCount++
        return active
    }

    private fun resolveTarget(
        tuning: DriftTuning,
        mode: StrategyMode,
        level: ModeLevel,
        tunables: TunableSnapshot?
    ) {
        target.tempAwareEnabled = tunables?.getBool("tyres.temp_aware_enabled", true) ?: true
        target.exitShapingEnabled = tunables?.getBool("tyres.exit_shaping_enabled", true) ?: true
        target.brakeReleaseSmoothEnabled = tunables?.getBool("tyres.brake_release_smooth", true) ?: true
        target.steeringSmoothEnabled = tunables?.getBool("tyres.steering_smooth_enabled", false) ?: false
        target.tempOptMinC = tunables?.getFloat("tyres.temp_opt_min_c", 85f) ?: 85f
        target.tempOptMaxC = tunables?.getFloat("tyres.temp_opt_max_c", 105f) ?: 105f

        val legacyFuelCap = tunables?.getBool("fuel.legacy_cap_debug", false) ?: false

        when (mode) {
            StrategyMode.PUSH -> {
                val lk = when (level) {
                    ModeLevel.MINUS -> "minus"
                    ModeLevel.PLUS, ModeLevel.PLUS2, ModeLevel.PLUS3 -> "plus"
                    else -> "base"
                }
                target.brakePeakMult = 1.00f
                target.throttleRampPerSec = 0f
                target.throttlePeakMult = 1.00f
                target.exitShapingGain = 0f
                target.steerSmoothLevel = 0
                target.trimThresholdScale = tunables?.getFloat("mode.push.$lk.trim_scale", 1.0f) ?: when (level) {
                    ModeLevel.MINUS -> 0.90f
                    ModeLevel.PLUS -> 1.10f
                    else -> 1.00f
                }
            }
            StrategyMode.TIRE_SAVE -> {
                applyTireSaveLevel(level, tuning, tunables)
            }
            StrategyMode.FUEL_SAVE -> {
                target.trimThresholdScale = 1.0f
                target.exitShapingGain = 0f
                target.steerSmoothLevel = 0
                if (legacyFuelCap) {
                    target.brakePeakMult = tuning.assist.fuelSaveBrakePeak
                    target.throttleRampPerSec = tuning.assist.fuelSaveThrottleRamp
                    target.throttlePeakMult = tuning.assist.fuelSaveThrottlePeak
                } else {
                    target.brakePeakMult = 1.00f
                    target.throttleRampPerSec = 0f
                    target.throttlePeakMult = 1.00f
                }
            }
            StrategyMode.BALANCED -> {
                // 10D.0: Tire Save and Fuel Save together, each one step lower
                val subLevel = level.step(-1)
                applyTireSaveLevel(subLevel, tuning, tunables)
            }
            StrategyMode.CRUISE -> {
                // 10D.0: Heavy lifting + Tire Save ++
                applyTireSaveLevel(ModeLevel.PLUS2, tuning, tunables)
            }
            StrategyMode.TARGET -> {
                // 10D.0: Auto-level across Fuel/Tire Save within Target window
                applyTireSaveLevel(level, tuning, tunables)
            }
        }
    }

    private fun applyTireSaveLevel(level: ModeLevel, tuning: DriftTuning, tunables: TunableSnapshot?) {
        val lk = when (level) {
            ModeLevel.MINUS -> "minus"
            ModeLevel.BASE -> "base"
            ModeLevel.PLUS -> "plus"
            ModeLevel.PLUS2 -> "plus2"
            ModeLevel.PLUS3 -> "plus3"
        }
        target.trimThresholdScale = 1.0f
        target.throttlePeakMult = tunables?.getFloat("mode.tire_save.$lk.throttle_peak", tuning.assist.tireSaveThrottlePeak)
            ?: tuning.assist.tireSaveThrottlePeak
        target.throttleRampPerSec = tunables?.getFloat("mode.tire_save.$lk.throttle_ramp", tuning.assist.tireSaveThrottleRamp)
            ?: tuning.assist.tireSaveThrottleRamp
        target.brakePeakMult = tunables?.getFloat("mode.tire_save.$lk.brake_peak", tuning.assist.tireSaveBrakePeak)
            ?: tuning.assist.tireSaveBrakePeak
        target.exitShapingGain = tunables?.getFloat("mode.tire_save.$lk.exit_gain", 1.0f) ?: 1.0f
        val smoothStr = tunables?.getString("mode.tire_save.$lk.steer_smooth", "OFF") ?: "OFF"
        target.steerSmoothLevel = when (smoothStr) {
            "MEDIUM" -> 2
            "LIGHT" -> 1
            else -> 0
        }
    }

    private fun copyInto(src: PedalShaping, dst: PedalShaping) {
        dst.brakePeakMult = src.brakePeakMult
        dst.throttleRampPerSec = src.throttleRampPerSec
        dst.throttlePeakMult = src.throttlePeakMult
        dst.exitShapingGain = src.exitShapingGain
        dst.trimThresholdScale = src.trimThresholdScale
        dst.steerSmoothLevel = src.steerSmoothLevel
        dst.tempAwareEnabled = src.tempAwareEnabled
        dst.exitShapingEnabled = src.exitShapingEnabled
        dst.brakeReleaseSmoothEnabled = src.brakeReleaseSmoothEnabled
        dst.steeringSmoothEnabled = src.steeringSmoothEnabled
        dst.tempOptMinC = src.tempOptMinC
        dst.tempOptMaxC = src.tempOptMaxC
    }
}

/**
 * Dedicated high-priority input thread (`drift-input`, THREAD_PRIORITY_URGENT_AUDIO).
 * Runs a fixed-rate 125/250 Hz tick decoupled from controller event rate.
 */
class DriftInputLoop(
    private val physicalPad: PhysicalPad,
    private val inputChannelProvider: () -> InputChannel? = { null },
    private val telemetryReceiver: TelemetryReceiver? = null,
    val stintHub: StintHub = StintHub(),
    @Volatile var stintLog: StintSessionLog? = null,
    private val profileStore: GameProfileStore? = null,
    private val onProfileStoreUpdated: (() -> Unit)? = null,
    private val tunablesSnapshotProvider: (() -> TunableSnapshot?)? = null,
    private val bindTableProvider: ((Int) -> BindTable)? = null,
    private val markerStore: MarkerStore? = null,
    private val conditionSchedule: ConditionSchedule? = null,
    private val onShortcutToggleAutoShift: (() -> Unit)? = null,
    private val onShortcutShiftNudge: ((Int) -> Unit)? = null,
    private val onCheckpointReady: ((RaceCheckpoint) -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    private val mergedState = GamepadState()
    private val sentState = GamepadState()
    private val sendLimiter = InputSendLimiter()
    private val shapingCache = PedalShapingCache()
    private val defaultLimitsTable = AssistLimitTable()
    private val trimCounts = IntArray(TrimCause.COUNT)
    private var lastTelemetryGame = GameKind.UNKNOWN

    val pedalEngine = PedalEngine()
    val latencyEstimator = LatencyEstimator()
    val fuelSaveController = FuelSaveController()
    val autoShifter = AutoShifter()
    private val targetModeController = TargetModeController()

    private val shiftLogSink = object : ShiftLogSink {
        override fun onShiftEvent(line: String) {
            stintLog?.event(line)
        }
    }

    val stintTracker = StintTracker(
        profileResolver = { kind -> profileStore?.effectiveProfile(kind) ?: GameProfiles.forKind(kind) }
    ).also { tr ->
        tr.listener = object : StintListener {
            override fun onLap(summary: LapSummary) {
                val excluded = markerStore?.isLapExcluded(summary.lap) == true
                val effectiveSummary = if (excluded && !summary.markerExcluded) {
                    summary.copy(markerExcluded = true, fuelClean = false, tireClean = false)
                } else summary

                stintLog?.event(
                    "lap_done lap=${effectiveSummary.lap} time_s=${effectiveSummary.lapTimeS} " +
                        "dist_m=${effectiveSummary.distanceM} fuel_used_pct=${effectiveSummary.fuelUsedPct} " +
                        "wear_worst_pct=${effectiveSummary.wearEndWorstPct} wear_delta_pct=${effectiveSummary.wearDeltaPct} " +
                        "fuel_clean=${effectiveSummary.fuelClean} tire_clean=${effectiveSummary.tireClean} " +
                        "counted=${effectiveSummary.counted} special=${effectiveSummary.specialLap} " +
                        "marker_excluded=${effectiveSummary.markerExcluded} fc_lap_s=${effectiveSummary.fuelCorrectedLapS}"
                )

                val tun = tunablesSnapshotProvider?.invoke()
                if (profileStore != null) {
                    profileStore.learner.minPushSamples = tun?.getInt("tyres.min_push_samples", 2) ?: 2
                    profileStore.learner.windowSize = tun?.getInt("tyres.learner_window_laps", 8) ?: 8
                    if (profileStore.learner.recordLap(tr.profile.id, stintHub.mode, effectiveSummary, stintHub.modeLevel)) {
                        stintLog?.event(
                            "learned_mult game=${tr.profile.id} mode=${stintHub.mode.name} level=${stintHub.modeLevel.name} " +
                                "fuel_mult=${profileStore.learner.fuelMultOrNaN(tr.profile.id, stintHub.mode, stintHub.modeLevel)} " +
                                "wear_mult=${profileStore.learner.wearMultOrNaN(tr.profile.id, stintHub.mode, stintHub.modeLevel)}"
                        )
                        onProfileStoreUpdated?.invoke()
                    }
                }

                // Target mode auto-level (10D.0)
                if (stintHub.mode == StrategyMode.TARGET && effectiveSummary.counted &&
                    !effectiveSummary.specialLap && !effectiveSummary.markerExcluded
                ) {
                    val minLvl = runCatching {
                        ModeLevel.valueOf(tun?.getString("modes.target_min_level", "MINUS") ?: "MINUS")
                    }.getOrDefault(ModeLevel.MINUS)
                    val maxLvl = runCatching {
                        ModeLevel.valueOf(tun?.getString("modes.target_max_level", "PLUS2") ?: "PLUS2")
                    }.getOrDefault(ModeLevel.PLUS2)
                    val avgLaps = tun?.getInt("modes.target_avg_laps", 2) ?: 2
                    val fc = stintHub.forecast
                    val reqBurn = if (fc.lapsRemainingFinish.isFinite() && fc.lapsRemainingFinish > 0.2f) {
                        (fc.fuelPct - 3f).coerceAtLeast(0f) / (fc.lapsRemainingFinish + 0.3f)
                    } else Float.NaN
                    val nextLvl = targetModeController.onCleanLap(
                        lapNumber = effectiveSummary.lap,
                        fuelUsedPct = effectiveSummary.fuelUsedPct,
                        wearDeltaPct = effectiveSummary.wearDeltaPct,
                        avgWindow = avgLaps,
                        currentLevel = stintHub.modeLevel,
                        minLevel = minLvl,
                        maxLevel = maxLvl,
                        frozen = stintHub.targetModeFrozen,
                        requiredFuelBurnPct = reqBurn,
                        requiredWearPerLapPct = fc.requiredWearPerLapPct
                    )
                    if (nextLvl != stintHub.modeLevel) {
                        stintHub.setModeAndLevel(StrategyMode.TARGET, nextLvl, "target_mode")
                    }
                }

                // Condition schedule (10C)
                val sched = conditionSchedule
                if (sched != null && (tun?.getBool("markers.condition_schedule_enabled", false) == true || sched.enabled)) {
                    sched.conditionForLap(effectiveSummary.lap + 1)?.let { cond ->
                        stintHub.assistOffForLap = !cond.assistEnabled
                        stintHub.setModeAndLevel(cond.mode, cond.level, "condition_schedule")
                    }
                }

                // Per-lap RaceCheckpoint (2.5 rule 8, 10H)
                if (tun?.getBool("log.checkpoint_enabled", true) != false) {
                    val log = stintLog
                    if (log != null && log.runId.isNotEmpty()) {
                        val cp = tr.buildCheckpoint(
                            runId = log.runId,
                            partNumber = log.csvPartNumber,
                            mode = stintHub.mode,
                            modeLevel = stintHub.modeLevel,
                            shiftSessionOffsetRpm = autoShifter.sessionOffsetRpm
                        )
                        onCheckpointReady?.invoke(cp)
                    }
                }
            }

            override fun onEvent(text: String) {
                stintLog?.event(text)
            }
        }
    }

    private var lastStintSeq = -1L
    private var lastLatencySeq = -1L
    private var lastAutoGameKind = GameKind.UNKNOWN
    private var lastStintMode: Any? = null
    private var lastStintModeLevel: Any? = null
    private var lastStintTuning: Any? = null
    private var stintGuardText = ""
    private var lastPausedLate = false
    private var lateStartNs = 0L
    private var f1ParseLoggedMask = 0
    private var prevShortcutMask = 0
    private var prevShortcutExtraKey = 0

    fun start() {
        if (!running.compareAndSet(false, true)) return
        sendLimiter.reset()
        sentState.clear()
        pedalEngine.reset()
        latencyEstimator.reset()
        fuelSaveController.reset()
        autoShifter.reset()
        targetModeController.reset()
        trimCounts.fill(0)
        lastTelemetryGame = GameKind.UNKNOWN
        lastStintSeq = -1L
        lastLatencySeq = -1L
        lastPausedLate = false
        lateStartNs = 0L
        f1ParseLoggedMask = 0
        prevShortcutMask = 0
        prevShortcutExtraKey = 0
        val t = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runLoop()
        }, "drift-input")
        thread = t
        t.start()
    }

    fun stop() {
        stintTracker.finishFinalLapIfPending()
        running.set(false)
        thread?.let { LockSupport.unpark(it) }
        thread?.join(250L)
        thread = null
    }

    private fun runLoop() {
        var lastTickNs = System.nanoTime()
        var nextWakeNs = lastTickNs
        var healthWindowStartNs = lastTickNs
        var healthTicks = 0
        var healthSends = 0
        var healthMaxGapNs = 0L

        while (running.get()) {
            val tunSnap = tunablesSnapshotProvider?.invoke()
            val rateStr = tunSnap?.getString("link.input_rate_hz", "") ?: ""
            val rateHz = when {
                rateStr == "125" -> 125
                rateStr == "250" -> 250
                DriftSettings.inputRateHz == 125 -> 125
                else -> 250
            }
            val periodNs = 1_000_000_000L / rateHz

            nextWakeNs += periodNs
            val sleepNs = nextWakeNs - System.nanoTime()
            if (sleepNs > 0L) LockSupport.parkNanos(sleepNs)
            else nextWakeNs = System.nanoTime()
            if (!running.get()) break

            val nowNs = System.nanoTime()
            val rawGapNs = nowNs - lastTickNs
            if (rawGapNs > healthMaxGapNs) healthMaxGapNs = rawGapNs
            val dtSec = (rawGapNs.coerceAtLeast(100_000L)) / 1_000_000_000f
            lastTickNs = nowNs
            healthTicks++

            val tuning = DriftSettings.tuning
            val inLx = StickInverter.apply(physicalPad.lx, tuning.invertLeftX)
            val inLy = StickInverter.apply(physicalPad.ly, tuning.invertLeftY)
            val inRx = StickInverter.apply(physicalPad.rx, tuning.invertRightX)
            val inRy = StickInverter.apply(physicalPad.ry, tuning.invertRightY)
            val rawSteerX = when (tuning.steeringStick) {
                SteeringStick.LEFT_X -> inLx
                SteeringStick.RIGHT_X -> inRx
            }
            val latestTelemetry = telemetryReceiver?.latest
            val activeMode = stintHub.mode
            val activeLevel = stintHub.modeLevel
            val activeGame = latestTelemetry?.game?.takeIf { it != GameKind.UNKNOWN } ?: stintHub.activeGameKind
            val binds = bindTableProvider?.invoke(activeGame) ?: BindTable.EMPTY

            // =========================================================================
            // 1. CRITICAL INPUT PATH: PedalEngine + FuelSave + AutoShifter -> Xbox.
            //    Zero allocations, zero locks, zero I/O.
            // =========================================================================
            val spAllowed = SessionGuard.assistsAllowed(stintHub.singlePlayerConfirmed, stintHub.gameNetFlag)
            val pedalTelemetryFresh = latestTelemetry != null && latestTelemetry.raceOn != 0 &&
                latestTelemetry.rxNs != 0L && (nowNs - latestTelemetry.rxNs) < 250_000_000L
            val assistCfg = tuning.assist
            val modeShaping = shapingCache.selectAndBlend(tuning, activeMode, activeLevel, tunSnap, dtSec)
            val calBrake = (physicalPad.lt / assistCfg.brakeInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val calThrottle = (physicalPad.rt / assistCfg.throttleInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val safetyMaster = tunSnap?.getBool("safety.pedal_assist_enabled", assistCfg.pedalAssistEnabled)
                ?: assistCfg.pedalAssistEnabled
            val assistEnabled = spAllowed && safetyMaster && !stintHub.assistOffForLap

            if (latestTelemetry != null && latestTelemetry.game != GameKind.UNKNOWN &&
                latestTelemetry.game != lastTelemetryGame
            ) {
                if (lastTelemetryGame != GameKind.UNKNOWN) {
                    pedalEngine.reset()
                    latencyEstimator.reset()
                    fuelSaveController.reset()
                    autoShifter.reset()
                    trimCounts.fill(0)
                }
                lastTelemetryGame = latestTelemetry.game
            }

            val strength = tunSnap?.getFloat("safety.strength", assistCfg.pedalStrength) ?: assistCfg.pedalStrength
            pedalEngine.tick(
                rawBrake = calBrake,
                rawThrottle = calThrottle,
                rawSteer = rawSteerX,
                dtSec = dtSec,
                t = latestTelemetry,
                telemetryFresh = pedalTelemetryFresh,
                enabled = assistEnabled,
                strength = strength,
                shaping = modeShaping,
                brakeScale = assistCfg.brakeAssistScale,
                throttleScale = assistCfg.throttleAssistScale,
                category = assistCfg.carCategory,
                dataAgeOk = latencyEstimator.dataAgeOk,
                latencyMs = latencyEstimator.latencyMs,
                queueGrowthMs = latencyEstimator.queueGrowthMs,
                limitsTable = profileStore?.assistLimits ?: defaultLimitsTable
            )
            stintHub.activeCarCategory = com.stintpilot.assist.CarCategory.resolve(
                assistCfg.carCategory,
                latestTelemetry?.game ?: stintHub.activeGameKind
            )
            val outSteerX = pedalEngine.steerOut

            val liftThrottleScale = if (spAllowed && !stintHub.assistOffForLap) {
                fuelSaveController.tick(
                    rawThrottle = calThrottle,
                    rawBrake = calBrake,
                    rawSteer = rawSteerX,
                    dtSec = dtSec,
                    t = latestTelemetry,
                    mode = activeMode,
                    isWet = stintHub.forecast.isWetCompound,
                    tunables = tunSnap
                )
            } else 1f

            val outBrake = (pedalEngine.brakeOut / assistCfg.brakeOutputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val outThrottle = ((pedalEngine.throttleOut * liftThrottleScale) / assistCfg.throttleOutputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)

            val padMask = physicalPad.buttonMask
            val padExtra = physicalPad.lastExtraKeyCode
            mergedState.buttons = padMask
            mergedState.lt = outBrake
            mergedState.rt = outThrottle
            mergedState.lx = if (tuning.steeringStick == SteeringStick.LEFT_X) outSteerX else inLx
            mergedState.ly = inLy
            mergedState.rx = if (tuning.steeringStick == SteeringStick.RIGHT_X) outSteerX else inRx
            mergedState.ry = inRy

            val manualUp = binds.manualShiftUp.matches(padMask, padExtra)
            val manualDown = binds.manualShiftDown.matches(padMask, padExtra)
            val carId = stintTracker.profile.id + "_" + (latestTelemetry?.carOrdinal ?: 0)
            stintHub.activeCarId = carId

            // Compute distance to next braking zone ahead for 11B.7
            var nextBrakeAheadM = -1f
            if (latestTelemetry != null && fuelSaveController.zoneCount > 0) {
                val dNow = latestTelemetry.lapDistanceM
                var best = Float.MAX_VALUE
                for (zi in 0 until fuelSaveController.zoneCount) {
                    val zd = fuelSaveController.zones[zi].brakeDistM - dNow
                    if (zd in 0f..best) best = zd
                }
                if (best < Float.MAX_VALUE) nextBrakeAheadM = best
            }

            if (stintHub.autoShiftTestShiftRequested) {
                stintHub.autoShiftTestShiftRequested = false
                autoShifter.triggerTestShift(latestTelemetry, nowNs / 1_000_000L, shiftLogSink)
            }
            if (stintHub.autoShiftCalibrateRequested) {
                stintHub.autoShiftCalibrateRequested = false
                autoShifter.startCalibration()
            }

            autoShifter.tick(
                nowNs = nowNs,
                t = latestTelemetry,
                telemetryFresh = pedalTelemetryFresh,
                dataAgeOk = latencyEstimator.dataAgeOk,
                latencyMs = latencyEstimator.latencyMs,
                spAllowed = spAllowed,
                carId = carId,
                mode = activeMode,
                pedalEngine = pedalEngine,
                binds = binds,
                manualUpPressed = manualUp,
                manualDownPressed = manualDown,
                brakingZoneDistAheadM = nextBrakeAheadM,
                totalLaps = stintHub.forecast.totalLaps,
                markerExcluded = markerStore?.isLapExcluded(stintHub.forecast.lap) == true,
                tunables = tunSnap,
                outState = mergedState,
                log = shiftLogSink
            )

            var sentToXbox = 0
            val ch = inputChannelProvider()
            if (ch != null) {
                val hasEdge = ch.gate.pendingCount() > 0
                if (sendLimiter.shouldSendNow(mergedState, nowNs, rateHz, hasEdge)) {
                    if (ch.submitAndPump(mergedState, nowNs, sentState)) {
                        sendLimiter.markSent(sentState, nowNs)
                        sentToXbox = 1
                        healthSends++
                    }
                }
            }

            // =========================================================================
            // 2. POST-SEND WORK: shortcuts, latency, fuel map, strategy, UI, logs.
            // =========================================================================
            processShortcutButtons(padMask, padExtra, binds, tunSnap)

            latencyEstimator.recordSent(nowNs, outBrake, outThrottle)
            if (latestTelemetry != null && latestTelemetry.seq != lastLatencySeq) {
                lastLatencySeq = latestTelemetry.seq
                latencyEstimator.onPacket(
                    arrivalNs = latestTelemetry.rxNs,
                    gameTimeMs = latestTelemetry.timestampMs,
                    gameBrakeNorm = (latestTelemetry.brake / 255f).coerceIn(0f, 1f),
                    gameAccelNorm = (latestTelemetry.accel / 255f).coerceIn(0f, 1f),
                    raceOn = latestTelemetry.raceOn
                )
            } else {
                latencyEstimator.updateDataAge(nowNs)
            }

            val pausedLate = !latencyEstimator.dataAgeOk
            if (pausedLate) {
                if (lateStartNs == 0L) lateStartNs = nowNs
                stintHub.lateDataDurationMs = (nowNs - lateStartNs) / 1_000_000L
            } else {
                lateStartNs = 0L
                stintHub.lateDataDurationMs = 0L
            }
            stintHub.latencyMs = latencyEstimator.latencyMs
            stintHub.queueGrowthMs = latencyEstimator.queueGrowthMs
            stintHub.assistsPausedLate = pausedLate
            stintHub.lastTrimCause = pedalEngine.lastTrimCause
            stintHub.lastTrimValue = pedalEngine.lastTrimValue
            stintHub.lastTrimLimit = pedalEngine.lastTrimLimit
            if (pedalEngine.brakeTrimCause in 1 until TrimCause.COUNT) trimCounts[pedalEngine.brakeTrimCause]++
            if (pedalEngine.throttleTrimCause in 1 until TrimCause.COUNT) trimCounts[pedalEngine.throttleTrimCause]++

            // Publish Auto-shift & Fuel Save live status
            stintHub.autoShiftEnabled = tunSnap?.getBool("autoshift.enabled", false) ?: false
            stintHub.autoShiftGear = latestTelemetry?.gear ?: 0
            stintHub.autoShiftRpm = latestTelemetry?.rpm?.toInt() ?: 0
            stintHub.autoShiftMaxRpm = latestTelemetry?.rpmMax?.toInt() ?: 0
            stintHub.autoShiftCrossoverRpm = autoShifter.lastCrossoverRpm
            stintHub.autoShiftOffsetRpm = (tunSnap?.getInt("autoshift.rpm_offset", 0) ?: 0) + autoShifter.sessionOffsetRpm
            stintHub.autoShiftDelayMedianMs = autoShifter.lastDelayMedianMs
            stintHub.autoShiftAuditState = autoShifter.auditState.label
            stintHub.autoShiftAuditPoolCount = autoShifter.auditPoolCount
            stintHub.autoShiftAuditPoolTarget = autoShifter.auditPoolTarget
            stintHub.autoShiftLastAdjustReason = autoShifter.lastAdjustReason
            stintHub.autoShiftSuspendedReason = autoShifter.suspendedReason
            stintHub.autoShiftLastDecision = autoShifter.lastDecisionText
            stintHub.autoShiftMacroTimelineText = autoShifter.macroTimelineSummary

            stintHub.fuelSaveStatusText = fuelSaveController.statusText
            stintHub.fuelSaveDeficitPct = fuelSaveController.deficitPctPerLap
            stintHub.fuelSaveAchievablePct = fuelSaveController.achievableSavingPctPerLap
            stintHub.fuelSaveActiveLift = fuelSaveController.liftActiveNow

            var stintPacket: ForzaTelemetry? = null
            if (stintHub.profileReloadRequested) {
                stintHub.profileReloadRequested = false
                stintTracker.refreshProfile()
                stintLog?.event("profile reloaded game=${stintTracker.profile.id}")
            }
            if (stintHub.resetRequested) {
                stintHub.resetRequested = false
                stintTracker.reset()
                pedalEngine.reset()
                latencyEstimator.reset()
                fuelSaveController.reset()
                autoShifter.reset()
                targetModeController.reset()
                lastStintSeq = -1L
                lastLatencySeq = -1L
                stintLog?.event("manual stint reset")
            }
            if (latestTelemetry != null && latestTelemetry.seq != lastStintSeq) {
                lastStintSeq = latestTelemetry.seq
                val gKind = latestTelemetry.game
                if (gKind != GameKind.UNKNOWN) {
                    stintHub.activeGameKind = gKind
                    if (gKind != lastAutoGameKind) {
                        lastAutoGameKind = gKind
                        val switched = DriftSettings.autoSelectForGame(gKind)
                        if (switched != null) {
                            stintLog?.event("profile auto_switched game=${DriftSettings.gameKindLabel(gKind)} preset=${switched.name}")
                        }
                    }
                    stintHub.activePresetName = DriftSettings.activePreset().name
                }
                stintTracker.recordUndersteerSample(pedalEngine.understeerDetected)
                stintTracker.update(latestTelemetry, tunSnap)
                markerStore?.onTelemetry(latestTelemetry, System.currentTimeMillis(), stintTracker.currentDisplayLap)
                fuelSaveController.onTelemetry(
                    t = latestTelemetry,
                    mode = activeMode,
                    level = activeLevel,
                    fuelPct = stintHub.forecast.fuelPct,
                    recentBurnPctPerLap = stintHub.forecast.fuelBurnPctPerLap,
                    lapsRemainingFinish = stintHub.forecast.lapsRemainingFinish,
                    referenceLapS = latestTelemetry.lastLapS,
                    isWet = stintHub.forecast.isWetCompound,
                    tunables = tunSnap
                )
                stintPacket = latestTelemetry
            }

            stintHub.liveRawLt = physicalPad.lt
            stintHub.liveRawRt = physicalPad.rt
            stintHub.liveOutLt = outBrake
            stintHub.liveOutRt = outThrottle
            if (latestTelemetry != null) {
                stintHub.liveGameLt = (latestTelemetry.brake / 255f).coerceIn(0f, 1f)
                stintHub.liveGameRt = (latestTelemetry.accel / 255f).coerceIn(0f, 1f)
                stintHub.liveDetectorSummary =
                    "lock=${if (pedalEngine.confirmedLock) 1 else 0} ws=${if (pedalEngine.wheelspinTrimActive) 1 else 0} " +
                        "spin=${if (pedalEngine.spinDetected) 1 else 0} us=${if (pedalEngine.understeerDetected) 1 else 0} " +
                        "tb=${if (pedalEngine.trailBraking) 1 else 0} lift=${if (fuelSaveController.liftActiveNow) 1 else 0}"
            }
            stintHub.publishIfDue(stintTracker, nowNs, profileStore, tunSnap)

            val log = stintLog
            if (log != null) {
                if (pausedLate != lastPausedLate) {
                    lastPausedLate = pausedLate
                    log.event("latency_state paused=${if (pausedLate) 1 else 0} latency_ms=${latencyEstimator.latencyMs} growth_ms=${latencyEstimator.queueGrowthMs}")
                }
                if (latestTelemetry != null && latestTelemetry.f1ParseIssueMask != 0) {
                    val newIssues = latestTelemetry.f1ParseIssueMask and f1ParseLoggedMask.inv()
                    if (newIssues != 0) {
                        f1ParseLoggedMask = f1ParseLoggedMask or newIssues
                        log.event("f1_parse_check issue_mask=$newIssues len=${latestTelemetry.packetLength}")
                    }
                }
                if (activeMode !== lastStintMode || activeLevel !== lastStintModeLevel) {
                    lastStintMode = activeMode
                    lastStintModeLevel = activeLevel
                    log.event("mode=${activeMode.name} level=${activeLevel.name} source=${stintHub.modeChangeSource}")
                }
                if (tuning !== lastStintTuning) {
                    lastStintTuning = tuning
                    log.event("settings ${tuning.toJson()}")
                }
                val g = stintHub.guardText()
                if (g != stintGuardText) {
                    stintGuardText = g
                    log.event("session_guard $g")
                }
                if (nowNs - healthWindowStartNs >= 1_000_000_000L) {
                    log.event("input_health ticks=$healthTicks sends=$healthSends max_gap_ms=${healthMaxGapNs / 1_000_000L}")
                    val trimSummary = buildString(160) {
                        append("trim_summary")
                        for (c in 1 until TrimCause.COUNT) {
                            append(' ').append(TrimCause.codeName(c)).append('=').append(trimCounts[c])
                        }
                    }
                    log.event(trimSummary)
                    trimCounts.fill(0)
                    val rx = telemetryReceiver
                    if (rx != null) {
                        val bcastLabel = when (rx.lastSenderBroadcast) {
                            true -> "yes"
                            false -> "no"
                            null -> "unknown"
                        }
                        log.event(
                            "rx_health pps=${rx.packetsPerSec} max_drain=${rx.maxDrain} " +
                                "sender=${rx.lastExternalSender.ifEmpty { "none" }} " +
                                "broadcast=$bcastLabel video_kbps=${stintHub.videoKbps.coerceAtLeast(0)}"
                        )
                    }
                    healthWindowStartNs = nowNs
                    healthTicks = 0
                    healthSends = 0
                    healthMaxGapNs = 0L
                }
            }

            if (log != null && stintPacket != null) {
                log.logPacket(
                    wallMs = System.currentTimeMillis(),
                    monoMs = nowNs / 1_000_000L,
                    seq = stintPacket.seq,
                    t = stintPacket,
                    padLx = inLx,
                    padLt = physicalPad.lt,
                    padRt = physicalPad.rt,
                    buttons = mergedState.buttons,
                    fc = stintHub.forecast,
                    sentToXbox = sentToXbox,
                    outLx = mergedState.lx,
                    outLt = outBrake,
                    outRt = outThrottle,
                    outButtons = if (sentToXbox == 1) sentState.buttons else mergedState.buttons,
                    brakeTrimmed = if (pedalEngine.brakeTrimmed) 1 else 0,
                    throttleTrimmed = if (pedalEngine.throttleTrimmed) 1 else 0,
                    spinDetected = if (pedalEngine.spinDetected) 1 else 0,
                    understeerDetected = if (pedalEngine.understeerDetected) 1 else 0,
                    trailBraking = if (pedalEngine.trailBraking) 1 else 0,
                    steerAssistOn = if (modeShaping.steeringSmoothEnabled && modeShaping.steerSmoothLevel > 0) 1 else 0,
                    latencyMs = latencyEstimator.latencyMs,
                    queueGrowthMs = latencyEstimator.queueGrowthMs,
                    dataAgeOk = if (latencyEstimator.dataAgeOk) 1 else 0,
                    assistEnabled = if (assistEnabled) 1 else 0,
                    brakeCap = pedalEngine.currentBrakeCap,
                    brakeTrimCause = pedalEngine.brakeTrimCause,
                    throttleTrimCause = pedalEngine.throttleTrimCause
                )
            }
        }
    }

    private fun processShortcutButtons(
        padMask: Int,
        padExtra: Int,
        binds: BindTable,
        tunSnap: TunableSnapshot?
    ) {
        val newMask = padMask and prevShortcutMask.inv()
        val newExtra = if (padExtra != 0 && padExtra != prevShortcutExtraKey) padExtra else 0
        prevShortcutMask = padMask
        prevShortcutExtraKey = padExtra
        if (newMask == 0 && newExtra == 0) return

        for ((action, bind) in binds.shortcuts) {
            if (!bind.matches(newMask, newExtra)) continue
            when (action) {
                HudShortcutAction.AUTO_SHIFT_TOGGLE -> onShortcutToggleAutoShift?.invoke()
                HudShortcutAction.MODE_NEXT -> {
                    val modes = StrategyMode.primaryModes
                    val idx = (modes.indexOf(stintHub.mode) + 1) % modes.size
                    stintHub.selectMode(modes[idx], "shortcut")
                }
                HudShortcutAction.MODE_PREV -> {
                    val modes = StrategyMode.primaryModes
                    val idx = (modes.indexOf(stintHub.mode) - 1 + modes.size) % modes.size
                    stintHub.selectMode(modes[idx], "shortcut")
                }
                HudShortcutAction.LEVEL_UP -> stintHub.stepLevel(stintHub.mode, +1, "shortcut")
                HudShortcutAction.LEVEL_DOWN -> stintHub.stepLevel(stintHub.mode, -1, "shortcut")
                HudShortcutAction.SHIFT_EARLIER -> {
                    val step = tunSnap?.getInt("autoshift.nudge_step_rpm", 100) ?: 100
                    onShortcutShiftNudge?.invoke(-step)
                }
                HudShortcutAction.SHIFT_LATER -> {
                    val step = tunSnap?.getInt("autoshift.nudge_step_rpm", 100) ?: 100
                    onShortcutShiftNudge?.invoke(+step)
                }
            }
        }
    }
}
