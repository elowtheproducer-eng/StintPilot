package com.stintpilot.input

import android.os.Process
import com.stintpilot.assist.AssistController
import com.stintpilot.assist.AssistLimitTable
import com.stintpilot.assist.TrimCause
import com.stintpilot.assist.LatencyEstimator
import com.stintpilot.assist.PedalEngine
import com.stintpilot.assist.PedalShaping
import com.stintpilot.assist.StickShaper
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.DriftTuning
import com.stintpilot.settings.SteeringStick
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.LapSummary
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.StintListener
import com.stintpilot.strategy.StintSessionLog
import com.stintpilot.strategy.StintTracker
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.TelemetryReceiver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs
import kotlin.math.sign

/** Preallocated mode shaping cache (Section 7C): refreshes only when [DriftTuning] instance changes. */
internal class PedalShapingCache {
    val push = PedalShaping()
    val tireSave = PedalShaping()
    val fuelSave = PedalShaping()
    private var lastTuning: DriftTuning? = null
    var refreshCount: Int = 0
        private set

    fun select(tuning: DriftTuning, mode: StrategyMode): PedalShaping {
        if (tuning !== lastTuning) {
            lastTuning = tuning
            val a = tuning.assist
            push.brakePeakMult = a.pushBrakePeak
            push.throttleRampPerSec = 0f
            push.throttlePeakMult = a.pushThrottlePeak

            tireSave.brakePeakMult = a.tireSaveBrakePeak
            tireSave.throttleRampPerSec = a.tireSaveThrottleRamp
            tireSave.throttlePeakMult = a.tireSaveThrottlePeak

            fuelSave.brakePeakMult = a.fuelSaveBrakePeak
            fuelSave.throttleRampPerSec = a.fuelSaveThrottleRamp
            fuelSave.throttlePeakMult = a.fuelSaveThrottlePeak
            refreshCount++
        }
        return when (mode) {
            StrategyMode.PUSH -> push
            StrategyMode.TIRE_SAVE -> tireSave
            StrategyMode.FUEL_SAVE -> fuelSave
        }
    }
}

/**
 * Dedicated high-priority input thread (`drift-input`, THREAD_PRIORITY_URGENT_AUDIO).
 * Runs a fixed-rate 125/250 Hz tick decoupled from controller event rate.
 *
 * Critical-path ordering: reading physical inputs, computing [PedalEngine], and pumping the
 * 38-byte gamepad packet via [InputChannel] ALWAYS run first with zero allocations, zero locks,
 * and zero I/O. Everything new (latency estimation, strategy updates, UI snapshots, health &
 * session logging) runs strictly after send.
 */
class DriftInputLoop(
    private val physicalPad: PhysicalPad,
    private val inputChannelProvider: () -> InputChannel? = { null },
    private val telemetryReceiver: TelemetryReceiver? = null,
    val stintHub: StintHub = StintHub(),
    @Volatile var stintLog: StintSessionLog? = null,
    private val profileStore: GameProfileStore? = null,
    private val onProfileStoreUpdated: (() -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    private val mergedState = GamepadState()
    private val sentState = GamepadState()
    private val sendLimiter = InputSendLimiter()
    private val shapingCache = PedalShapingCache()
    private val defaultLimitsTable = AssistLimitTable()
    private val trimCounts = IntArray(TrimCause.COUNT)
    private var lastTelemetryGame = com.stintpilot.telemetry.GameKind.UNKNOWN

    val pedalEngine = PedalEngine()
    val latencyEstimator = LatencyEstimator()
    val assistController = AssistController()
    private val stickShaper = StickShaper()
    private var wasSteerAssistOn = false

    val stintTracker = StintTracker(
        profileResolver = { kind -> profileStore?.effectiveProfile(kind) ?: GameProfiles.forKind(kind) }
    ).also { tr ->
        tr.listener = object : StintListener {
            override fun onLap(summary: LapSummary) {
                stintLog?.event(
                    "lap_done lap=${summary.lap} time_s=${summary.lapTimeS} dist_m=${summary.distanceM} " +
                        "fuel_used_pct=${summary.fuelUsedPct} wear_worst_pct=${summary.wearEndWorstPct} " +
                        "wear_delta_pct=${summary.wearDeltaPct} fuel_clean=${summary.fuelClean} " +
                        "tire_clean=${summary.tireClean} counted=${summary.counted}"
                )
                if (profileStore != null && profileStore.learner.recordLap(tr.profile.id, stintHub.mode, summary)) {
                    stintLog?.event(
                        "learned_mult game=${tr.profile.id} mode=${stintHub.mode.name} " +
                            "fuel_mult=${profileStore.learner.fuelMult(tr.profile.id, stintHub.mode)} " +
                            "wear_mult=${profileStore.learner.wearMult(tr.profile.id, stintHub.mode)}"
                    )
                    onProfileStoreUpdated?.invoke()
                }
            }
            override fun onEvent(text: String) { stintLog?.event(text) }
        }
    }

    private var lastStintSeq = -1L
    private var lastLatencySeq = -1L
    private var lastAutoGameKind = com.stintpilot.telemetry.GameKind.UNKNOWN
    private var lastStintMode: Any? = null
    private var lastStintTuning: Any? = null
    private var stintGuardText = ""
    private var lastPausedLate = false
    private var lateStartNs = 0L
    private var f1ParseLoggedMask = 0

    fun start() {
        if (!running.compareAndSet(false, true)) return
        sendLimiter.reset()
        sentState.clear()
        pedalEngine.reset()
        latencyEstimator.reset()
        assistController.reset()
        stickShaper.reset()
        trimCounts.fill(0)
        lastTelemetryGame = com.stintpilot.telemetry.GameKind.UNKNOWN
        wasSteerAssistOn = false
        lastStintSeq = -1L
        lastLatencySeq = -1L
        lastPausedLate = false
        lateStartNs = 0L
        f1ParseLoggedMask = 0
        val t = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runLoop()
        }, "drift-input")
        thread = t
        t.start()
    }

    fun stop() {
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
            val rateHz = if (DriftSettings.inputRateHz == 125) 125 else 250
            val periodNs = 1_000_000_000L / rateHz

            nextWakeNs += periodNs
            val sleepNs = nextWakeNs - System.nanoTime()
            if (sleepNs > 0L) {
                LockSupport.parkNanos(sleepNs)
            } else {
                nextWakeNs = System.nanoTime()
            }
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

            // =========================================================================
            // 1. CRITICAL INPUT PATH: passthrough sticks/buttons + PedalEngine -> Xbox.
            //    Zero allocations, zero locks, zero I/O.
            // =========================================================================
            val spAllowed = SessionGuard.assistsAllowed(stintHub.singlePlayerConfirmed, stintHub.gameNetFlag)
            val pedalTelemetryFresh = latestTelemetry != null && latestTelemetry.raceOn != 0 &&
                latestTelemetry.rxNs != 0L && (nowNs - latestTelemetry.rxNs) < 250_000_000L
            val assistCfg = tuning.assist
            val modeShaping = shapingCache.select(tuning, activeMode)
            val calBrake = (physicalPad.lt / assistCfg.brakeInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val calThrottle = (physicalPad.rt / assistCfg.throttleInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val assistEnabled = spAllowed && assistCfg.pedalAssistEnabled
            if (latestTelemetry != null && latestTelemetry.game != com.stintpilot.telemetry.GameKind.UNKNOWN &&
                latestTelemetry.game != lastTelemetryGame
            ) {
                if (lastTelemetryGame != com.stintpilot.telemetry.GameKind.UNKNOWN) {
                    pedalEngine.reset()
                    latencyEstimator.reset()
                    assistController.reset()
                    stickShaper.reset()
                    trimCounts.fill(0)
                }
                lastTelemetryGame = latestTelemetry.game
            }

            pedalEngine.tick(
                rawBrake = calBrake,
                rawThrottle = calThrottle,
                rawSteer = rawSteerX,
                dtSec = dtSec,
                t = latestTelemetry,
                telemetryFresh = pedalTelemetryFresh,
                enabled = assistEnabled,
                strength = assistCfg.pedalStrength,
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
            val steerAssistOn = spAllowed && assistCfg.steeringAssistEnabled && latencyEstimator.dataAgeOk
            val outSteerX = if (steerAssistOn) {
                val absSteer = abs(rawSteerX)
                val dzStick = if (absSteer <= tuning.stickDeadzone) 0f else {
                    ((absSteer - tuning.stickDeadzone) / (1f - tuning.stickDeadzone)).coerceIn(0f, 1f) * sign(rawSteerX)
                }
                if (!wasSteerAssistOn) {
                    stickShaper.reset(dzStick)
                    assistController.reset(dzStick)
                }
                val shaped = stickShaper.process(dzStick, dtSec, assistCfg.smoothness)
                assistController.tick(
                    stickIn = dzStick,
                    shaped = shaped,
                    flick = stickShaper.flickThisTick,
                    nowNs = nowNs,
                    dtSec = dtSec,
                    t = latestTelemetry,
                    tuning = assistCfg,
                    maxLock = tuning.maxLock
                ).coerceIn(-1f, 1f)
            } else {
                rawSteerX
            }
            wasSteerAssistOn = steerAssistOn

            val outBrake = (pedalEngine.brakeOut / assistCfg.brakeOutputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val outThrottle = (pedalEngine.throttleOut / assistCfg.throttleOutputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            mergedState.buttons = physicalPad.buttonMask
            mergedState.lt = outBrake
            mergedState.rt = outThrottle
            mergedState.lx = if (tuning.steeringStick == SteeringStick.LEFT_X) outSteerX else inLx
            mergedState.ly = inLy
            mergedState.rx = if (tuning.steeringStick == SteeringStick.RIGHT_X) outSteerX else inRx
            mergedState.ry = inRy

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
            // 2. POST-SEND WORK: latency estimation, strategy updates, UI snapshots, logs.
            // =========================================================================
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
                lastStintSeq = -1L
                lastLatencySeq = -1L
                stintLog?.event("manual stint reset")
            }
            if (latestTelemetry != null && latestTelemetry.seq != lastStintSeq) {
                lastStintSeq = latestTelemetry.seq
                val gKind = latestTelemetry.game
                if (gKind != com.stintpilot.telemetry.GameKind.UNKNOWN) {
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
                stintTracker.update(latestTelemetry)
                stintPacket = latestTelemetry
            }
            stintHub.liveRawLt = physicalPad.lt
            stintHub.liveRawRt = physicalPad.rt
            stintHub.liveOutLt = outBrake
            stintHub.liveOutRt = outThrottle
            if (latestTelemetry != null) {
                stintHub.liveGameLt = (latestTelemetry.brake / 255f).coerceIn(0f, 1f)
                stintHub.liveGameRt = (latestTelemetry.accel / 255f).coerceIn(0f, 1f)
            }
            stintHub.publishIfDue(stintTracker, nowNs, profileStore)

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
                if (activeMode !== lastStintMode) {
                    lastStintMode = activeMode
                    log.event("mode=${activeMode.name}")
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
                    steerAssistOn = if (steerAssistOn) 1 else 0,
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
}
