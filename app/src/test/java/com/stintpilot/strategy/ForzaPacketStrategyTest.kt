package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaPacket
import com.stintpilot.telemetry.ForzaTelemetry
import com.stintpilot.telemetry.GameKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class ForzaPacketStrategyTest {
    private fun fm2023Packet(): ByteArray {
        val b = ByteBuffer.allocate(331).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 1)
        b.putFloat(32, 0f); b.putFloat(40, 40f)           // velocity z
        b.putFloat(244, 40f)                              // speed (Motorsport offset)
        b.putFloat(84, -0.3f); b.putFloat(88, -0.25f)      // front slip ratios
        b.putFloat(276, 0.62f)                            // fuel
        b.putFloat(280, 1234f)                            // distance
        b.putShort(300, 4.toShort())                      // lap number
        b.put(302, 3.toByte())                            // position
        b.putFloat(311, 0.12f); b.putFloat(315, 0.14f); b.putFloat(319, 0.2f); b.putFloat(323, 0.19f)
        b.putInt(327, 77)
        return b.array()
    }

    @Test fun parsesFuelLapWearAndSlipRatio() {
        val buf = fm2023Packet()
        val t = ForzaTelemetry()
        val r = ForzaPacket.parse(buf, buf.size, t)
        assertEquals(ForzaPacket.OK, r)
        assertEquals(GameKind.FORZA_MOTORSPORT, t.game)
        assertEquals(0.62f, t.fuel, 1e-6f)
        assertEquals(1234f, t.distance, 1e-3f)
        assertEquals(4, t.lapNumber)
        assertEquals(3, t.racePosition)
        assertEquals(-0.3f, t.ratioFL, 1e-6f)
        assertEquals(0.2f, t.wearRL, 1e-6f)
        assertEquals(77, t.trackOrdinal)
    }

    @Test fun horizonLayoutShiftsDashFieldsByTwelve() {
        val b = ByteBuffer.allocate(324).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 1)
        b.putFloat(40, 30f); b.putFloat(256, 30f)          // speed at Horizon offset
        b.putFloat(288, 0.5f)                              // fuel at 276 + 12
        b.putShort(312, 2.toShort())                       // lap at 300 + 12
        val t = ForzaTelemetry()
        ForzaPacket.parse(b.array(), 324, t)
        assertEquals(GameKind.FORZA_HORIZON, t.game)
        assertEquals(0.5f, t.fuel, 1e-6f)
        assertEquals(2, t.lapNumber)
        assertEquals(0f, t.wearFL, 0f)
    }
}
