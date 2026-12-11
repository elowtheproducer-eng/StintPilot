package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StintTrackerTest {
    private val lapLen = 3000f
    private val speed = 50f
    private val hz = 60f

    /** Synthetic Forza Motorsport stint: fuel 0.06/lap linear, wear 0.04k + 0.004k^2 after k laps. */
    private class Sim(val lapLen: Float, val speed: Float, val hz: Float) {
        val t = ForzaTelemetry()
        var dist = 0f
        var raceT = 0f
        init { t.raceOn = 1; t.game = GameKind.FORZA_MOTORSPORT; t.fuel = 1f }
        fun driveLaps(laps: Float, burn: Float = 0.06f, wearFn: (Float) -> Float) {
            val steps = (laps * lapLen / speed * hz).toInt()
            val startPos = dist / lapLen
            for (i in 0 until steps) {
                dist += speed / hz
                raceT += 1f / hz
                val lapsDone = dist / lapLen
                t.distance = dist
                t.lapNumber = lapsDone.toInt()
                t.curLapS = (lapsDone - lapsDone.toInt()) * lapLen / speed
                t.fuel = (1f - burn * lapsDone).coerceAtLeast(0f)
                val w = wearFn(lapsDone)
                t.wearFL = w; t.wearFR = w * 0.9f; t.wearRL = w * 0.8f; t.wearRR = w * 0.8f
                tracker?.update(t)
            }
        }
        var tracker: StintTracker? = null
    }

    private fun wear(k: Float) = 0.04f * k + 0.004f * k * k

    private fun runStint(laps: Float): Pair<StintTracker, Sim> {
        val tr = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        val sim = Sim(lapLen, speed, hz)
        sim.tracker = tr
        sim.t.curLapS = 0f
        tr.update(sim.t)
        sim.driveLaps(laps, wearFn = ::wear)
        return tr to sim
    }

    @Test fun predictsFuelOutLapAfterAFewLaps() {
        val (tr, _) = runStint(4.5f)
        val f = tr.forecast()
        assertTrue(f.validFuelLaps >= 3)
        // 1.0 fuel, 0.02 reserve, 0.06/lap => 16.3 laps from the start => runs dry on lap 17
        assertEquals(17f, f.fuelOutLap.toFloat(), 1f)
        assertEquals(0.06f * 100f, f.fuelBurnPctPerLap, 0.5f)
    }

    @Test fun predictsTireCliffLapWithAcceleratingWear() {
        val (tr, _) = runStint(5.5f)
        val f = tr.forecast()
        // wear(k) reaches 0.65 (front-most tire = max) at k ~ 8.7 => lap 9
        assertEquals(9f, f.tireCliffLap.toFloat(), 1f)
        assertTrue(f.tireCliffLapsLeft > 2f && f.tireCliffLapsLeft < 5f)
        assertEquals(Limiter.TIRES, f.limiter) // tires go before fuel in this setup
        assertTrue(f.pitByLap in 7..9)
    }

    @Test fun linearModelWouldBeTooOptimistic() {
        // sanity: with the quadratic wear the cliff arrives earlier than a straight-line extrapolation says
        val (tr, _) = runStint(5.5f)
        val f = tr.forecast()
        val linearLaps = (0.65f - 0.0f) / (wear(5f) / 5f)
        assertTrue(f.tireCliffLapsLeft + 5.5f < linearLaps)
    }

    @Test fun tireSaveModeBuysLaps() {
        val (tr, _) = runStint(4.5f)
        val push = tr.forecast(StrategyMode.PUSH)
        val save = tr.forecast(StrategyMode.TIRE_SAVE)
        assertTrue(save.tireCliffLapsLeft > push.tireCliffLapsLeft)
    }

    @Test fun fuelSaveModeBuysFuelLaps() {
        val (tr, _) = runStint(4.5f)
        val push = tr.forecast(StrategyMode.PUSH)
        val save = tr.forecast(StrategyMode.FUEL_SAVE)
        assertTrue(save.fuelLapsLeft > push.fuelLapsLeft)
    }

    @Test fun refuelDoesNotPoisonBurnRate() {
        val tr = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        val sim = Sim(lapLen, speed, hz); sim.tracker = tr
        sim.t.curLapS = 0f; tr.update(sim.t)
        sim.driveLaps(3.5f, wearFn = ::wear)
        val before = tr.forecast().fuelBurnPctPerLap
        // pit: refuel mid-lap 4 (fuel jumps to full)
        sim.t.fuel = 1f
        tr.update(sim.t)
        assertEquals(before, tr.forecast().fuelBurnPctPerLap, 0.01f)
    }

    @Test fun freshTiresStartANewBaseline() {
        val (tr, sim) = runStint(4.5f)
        assertTrue(tr.validTireLaps >= 3)
        sim.t.wearFL = 0f; sim.t.wearFR = 0f; sim.t.wearRL = 0f; sim.t.wearRR = 0f
        tr.update(sim.t)
        assertEquals(0, tr.validTireLaps)
    }

    @Test fun horizonStaysQuiet() {
        val tr = StintTracker(GameProfiles.FORZA_HORIZON)
        val t = ForzaTelemetry(); t.raceOn = 1; t.game = GameKind.FORZA_HORIZON; t.fuel = 0.5f
        tr.update(t)
        val f = tr.forecast()
        assertFalse(f.supportedFuel); assertFalse(f.supportedTires)
        assertEquals(-1, f.fuelOutLap)
    }

    @Test fun sessionRestartResetsStint() {
        val (tr, sim) = runStint(4.5f)
        sim.dist = 0f; sim.t.distance = 0f; sim.t.lapNumber = 0; sim.t.curLapS = 0f; sim.t.fuel = 1f
        sim.t.wearFL = 0f; sim.t.wearFR = 0f; sim.t.wearRL = 0f; sim.t.wearRR = 0f
        tr.update(sim.t)
        assertEquals(0, tr.validFuelLaps)
    }

    @Test fun guardNeedsConfirmationAndOfflineFlag() {
        assertFalse(SessionGuard.assistsAllowed(false, SessionGuard.NET_UNKNOWN))
        assertTrue(SessionGuard.assistsAllowed(true, SessionGuard.NET_UNKNOWN))
        assertTrue(SessionGuard.assistsAllowed(true, SessionGuard.NET_OFFLINE))
        assertFalse(SessionGuard.assistsAllowed(true, SessionGuard.NET_ONLINE))
    }

    @Test fun rewindKeepsFuelAndTireHistoryAndMarksLapUnclean() {
        val events = mutableListOf<String>()
        val tr = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        tr.listener = object : StintListener {
            override fun onLap(summary: LapSummary) {}
            override fun onEvent(text: String) { events += text }
        }
        val sim = Sim(lapLen, speed, hz); sim.tracker = tr
        sim.t.curLapS = 0f; tr.update(sim.t)
        sim.driveLaps(3.5f, wearFn = ::wear)
        val validFuelBefore = tr.validFuelLaps
        val validWearBefore = tr.validTireLaps
        assertTrue(validFuelBefore >= 2)
        assertTrue(validWearBefore >= 2)

        // Simulate rewind mid-lap 4 back to lap 3 with lower distance
        sim.t.rewindCount = 1
        sim.t.lapNumber = 2
        sim.t.distance = 2.5f * lapLen
        sim.t.curLapS = 30f
        tr.update(sim.t)

        assertTrue(events.any { it.contains("rewind_detected") })
        assertFalse(events.any { it.contains("session restart") })
        assertEquals(validFuelBefore, tr.validFuelLaps)
        assertEquals(validWearBefore, tr.validTireLaps)
    }
}
