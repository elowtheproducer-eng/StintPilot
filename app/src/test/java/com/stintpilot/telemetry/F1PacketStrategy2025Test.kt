package com.stintpilot.telemetry

import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.LapSummary
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.StintListener
import com.stintpilot.strategy.StintTracker
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class F1PacketStrategy2025Test {
    private fun f1Header(
        buf: ByteBuffer,
        packetId: Int,
        sessionUid: Long = 123456789L,
        sessionTimeS: Float = 10f,
        frameId: Int = 100,
        playerIdx: Int = 0
    ) {
        buf.putShort(0, 2025.toShort())
        buf.put(6, packetId.toByte())
        buf.putLong(7, sessionUid)
        buf.putFloat(15, sessionTimeS)
        buf.putInt(19, frameId)
        buf.put(27, playerIdx.toByte())
    }

    private fun f1Session(netGame: Int, length: Int = 753): ByteArray {
        val b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 1)
        if (length > 154) b.put(154, netGame.toByte())
        return b.array()
    }

    private fun f1LapData(
        playerIdx: Int = 0,
        lap: Int = 1,
        pos: Int = 5,
        distM: Float = 1000f,
        curLapS: Float = 12.5f,
        lastLapS: Float = 85.2f,
        pitStatus: Int = 0,
        pitStops: Int = 0,
        lapInvalid: Int = 0,
        sessionUid: Long = 123456789L,
        length: Int = 1285
    ): ByteArray {
        val b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 2, sessionUid = sessionUid, playerIdx = playerIdx)
        val base = 29 + playerIdx * 57
        if (base + 57 <= length) {
            b.putInt(base + 0, (lastLapS * 1000f).toInt())
            b.putInt(base + 4, (curLapS * 1000f).toInt())
            b.putFloat(base + 24, distM)
            b.put(base + 32, pos.toByte())
            b.put(base + 33, lap.toByte())
            b.put(base + 34, pitStatus.toByte())
            b.put(base + 35, pitStops.toByte())
            b.put(base + 37, lapInvalid.toByte())
        }
        return b.array()
    }

    private fun f1CarStatus(
        playerIdx: Int = 0,
        fuelInTank: Float = 45f,
        fuelCapacity: Float = 100f,
        fuelLapsLeft: Float = 12.3f,
        maxRpm: Int = 13500,
        idleRpm: Int = 3500,
        compound: Int = 16,
        tyreAge: Int = 4,
        length: Int = 1239
    ): ByteArray {
        val b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 7, playerIdx = playerIdx)
        val base = 29 + playerIdx * 55
        if (base + 55 <= length) {
            b.putFloat(base + 5, fuelInTank)
            b.putFloat(base + 9, fuelCapacity)
            b.putFloat(base + 13, fuelLapsLeft)
            b.putShort(base + 17, maxRpm.toShort())
            b.putShort(base + 19, idleRpm.toShort())
            b.put(base + 25, compound.toByte())
            b.put(base + 27, tyreAge.toByte())
        }
        return b.array()
    }

    private fun f1CarDamage(
        playerIdx: Int = 0,
        wRL: Float = 10f,
        wRR: Float = 12f,
        wFL: Float = 15f,
        wFR: Float = 18f,
        wingFL: Int = 0,
        wingFR: Int = 0,
        rearWing: Int = 0,
        length: Int = 1041
    ): ByteArray {
        val b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 10, playerIdx = playerIdx)
        val base = 29 + playerIdx * 46
        if (base + 16 <= length) {
            b.putFloat(base + 0, wRL)
            b.putFloat(base + 4, wRR)
            b.putFloat(base + 8, wFL)
            b.putFloat(base + 12, wFR)
        }
        if (base + 31 <= length) {
            b.put(base + 28, wingFL.toByte())
            b.put(base + 29, wingFR.toByte())
            b.put(base + 30, rearWing.toByte())
        }
        return b.array()
    }

    @Test
    fun sessionPacketSetsOnlineAndOfflineAndWrongLengthLeavesFlagUntouched() {
        val t = ForzaTelemetry()
        assertEquals(SessionGuard.NET_UNKNOWN, t.netGameFlag)

        val bad = f1Session(1, length = 700)
        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(bad, bad.size, t))
        assertEquals(SessionGuard.NET_UNKNOWN, t.netGameFlag)
        assertTrue((t.f1ParseIssueMask and (1 shl 1)) != 0)

        val offline = f1Session(0)
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(offline, offline.size, t))
        assertEquals(SessionGuard.NET_OFFLINE, t.netGameFlag)

        val online = f1Session(1)
        assertEquals(ForzaPacket.OK, ForzaPacket.parse(online, online.size, t))
        assertEquals(SessionGuard.NET_ONLINE, t.netGameFlag)
    }

    @Test
    fun lapStatusAndDamageParseAtIndexZeroAndTwentyOneAndMerge() {
        for (idx in intArrayOf(0, 21)) {
            val t = ForzaTelemetry()
            val lapPkt = f1LapData(playerIdx = idx, lap = 3, pos = 7, distM = 8400f, curLapS = 41.2f, lastLapS = 88.4f, pitStatus = 1, pitStops = 2, lapInvalid = 1)
            val statusPkt = f1CarStatus(playerIdx = idx, fuelInTank = 30f, fuelCapacity = 100f, fuelLapsLeft = 8.5f, compound = 18, tyreAge = 6)
            val dmgPkt = f1CarDamage(playerIdx = idx, wRL = 12f, wRR = 14f, wFL = 22f, wFR = 24f, wingFL = 15, wingFR = 7, rearWing = 19)

            assertEquals(ForzaPacket.OK, ForzaPacket.parse(lapPkt, lapPkt.size, t))
            assertEquals(ForzaPacket.OK, ForzaPacket.parse(statusPkt, statusPkt.size, t))
            assertEquals(ForzaPacket.OK, ForzaPacket.parse(dmgPkt, dmgPkt.size, t))

            assertEquals(3, t.lapNumber)
            assertEquals(7, t.racePosition)
            assertEquals(8400f, t.distance, 0.1f)
            assertEquals(1, t.pitStatus)
            assertEquals(2, t.pitStops)
            assertEquals(1, t.lapInvalid)
            assertEquals(0.30f, t.fuel, 1e-4f)
            assertEquals(8.5f, t.gameFuelLapsLeft, 1e-3f)
            assertEquals(18, t.tyreCompound)
            assertEquals(6, t.tyreAgeLaps)
            assertEquals(12f, t.wearRL, 1e-4f)
            assertEquals(24f, t.wearFR, 1e-4f)
            assertEquals(15, t.wingDamageFLPct)
            assertEquals(7, t.wingDamageFRPct)
            assertEquals(19, t.rearWingDamagePct)
        }
    }

    @Test
    fun wrongLengthAndOutOfRangeValuesAreRejected() {
        val t = ForzaTelemetry()
        val goodLap = f1LapData(lap = 4, pos = 5)
        val goodStatus = f1CarStatus(fuelInTank = 50f, fuelCapacity = 100f)
        val goodDmg = f1CarDamage(wRL = 20f, wRR = 20f, wFL = 25f, wFR = 25f)
        ForzaPacket.parse(goodLap, goodLap.size, t)
        ForzaPacket.parse(goodStatus, goodStatus.size, t)
        ForzaPacket.parse(goodDmg, goodDmg.size, t)

        // Wrong lengths
        val badLapLen = f1LapData(lap = 9, length = 1200)
        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(badLapLen, badLapLen.size, t))
        assertEquals(4, t.lapNumber)

        // Out-of-range values: lap going backwards, pos=30, fuel=1.5, wear=150
        val backLap = f1LapData(lap = 2, pos = 30)
        ForzaPacket.parse(backLap, backLap.size, t)
        assertEquals(4, t.lapNumber)
        assertEquals(5, t.racePosition)

        val badFuel = f1CarStatus(fuelInTank = 150f, fuelCapacity = 100f)
        ForzaPacket.parse(badFuel, badFuel.size, t)
        assertEquals(0.50f, t.fuel, 1e-4f)

        val badWear = f1CarDamage(wRL = 150f, wRR = 20f, wFL = 25f, wFR = 25f)
        ForzaPacket.parse(badWear, badWear.size, t)
        assertEquals(25f, t.wearFR, 1e-4f)
    }

    @Test
    fun stintTrackerProducesFuelOutAndTireCliffFromF1AndForzaPackets() {
        // 1. F1 25 3 simulated laps + pit signals
        val f1Tracker = StintTracker(GameProfiles.F1)
        val events = ArrayList<String>()
        f1Tracker.listener = object : StintListener {
            override fun onLap(summary: LapSummary) {}
            override fun onEvent(text: String) { events.add(text) }
        }
        val t = ForzaTelemetry()
        var dist = 0f
        for (lap in 1..3) {
            for (step in 0 until 20) {
                val curS = step * 0.5f
                dist += 250f
                val fuelNow = 100f - ((lap - 1) * 4f + step * 0.2f)
                val wearNow = (lap - 1) * 10f + step * 0.5f
                val lp = f1LapData(lap = lap, distM = dist, curLapS = curS, lastLapS = 80f)
                val st = f1CarStatus(fuelInTank = fuelNow, fuelCapacity = 100f, tyreAge = lap - 1)
                val dm = f1CarDamage(wRL = wearNow, wRR = wearNow, wFL = wearNow, wFR = wearNow)
                ForzaPacket.parse(lp, lp.size, t)
                ForzaPacket.parse(st, st.size, t)
                ForzaPacket.parse(dm, dm.size, t)
                f1Tracker.update(t)
            }
        }
        // Cross into lap 4
        val lp4 = f1LapData(lap = 4, distM = dist + 250f, curLapS = 0.5f, lastLapS = 80f)
        ForzaPacket.parse(lp4, lp4.size, t)
        f1Tracker.update(t)

        val fcF1 = f1Tracker.forecast()
        assertTrue(fcF1.fuelOutLap > 4)
        assertTrue(fcF1.tireCliffLap > 4)
        assertTrue(fcF1.fuelBurnPctPerLap > 0f)
        assertTrue(fcF1.tireWearPctPerLap > 0f)

        // Pit stop & new tires via pitStops / tyreAgeLaps / pitStatus
        val pitLp = f1LapData(lap = 4, distM = dist + 500f, curLapS = 10f, pitStatus = 2, pitStops = 1)
        val pitSt = f1CarStatus(fuelInTank = 95f, fuelCapacity = 100f, tyreAge = 0)
        val pitDm = f1CarDamage(wRL = 1f, wRR = 1f, wFL = 1f, wFR = 1f)
        ForzaPacket.parse(pitLp, pitLp.size, t)
        ForzaPacket.parse(pitSt, pitSt.size, t)
        ForzaPacket.parse(pitDm, pitDm.size, t)
        f1Tracker.update(t)
        assertTrue(events.any { it.startsWith("new tires detected") })
        assertTrue(events.any { it.startsWith("refuel detected") })

        // 2. Forza Motorsport (331-byte packet) 3 simulated laps
        val fmTracker = StintTracker(GameProfiles.FORZA_MOTORSPORT)
        val fmT = ForzaTelemetry()
        val buf = ByteBuffer.allocate(331).order(ByteOrder.LITTLE_ENDIAN)
        var fmDist = 0f
        for (lap in 0..3) {
            for (step in 0 until 10) {
                fmDist += 400f
                buf.putInt(0, 1)
                buf.putFloat(40, 40f)
                buf.putFloat(244, 40f)
                buf.putFloat(276, 1f - (lap * 0.05f + step * 0.005f))
                buf.putFloat(280, fmDist)
                buf.putFloat(292, step * 0.5f)
                buf.putFloat(288, 90f)
                buf.putShort(300, lap.toShort())
                val w = lap * 0.08f + step * 0.008f
                buf.putFloat(311, w); buf.putFloat(315, w); buf.putFloat(319, w); buf.putFloat(323, w)
                ForzaPacket.parse(buf.array(), 331, fmT)
                fmTracker.update(fmT)
                if (lap == 3) break
            }
        }
        val fcFm = fmTracker.forecast()
        assertTrue(fcFm.fuelBurnPctPerLap > 0f)
        assertTrue(fcFm.tireWearPctPerLap > 0f)
        assertFalse(fcFm.fuelLapsLeft.isNaN())
    }

    @Test
    fun non2025F1FormatsIgnoreSessionLapStatusAndDamagePackets() {
        val t = ForzaTelemetry()
        val ses24 = f1Session(netGame = 1).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 2024.toShort())
        }
        val lap24 = f1LapData(lap = 4, pos = 3).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 2024.toShort())
        }
        val st24 = f1CarStatus(fuelInTank = 40f, fuelCapacity = 100f).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 2024.toShort())
        }
        val dmg24 = f1CarDamage(wRL = 25f, wRR = 25f, wFL = 25f, wFR = 25f).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(0, 2024.toShort())
        }

        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(ses24, ses24.size, t))
        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(lap24, lap24.size, t))
        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(st24, st24.size, t))
        assertEquals(ForzaPacket.PARTIAL, ForzaPacket.parse(dmg24, dmg24.size, t))

        assertEquals(SessionGuard.NET_UNKNOWN, t.netGameFlag)
        assertEquals(0, t.lapNumber)
        assertEquals(0f, t.fuel, 1e-5f)
        assertEquals(0f, t.wearFL, 1e-5f)
        assertEquals(0, t.f1ParseIssueMask)
    }

    @Test
    fun f1WithoutPitPacketsKeepsFuelAndWearJumpDetection() {
        val tracker = StintTracker(GameProfiles.F1)
        val events = ArrayList<String>()
        tracker.listener = object : StintListener {
            override fun onLap(summary: LapSummary) {}
            override fun onEvent(text: String) { events.add(text) }
        }
        val t = ForzaTelemetry().apply {
            game = GameKind.F1
            raceOn = 1
            lapNumber = 1
            curLapS = 1f
            distance = 100f
            fuel = 0.50f
            wearFL = 45f; wearFR = 45f; wearRL = 45f; wearRR = 45f
            // No F1 2025 pit/lap-packet signals (f1SessionUid == 0, pitStatus == 0, pitStops == 0, tyreAgeLaps == 0)
        }
        tracker.update(t)

        // Fuel jump up (+0.30) and tire wear drop (-0.40) without pitStatus/pitStops must still trigger
        t.distance = 300f
        t.fuel = 0.80f
        t.wearFL = 5f; t.wearFR = 5f; t.wearRL = 5f; t.wearRR = 5f
        tracker.update(t)

        assertTrue(events.any { it.startsWith("refuel detected") })
        assertTrue(events.any { it.startsWith("new tires detected") })
    }

    @Test
    fun dirtThreeLapStintProducesDistanceAndZeroFuelTireSupport() {
        val tracker = StintTracker()
        val laps = ArrayList<LapSummary>()
        tracker.listener = object : StintListener {
            override fun onLap(summary: LapSummary) { laps.add(summary) }
            override fun onEvent(text: String) {}
        }
        val t = ForzaTelemetry()
        val buf = ByteBuffer.allocate(264).order(ByteOrder.LITTLE_ENDIAN)
        var dist = 0f
        for (lap in 0..3) {
            for (step in 0 until 10) {
                dist += 300f
                buf.putFloat(0, (lap * 10 + step + 1).toFloat()) // TotalTime > 0
                buf.putFloat(12, dist)                          // Distance
                buf.putFloat(28, 35f)                           // Speed
                buf.putFloat(144, lap.toFloat())                // Lap
                assertEquals(ForzaPacket.OK, ForzaPacket.parse(buf.array(), 264, t))
                tracker.update(t)
                if (lap == 3) break
            }
        }
        val fc = tracker.forecast()
        assertFalse(fc.supportedFuel)
        assertFalse(fc.supportedTires)
        assertEquals(4, fc.lap)
        assertEquals(3, laps.size)
        assertTrue(laps.all { it.distanceM > 0f && it.counted })
    }

    private fun f1SessionPacket(sessionUid: Long, sessionTimeS: Float, frameId: Int): ByteArray {
        val b = ByteBuffer.allocate(753).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 1, sessionUid = sessionUid, sessionTimeS = sessionTimeS, frameId = frameId)
        return b.array()
    }

    private fun f1LapPacketAt(
        sessionUid: Long,
        sessionTimeS: Float,
        frameId: Int,
        lap: Int,
        distM: Float,
        curLapS: Float
    ): ByteArray {
        val b = ByteBuffer.allocate(1285).order(ByteOrder.LITTLE_ENDIAN)
        f1Header(b, 2, sessionUid = sessionUid, sessionTimeS = sessionTimeS, frameId = frameId, playerIdx = 0)
        val base = 29
        b.putInt(base + 0, 85_000)
        b.putInt(base + 4, (curLapS * 1000f).toInt())
        b.putFloat(base + 24, distM)
        b.put(base + 32, 5.toByte())
        b.put(base + 33, lap.toByte())
        return b.array()
    }

    @Test
    fun f1RewindDetectionMatchesRecordedRewindsAndRejectsOutOfOrderLowerLap() {
        val t = ForzaTelemetry()
        val uid = 99887766L

        // Rewind 1: 100.584 -> 85.983 (first post-rewind packet is non-lap session packet)
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 100.584f, 6474, lap = 2, distM = 5728.7f, curLapS = 20.982f), 1285, t)))
        assertEquals(0, t.rewindCount)
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1SessionPacket(uid, 85.983f, 5591), 753, t)))
        assertEquals(1, t.rewindCount)
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 86.000f, 5592, lap = 2, distM = 4778.7f, curLapS = 6.361f), 1285, t)))
        assertEquals(2, t.lapNumber)

        // Rewind 2: 88.725 -> 85.983
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 88.725f, 5755, lap = 2, distM = 4867.7f, curLapS = 9.144f), 1285, t)))
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1SessionPacket(uid, 85.983f, 5586), 753, t)))
        assertEquals(2, t.rewindCount)
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 86.000f, 5587, lap = 2, distM = 4778.7f, curLapS = 6.361f), 1285, t)))

        assertEquals(0, t.f1ParseIssueMask and 4)

        // Normal -17 ms out-of-order packet with lower lap is NOT a rewind and MUST be rejected
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 297.086f, 18453, lap = 5, distM = 17555.3f, curLapS = 3.149f), 1285, t)))
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 297.069f, 18452, lap = 4, distM = 17099.5f, curLapS = 66.225f), 1285, t)))
        assertEquals(2, t.rewindCount)
        assertEquals(5, t.lapNumber)
        assertTrue((t.f1ParseIssueMask and 4) != 0) // rejected lap is flagged, not applied

        // Rewind 3: 297.086 -> 291.150, lap 5 -> 4
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1SessionPacket(uid, 291.150f, 18093), 753, t)))
        assertEquals(3, t.rewindCount)
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid, 291.167f, 18094, lap = 4, distM = 17099.5f, curLapS = 66.225f), 1285, t)))
        assertEquals(4, t.lapNumber)

        // New sessionUID resets rewindCount
        val uid2 = 11223344L
        assertTrue(ForzaPacket.isUsable(ForzaPacket.parse(f1LapPacketAt(uid2, 10.0f, 100, lap = 1, distM = 500f, curLapS = 10f), 1285, t)))
        assertEquals(0, t.rewindCount)
    }
}
