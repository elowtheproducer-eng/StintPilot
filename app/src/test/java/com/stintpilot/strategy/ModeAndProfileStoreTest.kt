package com.stintpilot.strategy

import com.stintpilot.assist.CarCategory
import com.stintpilot.telemetry.GameKind
import com.stintpilot.voice.VoiceLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModeAndProfileStoreTest {
    @Test
    fun profileOverridesClampAndRoundTripJson() {
        val store = GameProfileStore()
        assertFalse(store.hasOverride("forza_motorsport"))
        assertEquals(0.65f, store.effectiveProfile(GameKind.FORZA_MOTORSPORT).tireCliffWear, 1e-5f)

        store.setOverride("forza_motorsport", cliffWear = 0.72f, deadWear = 0.93f, curvePrior = 0.06f, fuelReserve = 0.04f)
        assertTrue(store.hasOverride("forza_motorsport"))

        val json = store.toJsonString()
        val restored = GameProfileStore().apply { loadFromJsonString(json) }
        val p = restored.effectiveProfile(GameKind.FORZA_MOTORSPORT)
        assertEquals(0.72f, p.tireCliffWear, 1e-4f)
        assertEquals(0.93f, p.tireDeadWear, 1e-4f)
        assertEquals(0.06f, p.tireCurvePrior, 1e-4f)
        assertEquals(0.04f, p.fuelReserve, 1e-4f)

        restored.clearOverride("forza_motorsport")
        assertFalse(restored.hasOverride("forza_motorsport"))
        assertEquals(0.65f, restored.effectiveProfile(GameKind.FORZA_MOTORSPORT).tireCliffWear, 1e-5f)

        val curF1 = store.assistLimits.get(GameKind.F1, CarCategory.FORMULA)
        store.assistLimits.set(GameKind.F1, CarCategory.FORMULA, curF1.copy(lockWheelSpeedRatio = 0.78f))
        val restoredWithLim = GameProfileStore().apply { loadFromJsonString(store.toJsonString()) }
        assertEquals(0.78f, restoredWithLim.assistLimits.get(GameKind.F1, CarCategory.FORMULA).lockWheelSpeedRatio, 1e-4f)

        // Legacy JSON with brakeCeilings loads cleanly, ignores brakeCeilings, and drops it on next save
        val legacyJson = "{\"overrides\":{},\"brakeCeilings\":{\"3:FORMULA\":[0.7,0.7]}}"
        val fromLegacy = GameProfileStore().apply { loadFromJsonString(legacyJson) }
        assertFalse(fromLegacy.toJsonString().contains("brakeCeilings"))
    }

    @Test
    fun modeMultiplierLearnerLearnsFromCleanLapsAndPersists() {
        val store = GameProfileStore()
        val learner = store.learner
        val game = "forza_motorsport"

        // Before enough samples, unmeasured returns NaN
        assertTrue(learner.wearMultOrNaN(game, StrategyMode.TIRE_SAVE).isNaN())
        assertTrue(learner.fuelMultOrNaN(game, StrategyMode.FUEL_SAVE).isNaN())

        // Lap 1 is always skipped
        assertFalse(
            learner.recordLap(
                game,
                StrategyMode.PUSH,
                LapSummary(1, 92f, 3000f, fuelUsedPct = 5.0f, wearEndWorstPct = 8f,
                    fuelClean = true, tireClean = true, counted = true, wearDeltaPct = 8.0f)
            )
        )

        // Record 2 clean PUSH laps (laps 2 and 3): 5% fuel, 8% tire wear per lap
        repeat(2) { i ->
            assertTrue(
                learner.recordLap(
                    game,
                    StrategyMode.PUSH,
                    LapSummary(i + 2, 90f, 3000f, fuelUsedPct = 5.0f, wearEndWorstPct = (i + 2) * 8f,
                        fuelClean = true, tireClean = true, counted = true, wearDeltaPct = 8.0f)
                )
            )
        }

        // Record 2 clean TIRE_SAVE laps (laps 4 and 5): 5.6% tire wear (ratio = 0.70)
        repeat(2) { i ->
            assertTrue(
                learner.recordLap(
                    game,
                    StrategyMode.TIRE_SAVE,
                    LapSummary(i + 4, 91f, 3000f, fuelUsedPct = 4.8f, wearEndWorstPct = 20f + i * 5.6f,
                        fuelClean = true, tireClean = true, counted = true, wearDeltaPct = 5.6f)
                )
            )
        }

        val learnedWear = learner.wearMultOrNaN(game, StrategyMode.TIRE_SAVE)
        assertTrue("Expected learned wear mult < 0.85, got $learnedWear", learnedWear < 0.85f)

        // Dirty / uncounted / special lap does not update
        assertFalse(
            learner.recordLap(
                game,
                StrategyMode.TIRE_SAVE,
                LapSummary(6, 40f, 500f, fuelUsedPct = 1f, wearEndWorstPct = 25f,
                    fuelClean = false, tireClean = false, counted = false, wearDeltaPct = 1f)
            )
        )

        // JSON round-trip preserves learned multipliers and sample counts
        val restored = GameProfileStore().apply { loadFromJsonString(store.toJsonString()) }
        assertEquals(learnedWear, restored.learner.wearMultOrNaN(game, StrategyMode.TIRE_SAVE), 1e-4f)
        assertEquals(2, restored.learner.wearSampleCount(game, StrategyMode.TIRE_SAVE))
    }

    @Test
    fun voiceLinesManifestIsNonEmptyAndValid() {
        assertTrue(VoiceLines.all.isNotEmpty())
        for ((id, text) in VoiceLines.all) {
            assertTrue(id.isNotBlank())
            assertTrue(text.isNotBlank())
        }
    }
}
