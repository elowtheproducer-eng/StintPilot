package com.stintpilot.assist

import com.stintpilot.input.BindTable
import com.stintpilot.input.GamepadButtons
import com.stintpilot.input.GamepadState
import com.stintpilot.input.HudShortcutAction
import com.stintpilot.input.InputBinding
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.strategy.ModeLevel
import com.stintpilot.strategy.TunablesStore
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Section10FuelAndSection11ShiftTest {

    @Test
    fun bindTableForzaDefaultsMissingAndConflictDetection() {
        val tbl = BindTable.forzaDefaults()
        assertTrue(tbl.missingForAutoShift(forzaClutchMode = true).isEmpty())
        assertTrue(tbl.findConflicts().isEmpty())

        // Assign duplicate physical button to test conflict detection
        val dupShortcuts = HashMap(tbl.shortcuts).apply {
            put(HudShortcutAction.AUTO_SHIFT_TOGGLE, InputBinding(buttonBit = GamepadButtons.BTN_RB, displayName = "RB"))
            put(HudShortcutAction.MODE_NEXT, InputBinding(buttonBit = GamepadButtons.BTN_RB, displayName = "RB"))
        }
        val dup = tbl.copy(shortcuts = dupShortcuts)
        assertTrue(dup.findConflicts().isNotEmpty())

        // Output mask applies shift up and suppresses manual shift down
        val base = GamepadButtons.BTN_X
        val masked = dup.applyOutputMask(
            baseMask = base,
            shiftUpActive = true,
            shiftDownActive = false,
            clutchButtonActive = true,
            suppressManualShiftDown = true
        )
        assertEquals(0, masked and GamepadButtons.BTN_X)
        assertTrue((masked and GamepadButtons.BTN_B) != 0)
        assertTrue((masked and GamepadButtons.BTN_LB) != 0)
    }

    @Test
    fun fuelSaveControllerLearnsBrakingMapHonorsSafetyGatesAndRamps() {
        val ctrl = FuelSaveController()
        val t = ForzaTelemetry().apply {
            game = GameKind.FORZA_MOTORSPORT
            raceOn = 1
            trackOrdinal = 3
            speed = 75f
            lapDistanceM = 750f
            accel = 250
            brake = 0
        }
        // High throttle before braking zone
        ctrl.onTelemetry(t, StrategyMode.FUEL_SAVE, ModeLevel.BASE, 20f, 3.0f, 10f, 80f, false, null)
        // Brake onset at 800m
        t.lapDistanceM = 800f; t.accel = 0; t.brake = 200
        ctrl.onTelemetry(t, StrategyMode.FUEL_SAVE, ModeLevel.BASE, 20f, 3.0f, 10f, 80f, false, null)
        assertEquals(1, ctrl.zoneCount)
        assertEquals(800f, ctrl.zones[0].brakeDistM, 1f)

        // Enable manual lift distance so zone is armed for tick test
        val store = TunablesStore().apply {
            setValue("fuel.lift_manual_m", 40f, "test", 100L)
        }
        t.brake = 0; t.accel = 255; t.lapDistanceM = 780f
        ctrl.onTelemetry(t, StrategyMode.FUEL_SAVE, ModeLevel.BASE, 20f, 3.0f, 10f, 80f, false, store.snapshot)

        // Inside lift zone -> throttle ramps down
        val scale = ctrl.tick(1.0f, 0f, 0f, 0.04f, t, StrategyMode.FUEL_SAVE, false, store.snapshot)
        assertTrue(ctrl.liftActiveNow)
        assertTrue(scale < 1.0f)

        // Defending (car within 0.5s behind) cancels lift
        t.deltaBehindS = 0.5f
        val defScale = ctrl.tick(1.0f, 0f, 0f, 0.04f, t, StrategyMode.FUEL_SAVE, false, store.snapshot)
        assertFalse(ctrl.liftActiveNow)
        assertEquals(1.0f, defScale, 1e-4f)
    }

    @Test
    fun shiftLearnerLearnsGearRatioCrossoverRpmAndMedianDelay() {
        val learner = ShiftLearner()
        // Gear 3 samples: ratio = 10000 / 40 = 250 rpm/(m/s)
        for (i in 0 until 20) {
            learner.onTelemetrySample(
                carId = "car1",
                gear = 3,
                rpm = 10_000f,
                maxRpm = 12_500f,
                speedMps = 40f,
                throttle = 1.0f,
                brake = 0f,
                clutchNorm = 0f,
                powerW = 400_000f,
                fuelMix = 1,
                ersDeploying = false,
                wheelspinTrimActive = false,
                lockTrimActive = false
            )
        }
        // Gear 4 samples: ratio = 8000 / 40 = 200 rpm/(m/s)
        for (i in 0 until 20) {
            learner.onTelemetrySample(
                carId = "car1",
                gear = 4,
                rpm = 8_000f,
                maxRpm = 12_500f,
                speedMps = 40f,
                throttle = 1.0f,
                brake = 0f,
                clutchNorm = 0f,
                powerW = 450_000f,
                fuelMix = 1,
                ersDeploying = false,
                wheelspinTrimActive = false,
                lockTrimActive = false
            )
        }
        val c = learner.carData("car1")
        assertTrue(c.hasRatio(3))
        assertTrue(c.hasRatio(4))
        assertTrue(c.ratioRpmPerMps[3] > c.ratioRpmPerMps[4])

        c.recordDelayMs(55)
        c.recordDelayMs(80)
        c.recordDelayMs(60)
        assertEquals(60, c.medianDelayMs())
    }

    @Test
    fun autoShifterHonorsGatesManualWinsAndRunsClutchMacroPhases() {
        val shifter = AutoShifter()
        val binds = BindTable.forzaDefaults()
        val engine = PedalEngine()
        val out = GamepadState()
        val store = TunablesStore().apply {
            setValue("autoshift.enabled", true, "test", 100L)
            setValue("clutch.forza_mode", "MANUAL_CLUTCH", "test", 100L)
        }

        // 1. Stationary test shift fires 5-phase macro
        val t = ForzaTelemetry().apply {
            game = GameKind.FORZA_MOTORSPORT
            raceOn = 1
            speed = 0f
            gear = 1
            pitStatus = 1
        }
        assertTrue(shifter.triggerTestShift(t, 1000L, null))
        assertEquals(AutoShifter.MacroPhase.CLUTCH_LEAD, shifter.macroPhase)

        // Advance through CLUTCH_LEAD (20ms) -> SHIFT_HOLD -> WAIT_RELEASE -> COOLDOWN -> IDLE
        shifter.tick(1_025_000_000L, t, true, true, 20, true, "c1", StrategyMode.PUSH, engine, binds, false, false, 500f, 10, false, store.snapshot, out, null)
        assertEquals(AutoShifter.MacroPhase.SHIFT_HOLD, shifter.macroPhase)
        assertTrue((out.buttons and GamepadButtons.BTN_LB) != 0) // clutch held
        assertTrue((out.buttons and GamepadButtons.BTN_B) != 0)  // shift up held

        shifter.tick(1_080_000_000L, t, true, true, 20, true, "c1", StrategyMode.PUSH, engine, binds, false, false, 500f, 10, false, store.snapshot, out, null)
        assertEquals(AutoShifter.MacroPhase.WAIT_RELEASE, shifter.macroPhase)

        // Manual upshift always wins
        shifter.reset()
        t.speed = 45f; t.gear = 3; t.rpm = 12_400f; t.rpmMax = 12_500f; t.accel = 255
        shifter.tick(2_000_000_000L, t, true, true, 20, true, "c1", StrategyMode.PUSH, engine, binds, true, false, 500f, 10, false, store.snapshot, out, null)
        assertEquals("Manual upshift", shifter.lastDecisionText)
    }

    @Test
    fun autoShifter11GAuditDeadBandRangeDampingAndMissedShiftSuspend() {
        val shifter = AutoShifter()
        val binds = BindTable.forzaDefaults()
        val engine = PedalEngine()
        val out = GamepadState()
        val store = TunablesStore().apply {
            setValue("autoshift.enabled", true, "test", 100L)
            setValue("autoshift.audit_enabled", true, "test", 100L)
            setValue("autoshift.audit_pool_size", 4, "test", 100L)
            setValue("autoshift.audit_cooldown_s", 5, "test", 100L)
            setValue("autoshift.confirm_timeout_ms", 120, "test", 100L)
            setValue("autoshift.missed_shift_suspend_rate", 0.25f, "test", 100L)
        }
        val t = ForzaTelemetry().apply {
            game = GameKind.F1
            raceOn = 1
            speed = 50f
            gear = 3
            rpm = 12_400f
            rpmMax = 12_500f
            accel = 255
            power = 400_000f
        }

        // Nudge offset respects range clamp
        shifter.nudgeOffset(5000)
        assertEquals(1500, shifter.sessionOffsetRpm)
        shifter.resetAuditOffset()
        assertEquals(0, shifter.sessionOffsetRpm)

        // Missed shift suspend check: trigger 5+ shifts without gear change
        var ns = 1_000_000_000L
        for (i in 0 until 6) {
            t.gear = 3; t.rpm = 12_450f
            shifter.tick(ns, t, true, true, 15, true, "c1", StrategyMode.PUSH, engine, binds, false, false, 500f, 10, false, store.snapshot, out, null)
            ns += 300_000_000L
            shifter.tick(ns, t, true, true, 15, true, "c1", StrategyMode.PUSH, engine, binds, false, false, 500f, 10, false, store.snapshot, out, null)
            ns += 100_000_000L
        }
        assertEquals(AutoShifter.AuditState.SUSPENDED, shifter.auditState)
    }
}
