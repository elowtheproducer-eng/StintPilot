package com.stintpilot.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VibrationReportTest {
    private fun report(left: Int, right: Int, lt: Int, rt: Int, dur: Int, delay: Int, repeat: Int, pad: Int = 0): ByteArray {
        val b = ByteArray(13)
        b[0] = 128.toByte()
        b[2] = 0
        b[3] = pad.toByte()
        b[4] = left.toByte(); b[5] = right.toByte(); b[6] = lt.toByte(); b[7] = rt.toByte()
        b[8] = (dur and 0xFF).toByte(); b[9] = ((dur shr 8) and 0xFF).toByte()
        b[10] = (delay and 0xFF).toByte(); b[11] = ((delay shr 8) and 0xFF).toByte()
        b[12] = repeat.toByte()
        return b
    }

    @Test
    fun parsesAllFields() {
        val r = VibrationReport()
        assertTrue(VibrationParser.parse(report(80, 30, 10, 20, 300, 5, 2, pad = 1), 13, r))
        assertEquals(1, r.gamepadIndex)
        assertEquals(80, r.left); assertEquals(30, r.right)
        assertEquals(10, r.leftTrigger); assertEquals(20, r.rightTrigger)
        assertEquals(300, r.durationMs); assertEquals(5, r.delayMs); assertEquals(2, r.repeat)
    }

    @Test
    fun durationIsLittleEndian16Bit() {
        val r = VibrationReport()
        assertTrue(VibrationParser.parse(report(1, 1, 0, 0, 0x1234, 0x0102, 0), 13, r))
        assertEquals(0x1234, r.durationMs)
        assertEquals(0x0102, r.delayMs)
    }

    @Test
    fun otherMessagesAndShortBuffersAreIgnored() {
        val r = VibrationReport()
        val server = ByteArray(14).also { it[0] = 16 } // server metadata
        assertFalse(VibrationParser.parse(server, 14, r))
        assertFalse(VibrationParser.parse(report(1, 1, 0, 0, 1, 0, 0), 12, r))
        assertFalse(VibrationParser.parse(ByteArray(0), 0, r))
    }

    @Test
    fun percentOver100IsClamped() {
        val r = VibrationReport()
        assertTrue(VibrationParser.parse(report(200, 255, 0, 0, 100, 0, 0), 13, r))
        assertEquals(100, r.left); assertEquals(100, r.right)
    }

    @Test
    fun amplitudeMapping() {
        assertEquals(0, VibrationParser.amplitude(0, 1f))
        assertEquals(255, VibrationParser.amplitude(100, 1f))
        assertEquals(128, VibrationParser.amplitude(50, 1f))
        assertEquals(64, VibrationParser.amplitude(50, 0.5f))
        assertEquals(0, VibrationParser.amplitude(100, 0f))
        assertEquals(255, VibrationParser.amplitude(100, Float.NaN))
    }

    @Test
    fun effectLengthIsBounded() {
        assertEquals(100, VibrationParser.effectMs(0))
        assertEquals(20, VibrationParser.effectMs(5))
        assertEquals(300, VibrationParser.effectMs(300))
        assertEquals(2000, VibrationParser.effectMs(60000))
    }

    @Test
    fun mirrorSwapsBodyAndTriggerMotors() {
        val r = VibrationReport().apply { left = 80; right = 20; leftTrigger = 60; rightTrigger = 10; durationMs = 200 }
        val normal = RumbleMixer.resolveMotors(r, true, 1f, true, 1f, true, 1f, mirror = false)
        val mirrored = RumbleMixer.resolveMotors(r, true, 1f, true, 1f, true, 1f, mirror = true)
        assertEquals(normal.leftBody, mirrored.rightBody)
        assertEquals(normal.rightBody, mirrored.leftBody)
        assertEquals(normal.leftTrigger, mirrored.rightTrigger)
        assertEquals(normal.rightTrigger, mirrored.leftTrigger)
    }

    @Test
    fun togglesSilenceOnlyTheirGroup() {
        val r = VibrationReport().apply { left = 80; right = 40; leftTrigger = 70; rightTrigger = 50; durationMs = 200 }
        val noMaster = RumbleMixer.resolveMotors(r, false, 1f, true, 1f, true, 1f, false)
        assertEquals(MotorAmplitudes(0, 0, 0, 0), noMaster)

        val noBody = RumbleMixer.resolveMotors(r, true, 1f, false, 1f, true, 1f, false)
        assertEquals(0, noBody.leftBody)
        assertEquals(0, noBody.rightBody)
        assertTrue(noBody.leftTrigger > 0 && noBody.rightTrigger > 0)

        val noTrig = RumbleMixer.resolveMotors(r, true, 1f, true, 1f, false, 1f, false)
        assertTrue(noTrig.leftBody > 0 && noTrig.rightBody > 0)
        assertEquals(0, noTrig.leftTrigger)
        assertEquals(0, noTrig.rightTrigger)
    }

    @Test
    fun mixedBodyAndTriggerBuildsOneWaveformCappedAt255() {
        val wf = RumbleMixer.buildMotorWaveform(bodyAmp = 180, trigAmp = 140, durationMs = 150, pulseMs = 30)
        assertTrue(wf.timingsMs.size >= 4)
        assertEquals(150L, wf.timingsMs.sum())
        for (a in wf.amplitudes) {
            assertTrue("Amplitude out of 0..255: $a", a in 0..255)
        }
        assertEquals(255, wf.amplitudes[0]) // 180 + 140 capped at 255
        assertEquals(180, wf.amplitudes[1]) // floor stays at body amplitude
    }

    @Test
    fun stickInversionFlipsOnlyChosenAxisAndDefaultsUnchanged() {
        val def = com.stintpilot.settings.DriftTuning()
        assertFalse(def.invertLeftX)
        assertFalse(def.invertLeftY)
        assertFalse(def.invertRightX)
        assertFalse(def.invertRightY)
        assertTrue(def.rumbleBodyEnabled)
        assertTrue(def.rumbleTriggerEnabled)
        assertFalse(def.rumbleMirror)
        assertEquals(30, def.rumbleTriggerPulseMs)

        assertEquals(-0.75f, StickInverter.apply(0.75f, invert = true), 1e-6f)
        assertEquals(0.75f, StickInverter.apply(0.75f, invert = false), 1e-6f)
    }
}
