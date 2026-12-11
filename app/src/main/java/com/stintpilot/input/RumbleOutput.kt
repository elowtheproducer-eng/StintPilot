package com.stintpilot.input

import android.content.Context
import android.os.CombinedVibration
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.VibrationEffect
import android.view.InputDevice
import com.stintpilot.settings.DriftSettings
import com.stintpilot.util.Diag
import kotlin.math.max

enum class TestRumblePart {
    LEFT_BODY,
    RIGHT_BODY,
    LEFT_TRIGGER,
    RIGHT_TRIGGER
}

/**
 * Plays the game's rumble on the physical controller. Reports arrive on a WebRTC thread; all
 * Android vibrator calls happen on one private handler thread, newest report wins.
 *
 * Section 8D:
 * - Diagnostics: logs and exposes `vibratorIds.size`, device name, and `hasVibrator`.
 * - Trigger-to-body translation: emulates trigger motors with a configurable pulse waveform
 *   (20..120 ms, default 30 ms) on the main motors.
 * - Mixing: builds ONE combined waveform per motor when body and trigger overlap so neither
 *   cancels the other.
 */
class RumbleOutput(@Suppress("unused") private val context: Context) {
    private val thread = HandlerThread("drift-rumble").apply { start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()
    private val pending = VibrationReport()
    private var cachedDeviceId = -1
    private var lastL = -1
    private var lastR = -1
    private var lastLt = -1
    private var lastRt = -1
    private var lastApplyMs = 0L
    @Volatile private var released = false

    @Volatile var lastDeviceName: String = "No controller"
        private set
    @Volatile var lastMotorCount: Int = 0
        private set
    @Volatile var lastHasVibrator: Boolean = false
        private set

    fun refreshDiagnostics() {
        if (released) return
        handler.post { findDevice() }
    }

    fun testRumble(part: TestRumblePart) {
        if (released) return
        val r = VibrationReport().apply {
            durationMs = 240
            delayMs = 0
            when (part) {
                TestRumblePart.LEFT_BODY -> left = 80
                TestRumblePart.RIGHT_BODY -> right = 80
                TestRumblePart.LEFT_TRIGGER -> leftTrigger = 90
                TestRumblePart.RIGHT_TRIGGER -> rightTrigger = 90
            }
        }
        onReport(r)
    }

    /** Called from any thread. */
    fun onReport(r: VibrationReport) {
        if (released) return
        synchronized(lock) { pending.copyFrom(r) }
        handler.removeCallbacksAndMessages(null)
        val delay = r.delayMs.coerceIn(0, 2000).toLong()
        handler.postDelayed({ applyPending() }, delay)
    }

    fun stop() {
        released = true
        handler.removeCallbacksAndMessages(null)
        handler.post {
            runCatching { findDevice()?.vibratorManager?.cancel() }
            thread.quitSafely()
        }
    }

    private fun applyPending() {
        if (released) return
        val tuning = DriftSettings.tuning
        val r = VibrationReport()
        synchronized(lock) { r.copyFrom(pending) }
        val dev = findDevice() ?: return
        val mgr = dev.vibratorManager
        val ids = mgr.vibratorIds
        if (ids.isEmpty()) return

        val amps = RumbleMixer.resolveMotors(
            r = r,
            masterEnabled = tuning.rumbleEnabled,
            masterStrength = tuning.rumbleStrength,
            bodyEnabled = tuning.rumbleBodyEnabled,
            bodyStrength = tuning.rumbleBodyStrength,
            triggerEnabled = tuning.rumbleTriggerEnabled,
            triggerStrength = tuning.rumbleTriggerStrength,
            mirror = tuning.rumbleMirror
        )
        if (amps.leftBody == 0 && amps.rightBody == 0 && amps.leftTrigger == 0 && amps.rightTrigger == 0) {
            if (lastL != 0 || lastR != 0 || lastLt != 0 || lastRt != 0) mgr.cancel()
            lastL = 0; lastR = 0; lastLt = 0; lastRt = 0
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (amps.leftBody == lastL && amps.rightBody == lastR &&
            amps.leftTrigger == lastLt && amps.rightTrigger == lastRt &&
            now - lastApplyMs < 40L
        ) {
            return
        }
        lastL = amps.leftBody; lastR = amps.rightBody
        lastLt = amps.leftTrigger; lastRt = amps.rightTrigger
        lastApplyMs = now

        val ms = VibrationParser.effectMs(r.durationMs).toLong()
        val pulseMs = tuning.rumbleTriggerPulseMs
        try {
            val b = CombinedVibration.startParallel()
            if (ids.size >= 2) {
                addMotorEffect(b, ids[0], amps.leftBody, amps.leftTrigger, ms, pulseMs)
                addMotorEffect(b, ids[1], amps.rightBody, amps.rightTrigger, ms, pulseMs)
            } else {
                addMotorEffect(
                    b,
                    ids[0],
                    max(amps.leftBody, amps.rightBody),
                    max(amps.leftTrigger, amps.rightTrigger),
                    ms,
                    pulseMs
                )
            }
            mgr.vibrate(b.combine())
        } catch (e: Exception) {
            Diag.log("Rumble failed: ${e.message}")
        }
    }

    private fun addMotorEffect(
        b: CombinedVibration.ParallelCombination,
        vibratorId: Int,
        bodyAmp: Int,
        trigAmp: Int,
        durationMs: Long,
        pulseMs: Int
    ) {
        if (bodyAmp <= 0 && trigAmp <= 0) return
        if (trigAmp <= 0) {
            b.addVibrator(vibratorId, VibrationEffect.createOneShot(durationMs, bodyAmp.coerceIn(1, 255)))
        } else {
            val wf = RumbleMixer.buildMotorWaveform(bodyAmp, trigAmp, durationMs.toInt(), pulseMs)
            if (wf.timingsMs.isNotEmpty()) {
                b.addVibrator(vibratorId, VibrationEffect.createWaveform(wf.timingsMs, wf.amplitudes, -1))
            }
        }
    }

    private fun findDevice(): InputDevice? {
        if (cachedDeviceId != -1) {
            val d = InputDevice.getDevice(cachedDeviceId)
            if (d != null && d.vibratorManager.vibratorIds.isNotEmpty()) return d
            cachedDeviceId = -1
        }
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            val src = d.sources
            val pad = (src and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                (src and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
            if (pad) {
                val ids = d.vibratorManager.vibratorIds
                val hasVib = ids.any { vid -> d.vibratorManager.getVibrator(vid).hasVibrator() }
                lastDeviceName = d.name ?: "Gamepad"
                lastMotorCount = ids.size
                lastHasVibrator = hasVib
                Diag.log("RumbleOutput: device=${lastDeviceName} motors=${ids.size} hasVibrator=$hasVib")
                if (ids.isNotEmpty()) {
                    cachedDeviceId = id
                    return d
                }
            }
        }
        return null
    }
}
