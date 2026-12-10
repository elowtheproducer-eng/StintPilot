package com.stintpilot.input

import android.os.Process
import com.stintpilot.assist.AssistController
import com.stintpilot.assist.AssistMode
import com.stintpilot.assist.AssistOutput
import com.stintpilot.assist.AssistStyle
import com.stintpilot.assist.GameSteerModel
import com.stintpilot.assist.PedalEngine
import com.stintpilot.assist.PedalShaping
import com.stintpilot.assist.AssistTelemetry
import com.stintpilot.assist.SteerEstimator
import com.stintpilot.assist.StickShaper
import com.stintpilot.assist.TelemetryLogger
import com.stintpilot.audio.CenterClickAudio
import com.stintpilot.strategy.ForzaTelemetryCopy
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.LapSummary
import com.stintpilot.strategy.PacketRow
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.StintListener
import com.stintpilot.strategy.StintSessionLog
import com.stintpilot.strategy.StintTracker
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.SteeringStick
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.TelemetryReceiver
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport

/**
 * Dedicated high-priority input thread (`drift-input`, THREAD_PRIORITY_URGENT_AUDIO).
 * Runs a fixed-rate tick decoupled from controller event rate.
 *
 * Critical-path ordering: on every tick, reading physical pad axes/triggers, computing
 * PedalEngine + steering, and pumping the 38-byte gamepad packet via InputChannel ALWAYS run
 * first with zero allocations, zero locks, zero I/O, and zero audio calls. Audio triggers,
 * strategy tracking, UI snapshots, and session logging all run strictly after send.
 */
class DriftInputLoop(
    private val physicalPad: PhysicalPad,
    private val driftEngine: DriftEngine,
    private val telemetry: DriftTelemetry,
    private val clickAudio: CenterClickAudio,
    private val inputChannelProvider: () -> InputChannel? = { null },
    private val telemetryReceiver: TelemetryReceiver? = null,
    private val assistTelemetry: AssistTelemetry = AssistTelemetry(),
    private val telemetryLogger: TelemetryLogger? = null,
    /** Forecast hand-off to the UI plus the mode / single-player state. */
    val stintHub: StintHub = StintHub(),
    /** Always-on session log; null when no sink could be opened. */
    private val stintLog: StintSessionLog? = null,
    private val profileStore: GameProfileStore? = null,
    private val onProfileStoreUpdated: (() -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    private val mergedState = GamepadState()
    private val sendLimiter = InputSendLimiter()

    // Stage 2: Telemetry Drift Assist (second steering source, selected per tick by tuning.assist.mode)
    private val stickShaper = StickShaper()
    private val assistController = AssistController()
    private val steerEstimator = SteerEstimator()
    /** Counter-steer only: learns the game's real steering response and closes the loop on it. */
    val gameSteerModel = GameSteerModel()
    val pedalEngine = PedalEngine()
    /** Stint engine: tire-falloff and fuel-out predictions. Fed once per new telemetry packet. */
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
    private var lastStintMode: Any? = null
    private var lastStintTuning: Any? = null
    private var stintGuardText = ""
    private var assistWasOn = false
    // Settings-change tracking for the log: DriftTuning is an immutable data class swapped by reference
    // on every edit, so a reference compare is a free, allocation-free change detector.
    private var lastLoggedTuning: Any? = null
    private var settingsSeq = 0
    @Volatile private var snapPending = false

    fun requestSnap() {
        snapPending = true
        driftEngine.requestSnap()
        assistController.requestSnap()
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        sendLimiter.reset()
        driftEngine.reset()
        assistWasOn = false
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
        while (running.get()) {
            val rateHz = if (DriftSettings.inputRateHz == 125) 125 else 250
            val periodNs = 1_000_000_000L / rateHz

            // Absolute deadline scheduling: tick work time does not stretch the period, so the
            // loop holds its real rate instead of sagging to (work + sleep).
            nextWakeNs += periodNs
            val sleepNs = nextWakeNs - System.nanoTime()
            if (sleepNs > 0L) {
                LockSupport.parkNanos(sleepNs)
            } else {
                nextWakeNs = System.nanoTime() // fell behind: resync instead of bursting
            }
            if (!running.get()) break

            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - lastTickNs).coerceAtLeast(100_000L)) / 1_000_000_000f
            lastTickNs = nowNs

            val tuning = DriftSettings.tuning
            val rawSteerX = when (tuning.steeringStick) {
                SteeringStick.LEFT_X -> physicalPad.lx
                SteeringStick.RIGHT_X -> physicalPad.rx
            }

            val snapThisTick = if (snapPending) {
                snapPending = false
                1
            } else 0
            val assistOn = tuning.assist.mode == AssistMode.ASSIST
            val latestTelemetry = telemetryReceiver?.latest
            val activeMode = stintHub.mode

            // =========================================================================
            // 1. CRITICAL INPUT PATH: steering + throttle/brake -> send to Xbox FIRST.
            //    No audio, no logging, no strategy forecast, no SharedPreferences here.
            // =========================================================================
            val wheelForUi: Float
            val steerOut: Float
            var assistStick = 0f
            var assistShaped = 0f
            var playClick = false
            if (assistOn) {
                if (!assistWasOn) {
                    assistWasOn = true
                    stickShaper.reset(0f)
                    assistController.reset(driftEngine.wheelValue) // ease from where the wheel was
                    steerEstimator.reset()
                    gameSteerModel.clearTrim() // keep the learned curve across mode toggles
                }
                assistStick = AssistOutput.applyDeadzone(rawSteerX, tuning.stickDeadzone)
                assistShaped = stickShaper.process(assistStick, dtSec, tuning.assist.smoothness)
                wheelForUi = assistController.tick(
                    assistStick, assistShaped, stickShaper.flickThisTick,
                    nowNs, dtSec, latestTelemetry, tuning.assist, tuning.maxLock
                )
                val fallbackOut = AssistOutput.trim(wheelForUi, tuning)
                val at = tuning.assist
                if (at.assistStyle == AssistStyle.COUNTERSTEER_ONLY && at.csGameFeedback) {
                    val inv = tuning.invertOutput
                    val fbSigned = if (inv) -fallbackOut else fallbackOut
                    val sendEff = gameSteerModel.toSend(wheelForUi, fbSigned, at.csFeedbackStrength)
                    steerOut = if (inv) -sendEff else sendEff
                    gameSteerModel.observe(
                        nowNs, dtSec, sendEff, wheelForUi,
                        latestTelemetry?.steer ?: 0, latestTelemetry?.rxNs ?: 0L, latestTelemetry?.seq ?: -1L,
                        assistController.telemetryFresh, at.csGameDelayMs, at.csFeedbackStrength
                    )
                } else {
                    steerOut = fallbackOut
                }
                if (latestTelemetry != null) steerEstimator.update(steerOut, latestTelemetry.steer, dtSec)
            } else {
                if (assistWasOn) {
                    assistWasOn = false
                    driftEngine.reset() // hold-wheel starts from centre again
                }
                driftEngine.tick(rawSteerX, dtSec, tuning)
                playClick = tuning.clickEnabled && (driftEngine.crossedCenterThisTick || driftEngine.snapCompletedThisTick)
                wheelForUi = driftEngine.wheelValue
                steerOut = driftEngine.outputValue
            }

            // Passthrough buttons; modulate brake (LT) and throttle (RT) via PedalEngine when allowed
            val spAllowed = SessionGuard.assistsAllowed(stintHub.singlePlayerConfirmed, stintHub.gameNetFlag)
            val pedalTelemetryFresh = latestTelemetry != null && latestTelemetry.raceOn != 0 &&
                latestTelemetry.rxNs != 0L && (nowNs - latestTelemetry.rxNs) < 250_000_000L
            val modeShaping = when (activeMode) {
                StrategyMode.PUSH -> PedalShaping.PUSH
                StrategyMode.TIRE_SAVE -> PedalShaping.TIRE_SAVE
                StrategyMode.FUEL_SAVE -> PedalShaping.FUEL_SAVE
            }
            pedalEngine.tick(
                rawBrake = physicalPad.lt,
                rawThrottle = physicalPad.rt,
                rawSteer = rawSteerX,
                dtSec = dtSec,
                t = latestTelemetry,
                telemetryFresh = pedalTelemetryFresh,
                enabled = spAllowed && tuning.assist.pedalAssistEnabled,
                strength = tuning.assist.pedalStrength,
                shaping = modeShaping
            )
            mergedState.buttons = physicalPad.buttonMask
            mergedState.lt = pedalEngine.brakeOut
            mergedState.rt = pedalEngine.throttleOut
            when (tuning.steeringStick) {
                SteeringStick.LEFT_X -> {
                    mergedState.lx = steerOut
                    mergedState.ly = physicalPad.ly
                    mergedState.rx = physicalPad.rx
                    mergedState.ry = physicalPad.ry
                }
                SteeringStick.RIGHT_X -> {
                    mergedState.lx = physicalPad.lx
                    mergedState.ly = physicalPad.ly
                    mergedState.rx = steerOut
                    mergedState.ry = physicalPad.ry
                }
            }

            var sentToXbox = 0
            val ch = inputChannelProvider()
            if (ch != null) {
                val hasEdge = ch.gate.pendingCount() > 0
                if (sendLimiter.shouldSendNow(mergedState, nowNs, rateHz, hasEdge)) {
                    if (ch.submitAndPump(mergedState, nowNs)) {
                        sendLimiter.markSent(mergedState, nowNs)
                        sentToXbox = 1
                    }
                }
            }

            // =========================================================================
            // 2. POST-SEND WORK: non-blocking audio trigger, UI snapshots, strategy, logs.
            // =========================================================================
            if (playClick) {
                clickAudio.play(tuning.clickVolume)
            }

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
                lastStintSeq = -1L // re-baseline from the current frame
                stintLog?.event("manual stint reset")
            }
            if (latestTelemetry != null && latestTelemetry.seq != lastStintSeq) {
                lastStintSeq = latestTelemetry.seq
                stintTracker.update(latestTelemetry)
                stintPacket = latestTelemetry
            }
            stintHub.publishIfDue(stintTracker, nowNs, profileStore)
            if (stintLog != null) {
                if (activeMode !== lastStintMode) { lastStintMode = activeMode; stintLog.event("mode=${activeMode.name}") }
                if (tuning !== lastStintTuning) {
                    lastStintTuning = tuning
                    stintLog.event("settings ${tuning.toJson()}")
                }
                val g = stintHub.guardText()
                if (g != stintGuardText) { stintGuardText = g; stintLog.event("session_guard $g") }
            }

            // Update passive telemetry for UI
            telemetry.publish(
                wheelValue = wheelForUi,
                outputValue = steerOut,
                rawStickX = rawSteerX,
                state = if (assistOn) DriftState.HOLD else driftEngine.state,
                rateDegPerSec = if (assistOn) 0f else driftEngine.rateDegPerSec,
                decayCountdownProgress = if (assistOn) 0f else driftEngine.decayCountdownProgress,
                maxLock = tuning.maxLock,
                controllerConnected = physicalPad.controllerConnected,
                controllerName = physicalPad.controllerName
            )

            assistTelemetry.publish(
                assistMode = assistOn,
                rawStick = assistStick,
                shaped = assistShaped,
                wheelOut = wheelForUi,
                xboxOut = steerOut,
                weight = if (assistOn) assistController.assistWeight else 0f,
                engagement = if (assistOn) assistController.engagement else 0f,
                betaRad = assistController.beta,
                betaDotRad = assistController.betaDot,
                targetBetaRad = assistController.targetBeta,
                fresh = assistOn && assistController.telemetryFresh,
                latched = assistOn && assistController.latched,
                packetDtSec = assistController.packetDtSec,
                steerRatio = steerEstimator.ratio
            )

            if (stintLog != null && stintPacket != null) {
                stintLog.packet(
                    PacketRow(
                        wallMs = System.currentTimeMillis(), monoMs = nowNs / 1_000_000L, seq = stintPacket.seq,
                        t = ForzaTelemetryCopy(stintPacket),
                        padLx = physicalPad.lx, padLt = physicalPad.lt, padRt = physicalPad.rt,
                        buttons = mergedState.buttons, fc = stintHub.forecast, sentToXbox = sentToXbox
                    )
                )
            }

            if (telemetryLogger != null && telemetryLogger.active) {
                var settingsChanged = 0
                if (tuning !== lastLoggedTuning) {
                    // Count only real changes (equals), not a re-save of identical values.
                    if (lastLoggedTuning == null || tuning != lastLoggedTuning) {
                        settingsSeq++
                        settingsChanged = 1
                    }
                    lastLoggedTuning = tuning
                }
                val pktAgeMs = if (latestTelemetry != null && latestTelemetry.rxNs != 0L) {
                    ((nowNs - latestTelemetry.rxNs).coerceAtLeast(0L)) / 1_000_000f
                } else -1f
                telemetryLogger.log(
                    timeMs = nowNs / 1_000_000L,
                    rawStick = rawSteerX,
                    shaped = assistShaped,
                    assistOut = wheelForUi,
                    a = if (assistOn) assistController.assistWeight else 0f,
                    beta = assistController.beta,
                    betaDot = assistController.betaDot,
                    t = latestTelemetry,
                    assistMode = if (assistOn) 1 else 0,
                    buttonsMask = mergedState.buttons,
                    padLx = physicalPad.lx,
                    padLy = physicalPad.ly,
                    padRx = physicalPad.rx,
                    padRy = physicalPad.ry,
                    padLt = physicalPad.lt,
                    padRt = physicalPad.rt,
                    snapEvent = snapThisTick,
                    targetBeta = assistController.targetBeta,
                    engagement = if (assistOn) assistController.engagement else 0f,
                    latched = if (assistOn && assistController.latched) 1 else 0,
                    fresh = if (assistOn && assistController.telemetryFresh) 1 else 0,
                    pktAgeMs = pktAgeMs,
                    adaptGain = assistController.adaptGain,
                    adaptDamp = assistController.adaptDamp,
                    oscScore = assistController.oscScore,
                    lagScore = assistController.lagScore,
                    xboxSteerOut = steerOut,
                    sentToXbox = sentToXbox,
                    tuning = tuning,
                    settingsSeq = settingsSeq,
                    settingsChanged = settingsChanged,
                    steerModel = gameSteerModel,
                    idle = assistController.csIdle,
                    intent = assistController.csIntent,
                    deadzonedStick = assistStick
                )
            }
        }
    }
}
