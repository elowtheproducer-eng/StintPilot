package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StintSessionLogTest {
    private fun row(seq: Long): PacketRow {
        val t = ForzaTelemetry(); t.game = GameKind.FORZA_MOTORSPORT; t.raceOn = 1; t.fuel = 0.5f
        t.lapNumber = 2; t.wearFL = 0.1f; t.ratioFL = -0.2f
        return PacketRow(1000L + seq, 5L + seq, seq, ForzaTelemetryCopy(t), 0.1f, 0f, 1f, 4, StintForecast.EMPTY, 1)
    }

    @Test fun headerAndRowHaveSameColumnCount() {
        val log = StintSessionLog(ByteArrayOutputStream(), ByteArrayOutputStream(), "x")
        val cols = StintSessionLog.PACKET_HEADER.split(',').size
        assertEquals(cols, log.formatPacket(row(1)).split(',').size)
        assertTrue(StintSessionLog.PACKET_HEADER.contains("out_lt,out_rt,out_buttons"))
    }

    @Test fun writesPacketsAndEventsAndCountsThem() {
        val p = ByteArrayOutputStream(); val e = ByteArrayOutputStream()
        val log = StintSessionLog(p, e, "guard=none\nline2")
        log.start()
        log.event("mode=PUSH")
        for (i in 1..50) log.packet(row(i.toLong()))
        log.stop()
        val pk = p.toString("UTF-8").lines().filter { it.isNotBlank() }
        assertEquals(51, pk.size) // header + 50
        val ev = e.toString("UTF-8")
        assertTrue(ev.contains("# guard=none"))
        assertTrue(ev.contains("mode=PUSH"))
        assertTrue(ev.contains("log closing packets_written=50 packets_dropped=0"))
    }

    @Test fun trackerReportsLapsAndPitEventsToListener() {
        val tr = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        val events = ArrayList<String>(); var laps = 0
        tr.listener = object : StintListener {
            override fun onLap(summary: LapSummary) { laps++ }
            override fun onEvent(text: String) { events.add(text) }
        }
        val t = ForzaTelemetry(); t.raceOn = 1; t.game = GameKind.FORZA_MOTORSPORT; t.fuel = 1f
        var d = 0f
        for (lap in 0..2) for (i in 0 until 600) {
            d += 5f; t.distance = d; t.lapNumber = lap; t.curLapS = i / 10f
            t.fuel = 1f - 0.05f * (d / 3000f); tr.update(t)
        }
        t.fuel = 1f; tr.update(t) // refuel
        assertTrue(laps >= 2)
        assertTrue(events.any { it.startsWith("refuel") })
    }

    @Test fun hubPublishesAtMostTenHertz() {
        val hub = StintHub(); val tr = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        hub.publishIfDue(tr, 1_000_000_000L)
        val a = hub.forecast
        hub.mode = StrategyMode.FUEL_SAVE
        hub.publishIfDue(tr, 1_010_000_000L) // 10 ms later: skipped
        assertTrue(hub.forecast === a)
        hub.publishIfDue(tr, 1_200_000_000L)
        assertEquals(StrategyMode.FUEL_SAVE, hub.forecast.mode)
    }

    @Test fun eventNeverBlocksWhenQueueIsFull() {
        val log = StintSessionLog(ByteArrayOutputStream(), ByteArrayOutputStream(), "x")
        // Fill the queue completely without starting the writer thread
        for (i in 1..StintSessionLog.QUEUE) log.packet(row(i.toLong()))
        val startNs = System.nanoTime()
        log.event("mode=PUSH")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("event() blocked for ${elapsedMs}ms", elapsedMs < 15L)
    }

    @Test fun fullRingDropsAndCountsAndHeaderIncludesV2Columns() {
        val log = StintSessionLog(ByteArrayOutputStream(), ByteArrayOutputStream(), "x")
        assertTrue(StintSessionLog.PACKET_HEADER.contains("game_time_ms,frame_id,latency_ms,queue_growth_ms,data_age_ok,assist_enabled,brake_cap"))
        assertTrue(StintSessionLog.PACKET_HEADER.contains("pit_status,pit_stops,tyre_age,tyre_compound,game_fuel_laps"))

        for (i in 1..StintSessionLog.QUEUE + 25) {
            log.packet(row(i.toLong()))
        }
        assertEquals(25L, log.packetsDropped)
    }
}
