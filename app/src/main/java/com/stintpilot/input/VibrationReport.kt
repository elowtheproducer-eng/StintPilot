package com.stintpilot.input

import kotlin.math.roundToInt

/**
 * Rumble request sent by the console over the stream's "input" data channel (report type 128).
 * Layout (bytes): [0] type = 128, [2] rumble type (0 = four motor), [3] gamepad index,
 * [4] left motor %, [5] right motor %, [6] left trigger motor %, [7] right trigger motor %,
 * [8..9] duration ms (LE), [10..11] start delay ms (LE), [12] repeat.
 */
class VibrationReport {
    @JvmField var gamepadIndex: Int = 0
    @JvmField var left: Int = 0           // 0..100
    @JvmField var right: Int = 0          // 0..100
    @JvmField var leftTrigger: Int = 0    // 0..100
    @JvmField var rightTrigger: Int = 0   // 0..100
    @JvmField var durationMs: Int = 0
    @JvmField var delayMs: Int = 0
    @JvmField var repeat: Int = 0

    fun copyFrom(o: VibrationReport) {
        gamepadIndex = o.gamepadIndex; left = o.left; right = o.right
        leftTrigger = o.leftTrigger; rightTrigger = o.rightTrigger
        durationMs = o.durationMs; delayMs = o.delayMs; repeat = o.repeat
    }
}

object VibrationParser {
    const val REPORT_TYPE_VIBRATION = 128
    const val MIN_LENGTH = 13

    /** Returns true and fills [out] when [buf] holds a vibration report; false for any other message. */
    fun parse(buf: ByteArray, length: Int, out: VibrationReport): Boolean {
        if (length < MIN_LENGTH || buf.size < length) return false
        if ((buf[0].toInt() and 0xFF) != REPORT_TYPE_VIBRATION) return false
        out.gamepadIndex = u8(buf, 3)
        out.left = u8(buf, 4).coerceIn(0, 100)
        out.right = u8(buf, 5).coerceIn(0, 100)
        out.leftTrigger = u8(buf, 6).coerceIn(0, 100)
        out.rightTrigger = u8(buf, 7).coerceIn(0, 100)
        out.durationMs = u8(buf, 8) or (u8(buf, 9) shl 8)
        out.delayMs = u8(buf, 10) or (u8(buf, 11) shl 8)
        out.repeat = u8(buf, 12)
        return true
    }

    /** Motor percent (0..100) and user strength (0..1) to Android amplitude 0..255. 0 means "motor off". */
    fun amplitude(percent: Int, strength: Float): Int {
        val s = if (strength.isFinite()) strength.coerceIn(0f, 1f) else 1f
        return (percent.coerceIn(0, 100) / 100f * s * 255f).roundToInt().coerceIn(0, 255)
    }

    /** Effect length: the game's duration, bounded so a lost "stop" report can never leave it buzzing. */
    fun effectMs(durationMs: Int): Int = if (durationMs <= 0) 100 else durationMs.coerceIn(20, 2000)

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
}

data class MotorAmplitudes(
    val leftBody: Int,
    val rightBody: Int,
    val leftTrigger: Int,
    val rightTrigger: Int
)

class RumbleWaveform(
    val timingsMs: LongArray,
    val amplitudes: IntArray
)

/**
 * Pure Kotlin mixer for Section 8D: resolves body + trigger amplitudes per motor (with optional
 * left/right mirroring) and builds one combined waveform per motor so trigger pulses never cancel
 * body rumble.
 */
object RumbleMixer {
    fun resolveMotors(
        r: VibrationReport,
        masterEnabled: Boolean,
        masterStrength: Float,
        bodyEnabled: Boolean,
        bodyStrength: Float,
        triggerEnabled: Boolean,
        triggerStrength: Float,
        mirror: Boolean
    ): MotorAmplitudes {
        if (!masterEnabled) return MotorAmplitudes(0, 0, 0, 0)
        val ms = if (masterStrength.isFinite()) masterStrength.coerceIn(0f, 1f) else 1f
        val bs = if (bodyStrength.isFinite()) bodyStrength.coerceIn(0f, 1f) else 1f
        val ts = if (triggerStrength.isFinite()) triggerStrength.coerceIn(0f, 1f) else 1f

        val lb = if (bodyEnabled) VibrationParser.amplitude(r.left, ms * bs) else 0
        val rb = if (bodyEnabled) VibrationParser.amplitude(r.right, ms * bs) else 0
        val lt = if (triggerEnabled) VibrationParser.amplitude(r.leftTrigger, ms * ts) else 0
        val rt = if (triggerEnabled) VibrationParser.amplitude(r.rightTrigger, ms * ts) else 0

        return if (mirror) {
            MotorAmplitudes(leftBody = rb, rightBody = lb, leftTrigger = rt, rightTrigger = lt)
        } else {
            MotorAmplitudes(leftBody = lb, rightBody = rb, leftTrigger = lt, rightTrigger = rt)
        }
    }

    /**
     * Builds one combined waveform for a single eccentric motor:
     * - [bodyAmp] is the steady floor (0..255).
     * - [trigAmp] adds distinct on/off pulses of [pulseMs] (20..120 ms) on top, capped at 255.
     */
    fun buildMotorWaveform(
        bodyAmp: Int,
        trigAmp: Int,
        durationMs: Int,
        pulseMs: Int
    ): RumbleWaveform {
        val dur = VibrationParser.effectMs(durationMs)
        val b = bodyAmp.coerceIn(0, 255)
        val t = trigAmp.coerceIn(0, 255)
        if (b == 0 && t == 0) {
            return RumbleWaveform(LongArray(0), IntArray(0))
        }
        if (t == 0) {
            return RumbleWaveform(longArrayOf(dur.toLong()), intArrayOf(b))
        }
        val pMs = pulseMs.coerceIn(20, 120)
        val onAmp = (b + t).coerceIn(0, 255)
        val count = ((dur + pMs - 1) / pMs).coerceAtLeast(1)
        val timings = LongArray(count)
        val amps = IntArray(count)
        var rem = dur
        for (i in 0 until count) {
            val step = if (rem >= pMs) pMs else rem
            timings[i] = step.toLong()
            amps[i] = if ((i and 1) == 0) onAmp else b
            rem -= step
        }
        return RumbleWaveform(timings, amps)
    }
}

/** Allocation-free stick axis inversion helper (Section 8D). */
object StickInverter {
    fun apply(value: Float, invert: Boolean): Float = if (invert) -value else value
}
