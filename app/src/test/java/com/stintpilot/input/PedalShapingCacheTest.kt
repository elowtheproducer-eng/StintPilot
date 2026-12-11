package com.stintpilot.input

import com.stintpilot.assist.AssistTuning
import com.stintpilot.settings.DriftTuning
import com.stintpilot.strategy.StrategyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PedalShapingCacheTest {
    @Test
    fun pedalShapingRefreshesOnlyWhenTuningChanges() {
        val cache = PedalShapingCache()
        val t1 = DriftTuning(assist = AssistTuning(tireSaveBrakePeak = 0.90f))
        val s1 = cache.select(t1, StrategyMode.TIRE_SAVE)
        assertEquals(1, cache.refreshCount)
        assertEquals(0.90f, s1.brakePeakMult, 1e-5f)

        // Same tuning instance across multiple ticks & modes -> no refresh
        val s2 = cache.select(t1, StrategyMode.FUEL_SAVE)
        val s3 = cache.select(t1, StrategyMode.TIRE_SAVE)
        assertEquals(1, cache.refreshCount)
        assertSame(s1, s3)
        assertEquals(0.95f, s2.brakePeakMult, 1e-5f)

        // New tuning instance -> refreshes once
        val t2 = DriftTuning(assist = AssistTuning(tireSaveBrakePeak = 0.85f))
        val s4 = cache.select(t2, StrategyMode.TIRE_SAVE)
        assertEquals(2, cache.refreshCount)
        assertSame(s1, s4)
        assertEquals(0.85f, s4.brakePeakMult, 1e-5f)
    }

    @Test
    fun brakeCeilingSaveGateRetainsUpdatesSkippedDuringCooldownAndFlushesOnStop() {
        val gate = BrakeCeilingSaveGate(minIntervalNs = 2_000_000_000L)

        // First update saves immediately
        assertTrue(gate.onTick(updated = true, nowNs = 1_000_000_000L))
        assertFalse(gate.flushOnStop())

        // Update during 2 s cooldown is deferred, not lost
        assertFalse(gate.onTick(updated = true, nowNs = 1_500_000_000L))
        assertFalse(gate.onTick(updated = false, nowNs = 2_900_000_000L))
        // Once 2 s elapses, even with updated = false on this tick, deferred update saves
        assertTrue(gate.onTick(updated = false, nowNs = 3_100_000_000L))

        // Update right before stop() flushes on stop
        assertFalse(gate.onTick(updated = true, nowNs = 3_500_000_000L))
        assertTrue(gate.flushOnStop())
        assertFalse(gate.flushOnStop())
    }
}
