package com.stintpilot.strategy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudModelTest {
    private fun fc(
        fuelLaps: Float = 10f, tireLaps: Float = 10f, lap: Int = 3, pitBy: Int = -1,
        fuel: Boolean = true, tires: Boolean = true, limiter: Limiter = Limiter.NONE, conf: Float = 0.5f
    ) = StintForecast.EMPTY.copy(
        supportedFuel = fuel, supportedTires = tires, lap = lap, fuelLapsLeft = fuelLaps,
        tireCliffLapsLeft = tireLaps, pitByLap = pitBy, limiter = limiter, confidence = conf,
        fuelPct = 60f, fuelBurnPctPerLap = 5f, fuelOutLap = 15, tireWorstPct = 30f, tireWearPctPerLap = 3f,
        tireCliffLap = 14
    )

    @Test
    fun emptyForecastWaitsForTelemetry() {
        val r = HudModel.readout(StintForecast.EMPTY)
        assertFalse(r.hasData)
        assertEquals("WAITING FOR TELEMETRY", r.headline)
        assertEquals(Urgency.NONE, r.headlineUrgency)
        assertEquals("-", r.fuel.value)
        assertEquals("-", r.tires.value)
        assertEquals("-", r.pit.value)
    }

    @Test
    fun healthyStintIsOk() {
        val r = HudModel.readout(fc(fuelLaps = 9.4f, tireLaps = 8.2f, pitBy = 12))
        assertEquals("STINT OK", r.headline)
        assertEquals(Urgency.OK, r.headlineUrgency)
        assertEquals("9.4 laps", r.fuel.value)
        assertEquals("8.2 laps", r.tires.value)
        assertEquals("LAP 12", r.pit.value)
        assertEquals(50, r.confidencePct)
    }

    @Test
    fun thresholdsMatchTheVoiceCallouts() {
        assertEquals(Urgency.CRITICAL, HudModel.fuelUrgency(fc(fuelLaps = HudModel.FUEL_CRITICAL_LAPS)))
        assertEquals(Urgency.WATCH, HudModel.fuelUrgency(fc(fuelLaps = HudModel.FUEL_CRITICAL_LAPS + 0.1f)))
        assertEquals(Urgency.WATCH, HudModel.fuelUrgency(fc(fuelLaps = HudModel.FUEL_WATCH_LAPS)))
        assertEquals(Urgency.OK, HudModel.fuelUrgency(fc(fuelLaps = HudModel.FUEL_WATCH_LAPS + 0.1f)))
        assertEquals(Urgency.CRITICAL, HudModel.tireUrgency(fc(tireLaps = HudModel.TIRE_CRITICAL_LAPS)))
        assertEquals(Urgency.WATCH, HudModel.tireUrgency(fc(tireLaps = HudModel.TIRE_WATCH_LAPS)))
        assertEquals(Urgency.OK, HudModel.tireUrgency(fc(tireLaps = HudModel.TIRE_WATCH_LAPS + 0.1f)))
    }

    @Test
    fun unsupportedOrUnknownIsNeutralNotRed() {
        assertEquals(Urgency.NONE, HudModel.fuelUrgency(fc(fuelLaps = Float.NaN)))
        assertEquals(Urgency.NONE, HudModel.fuelUrgency(fc(fuel = false, fuelLaps = 0f)))
        assertEquals(Urgency.NONE, HudModel.tireUrgency(fc(tires = false, tireLaps = 0f)))
        val r = HudModel.readout(fc(fuel = false, fuelLaps = Float.NaN))
        assertEquals("-", r.fuel.value)
        assertEquals("not reported", r.fuel.detail)
    }

    @Test
    fun boxThisLapWinsOverEverything() {
        val f = fc(fuelLaps = 1f, tireLaps = 0.5f, lap = 12, pitBy = 12)
        assertTrue(HudModel.boxNow(f))
        val r = HudModel.readout(f)
        assertEquals("BOX THIS LAP", r.headline)
        assertEquals(Urgency.CRITICAL, r.headlineUrgency)
        assertEquals("box this lap", r.pit.detail)
        assertFalse(HudModel.boxNow(fc(lap = 11, pitBy = 12)))
        assertFalse(HudModel.boxNow(fc(lap = 20, pitBy = -1)))
    }

    @Test
    fun headlinePriorityFuelThenTiresThenWatchThenPit() {
        assertEquals("FUEL LOW", HudModel.readout(fc(fuelLaps = 1.5f, tireLaps = 0.5f)).headline)
        assertEquals("TIRES AT THE CLIFF", HudModel.readout(fc(tireLaps = 0.5f)).headline)
        assertEquals("WATCH FUEL", HudModel.readout(fc(fuelLaps = 3f, tireLaps = 2f)).headline)
        assertEquals("WATCH TIRES", HudModel.readout(fc(tireLaps = 2.5f)).headline)
        val next = HudModel.readout(fc(lap = 11, pitBy = 12))
        assertEquals("PIT WINDOW NEXT LAP", next.headline)
        assertEquals(Urgency.WATCH, next.headlineUrgency)
    }

    @Test
    fun pastTheCliffShowsPastCliff() {
        val r = HudModel.readout(fc(tireLaps = 0f))
        assertEquals("PAST CLIFF", r.tires.value)
        assertEquals(Urgency.CRITICAL, r.tires.urgency)
    }

    @Test
    fun limiterAndConfidenceText() {
        assertEquals("Limited by fuel", HudModel.readout(fc(limiter = Limiter.FUEL)).limiterText)
        assertEquals("Limited by tires", HudModel.readout(fc(limiter = Limiter.TIRES)).limiterText)
        assertEquals("No limiter yet", HudModel.readout(fc()).limiterText)
        assertEquals(100, HudModel.readout(fc(conf = 3f)).confidencePct)
        assertEquals(0, HudModel.readout(fc(conf = -1f)).confidencePct)
    }

    @Test
    fun guardBannerFollowsSessionGuard() {
        val ok = HudModel.guardBanner(SessionGuard.check(true, SessionGuard.NET_OFFLINE))
        assertTrue(ok.assistsOn); assertTrue(ok.canConfirm)
        val unconfirmed = HudModel.guardBanner(SessionGuard.check(false, SessionGuard.NET_UNKNOWN))
        assertFalse(unconfirmed.assistsOn); assertTrue(unconfirmed.canConfirm)
        val online = HudModel.guardBanner(SessionGuard.check(true, SessionGuard.NET_ONLINE))
        assertFalse(online.assistsOn); assertFalse(online.canConfirm)
    }

    @Test
    fun modeCardsCoverEveryModeOnceInOrder() {
        assertEquals(StrategyMode.values().toList(), HudModel.modeCards.map { it.mode })
    }
}
