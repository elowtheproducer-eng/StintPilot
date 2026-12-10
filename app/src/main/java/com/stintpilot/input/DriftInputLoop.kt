package com.stintpilot.input

import android.os.Process
import com.stintpilot.assist.AssistController
import com.stintpilot.assist.PedalEngine
import com.stintpilot.assist.PedalShaping
import com.stintpilot.assist.StickShaper
import kotlin.math.abs
import kotlin.math.sign
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.SteeringStick
import com.stintpilot.strategy.ForzaTelemetryCopy
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.LapSummary
import com.stintpilot.strategy.PacketRow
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

/**
 * Dedicated high-priority input thread (`drift-input`, THREAD_PRIORITY_URGENT_AUDIO).
 * Runs a fixed-rate 125/250 Hz tick decoupled from controller event rate.
 *
 * Steering, sticks, and buttons pass straight through from [PhysicalPad]; throttle and brake
 * are modulated by [PedalEngine] only when [SessionGuard.assistsAllowed] and
 * `pedalAssistEnabled` are active.
 *
 * Critical-path ordering: reading physical pad inputs, computing [PedalEngine], and pumping the
 * 38-byte gamepad packet via [InputChannel] ALWAYS run first with zero allocations, zero locks,
 * and zero I/O. Strategy updates, UI snapshots, and session logging run strictly after send.
 */
class DriftInputLoop(
    private val physicalPad: PhysicalPad,
    private val inputChannelProvider: () -> InputChannel? = { null },
    private val telemetryReceiver: TelemetryReceiver? = null,
    /** Forecast hand-off to the UI plus the mode / single-player state. */
    val stintHub: StintHub = StintHub(),
    /** Always-on session log; null when no sink could be opened. */
    @Volatile var stintLog: StintSessionLog? = null,
    private val profileStore: GameProfileStore? = null,
    private val onProfileStoreUpdated: (() -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    private val mergedState = GamepadState()
    private val sentState = GamepadState()
    private val sendLimiter = InputSendLimiter()

    val pedalEngine = PedalEngine()
    val assistController = AssistController()
    private val stickShaper = StickShaper()
    private var wasSteerAssistOn = false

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
    private var lastAutoGameKind = com.stintpilot.telemetry.GameKind.UNKNOWN
    private var lastStintMode: Any? = null
    private var lastStintTuning: Any? = null
    private var stintGuardText = ""

    fun start() {
        if (!running.compareAndSet(false, true)) return
        sendLimiter.reset()
        sentState.clear()
        pedalEngine.reset()
        assistController.reset()
        stickShaper.reset()
        wasSteerAssistOn = false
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

            // Absolute deadline scheduling: tick work time does not stretch the period.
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
            val latestTelemetry = telemetryReceiver?.latest
            val activeMode = stintHub.mode

            // =========================================================================
            // 1. CRITICAL INPUT PATH: passthrough sticks/buttons + PedalEngine -> Xbox.
            //    No logging, no strategy forecast, no SharedPreferences here.
            // =========================================================================
            val spAllowed = SessionGuard.assistsAllowed(stintHub.singlePlayerConfirmed, stintHub.gameNetFlag)
            val pedalTelemetryFresh = latestTelemetry != null && latestTelemetry.raceOn != 0 &&
                latestTelemetry.rxNs != 0L && (nowNs - latestTelemetry.rxNs) < 250_000_000L
            val assistCfg = tuning.assist
            val modeShaping = when (activeMode) {
                StrategyMode.PUSH -> PedalShaping(
                    brakePeakMult = assistCfg.pushBrakePeak,
                    throttleRampPerSec = 0f,
                    throttlePeakMult = assistCfg.pushThrottlePeak
                )
                StrategyMode.TIRE_SAVE -> PedalShaping(
                    brakePeakMult = assistCfg.tireSaveBrakePeak,
                    throttleRampPerSec = assistCfg.tireSaveThrottleRamp,
                    throttlePeakMult = assistCfg.tireSaveThrottlePeak
                )
                StrategyMode.FUEL_SAVE -> PedalShaping(
                    brakePeakMult = assistCfg.fuelSaveBrakePeak,
                    throttleRampPerSec = assistCfg.fuelSaveThrottleRamp,
                    throttlePeakMult = assistCfg.fuelSaveThrottlePeak
                )
            }
            val calBrake = (physicalPad.lt / assistCfg.brakeInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            val calThrottle = (physicalPad.rt / assistCfg.throttleInputMax.coerceIn(0.50f, 1.00f)).coerceIn(0f, 1f)
            pedalEngine.tick(
                rawBrake = calBrake,
                rawThrottle = calThrottle,
                rawSteer = rawSteerX,
                dtSec = dtSec,
                t = latestTelemetry,
                telemetryFresh = pedalTelemetryFresh,
                enabled = spAllowed && assistCfg.pedalAssistEnabled,
                strength = assistCfg.pedalStrength,
                shaping = modeShaping,
                brakeScale = assistCfg.brakeAssistScale,
                throttleScale = assistCfg.throttleAssistScale,
                category = assistCfg.carCategory
            )
            stintHub.activeCarCategory = com.stintpilot.assist.CarCategory.resolve(
                assistCfg.carCategory,
                latestTelemetry?.game ?: stintHub.activeGameKind
            )
            val steerAssistOn = spAllowed && assistCfg.steeringAssistEnabled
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
            mergedState.lx = if (tuning.steeringStick == SteeringStick.LEFT_X) outSteerX else physicalPad.lx
            mergedState.ly = physicalPad.ly
            mergedState.rx = if (tuning.steeringStick == SteeringStick.RIGHT_X) outSteerX else physicalPad.rx
            mergedState.ry = physicalPad.ry

            var sentToXbox = 0
            val ch = inputChannelProvider()
            if (ch != null) {
                val hasEdge = ch.gate.pendingCount() > 0
                if (sendLimiter.shouldSendNow(mergedState, nowNs, rateHz, hasEdge)) {
                    if (ch.submitAndPump(mergedState, nowNs, sentState)) {
                        sendLimiter.markSent(sentState, nowNs)
                        sentToXbox = 1
                    }
                }
            }

            // =========================================================================
            // 2. POST-SEND WORK: strategy updates, UI snapshots, session logs.
            // =========================================================================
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
                lastStintSeq = -1L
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
            }

            if (log != null && stintPacket != null) {
                log.packet(
                    PacketRow(
                        wallMs = System.currentTimeMillis(),
                        monoMs = nowNs / 1_000_000L,
                        seq = stintPacket.seq,
                        t = ForzaTelemetryCopy(stintPacket),
                        padLx = physicalPad.lx,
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
                        steerAssistOn = if (steerAssistOn) 1 else 0
                    )
                )
            }
        }
    }
}
