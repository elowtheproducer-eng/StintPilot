package com.stintpilot.assist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GripEnvelopeTest {
    @Test
    fun unlearnedBinStartsAtFloorWithIsLearnedFalse() {
        val g = GripEnvelope()
        assertFalse(g.isLearned(50f))
        assertEquals(GripEnvelope.FLOOR_MPS2, g.envelope(50f), 1e-5f)
    }

    @Test
    fun learnsAfterThreeTenthsSecondSustainedCornering() {
        val g = GripEnvelope()
        // Short 0.20 s burst is not enough to mark learned
        repeat(10) {
            g.update(speedMs = 50f, absAccX = 24f, dtSec = 0.02f, dataAgeOk = true, spinDetected = false)
        }
        assertFalse(g.isLearned(50f))
        assertEquals(GripEnvelope.FLOOR_MPS2, g.envelope(50f), 1e-5f)

        // Crossing 0.30 s marks bin learned and sets envelope from EMA
        repeat(6) {
            g.update(speedMs = 50f, absAccX = 24f, dtSec = 0.02f, dataAgeOk = true, spinDetected = false)
        }
        assertTrue(g.isLearned(50f))
        assertTrue(g.envelope(50f) > 20f)
        // Other speed bins remain unlearned
        assertFalse(g.isLearned(80f))
    }

    @Test
    fun doesNotLearnWhenStaleOrSpinningOrSlow() {
        val g = GripEnvelope()
        repeat(25) {
            g.update(speedMs = 50f, absAccX = 24f, dtSec = 0.02f, dataAgeOk = false, spinDetected = false)
        }
        assertFalse(g.isLearned(50f))

        repeat(25) {
            g.update(speedMs = 50f, absAccX = 24f, dtSec = 0.02f, dataAgeOk = true, spinDetected = true)
        }
        assertFalse(g.isLearned(50f))

        repeat(25) {
            g.update(speedMs = 2f, absAccX = 24f, dtSec = 0.02f, dataAgeOk = true, spinDetected = false)
        }
        assertFalse(g.isLearned(2f))
    }

    @Test
    fun decaysSlowlyOnlyOnLearnedBinsWithFloorAtEight() {
        val g = GripEnvelope()
        repeat(20) {
            g.update(speedMs = 60f, absAccX = 20f, dtSec = 0.02f, dataAgeOk = true, spinDetected = false)
        }
        assertTrue(g.isLearned(60f))
        val before = g.envelope(60f)

        // 10 seconds of straight-line driving (0.2%/s -> ~2% decay)
        repeat(100) {
            g.update(speedMs = 60f, absAccX = 0f, dtSec = 0.1f, dataAgeOk = true, spinDetected = false)
        }
        val after = g.envelope(60f)
        assertTrue("Expected slight decay, before=$before after=$after", after < before && after > before * 0.97f)

        // Heavy decay eventually clamps at FLOOR_MPS2 (8.0)
        repeat(5000) {
            g.update(speedMs = 60f, absAccX = 0f, dtSec = 0.2f, dataAgeOk = true, spinDetected = false)
        }
        assertEquals(GripEnvelope.FLOOR_MPS2, g.envelope(60f), 1e-4f)

        // reset() clears learned state and envelope
        g.reset()
        assertFalse(g.isLearned(60f))
        assertEquals(GripEnvelope.FLOOR_MPS2, g.envelope(60f), 1e-5f)
    }
}
