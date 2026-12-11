package com.stintpilot.telemetry

import com.stintpilot.assist.AssistTuning
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.StintHub
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryReceiverTest {
    private fun f1Motion2025(vz: Float = 50f): ByteArray {
        val b = ByteBuffer.allocate(1349).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2025.toShort())
        b.put(6, 0.toByte())
        b.putFloat(15, 10.5f)
        b.put(27, 0.toByte())
        val base = 29
        b.putFloat(base + 20, vz)
        b.putShort(base + 28, 32767.toShort())
        b.putShort(base + 30, 32767.toShort())
        return b.array()
    }

    private fun f1CarTelemetry2025(kmh: Int = 180, brake: Float = 0.8f): ByteArray {
        val b = ByteBuffer.allocate(1352).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2025.toShort())
        b.put(6, 6.toByte())
        b.putFloat(15, 10.5f)
        b.put(27, 0.toByte())
        val base = 29
        b.putShort(base, kmh.toShort())
        b.putFloat(base + 10, brake)
        return b.array()
    }

    private fun f1Session2025(netGame: Int): ByteArray {
        val b = ByteBuffer.allocate(753).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0, 2025.toShort())
        b.put(6, 1.toByte())
        b.putFloat(15, 10.5f)
        b.put(154, netGame.toByte())
        return b.array()
    }

    @Test
    fun recvBufferIs64Kb() {
        assertEquals(65536, TelemetryReceiver.RECV_BUF_BYTES)
    }

    @Test
    fun drainingMergesF1SubPacketsInOrderAndPublishesOnce() {
        val clock = 1_000_000_000L
        val rx = TelemetryReceiver { clock }
        val hub = StintHub()
        rx.stintHub = hub

        val motion = f1Motion2025(vz = 50f)
        val telem = f1CarTelemetry2025(kmh = 180, brake = 0.8f)
        val session = f1Session2025(netGame = 0)

        rx.injectBatchForTest(
            packets = listOf(
                motion to motion.size,
                telem to telem.size,
                session to session.size
            ),
            localPort = 20777,
            senderHost = "192.168.1.25",
            nowNs = clock
        )

        val lat = rx.latest
        assertEquals(1L, lat.seq) // published once for the whole batch
        assertEquals(3, rx.drainedPerWake)
        assertEquals(3, rx.maxDrain)
        assertEquals(GameKind.F1, lat.game)
        assertEquals(50f, lat.speed, 0.5f)
        assertEquals((0.8f * 255f).toInt(), lat.brake)
        assertEquals(SessionGuard.NET_OFFLINE, hub.gameNetFlag)
        assertNull(rx.lastSenderBroadcast)
    }

    @Test
    fun probeShutdownFollowsThreeSecondTimingRule() {
        var clock = 1_000_000_000L
        val rx = TelemetryReceiver { clock }
        val motion = f1Motion2025()

        rx.injectBatchForTest(
            packets = listOf(motion to motion.size),
            localPort = 20777,
            senderHost = "192.168.1.255",
            nowNs = clock,
            isBroadcast = true
        )
        assertEquals(true, rx.lastSenderBroadcast)
        assertEquals(20777, rx.lastExternalPort)

        // 2.5 s later: probes must still be active
        clock += 2_500_000_000L
        rx.checkProbeShutdown(clock)
        assertFalse(rx.probesStoppedAfterArrival)

        // 3.1 s after first packet: probe shutdown triggers
        clock += 600_000_000L
        rx.checkProbeShutdown(clock)
        assertTrue(rx.probesStoppedAfterArrival)
        assertEquals(20777, rx.lastExternalPort)
    }

    @Test
    fun keptProbePortKeepsReceivingAfterShutdownAndRestartWorks() {
        val rx = TelemetryReceiver()
        rx.start(AssistTuning.DEFAULT_PORT)
        try {
            // Wait briefly for primary + probes to bind
            Thread.sleep(150L)
            val probePort = 20777
            val motion = f1Motion2025(vz = 42f)
            val lo = InetAddress.getByName("127.0.0.1")

            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(motion, motion.size, lo, probePort))
            }
            // Wait > 3.1 s so probe shutdown promotes probePort and closes primary + other probes
            Thread.sleep(3300L)
            assertTrue(rx.probesStoppedAfterArrival)
            val seqAfterPromotion = rx.latest.seq
            assertTrue(seqAfterPromotion >= 1L)

            // Kept probe must STILL be alive and receiving on probePort!
            val motion2 = f1Motion2025(vz = 68f)
            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(motion2, motion2.size, lo, probePort))
            }
            Thread.sleep(150L)
            assertTrue(rx.latest.seq > seqAfterPromotion)
            assertEquals(68f, rx.latest.speed, 0.5f)

            // restart() and stop()/start(port) must continue to work cleanly
            rx.restart()
            Thread.sleep(150L)
            val seqBeforeRestartSend = rx.latest.seq
            val motion3 = f1Motion2025(vz = 75f)
            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(motion3, motion3.size, lo, probePort))
            }
            Thread.sleep(150L)
            assertTrue(rx.latest.seq > seqBeforeRestartSend)

            rx.stop()
            rx.start(AssistTuning.DEFAULT_PORT)
            Thread.sleep(150L)
            val seqBeforeStartSend = rx.latest.seq
            val motion4 = f1Motion2025(vz = 82f)
            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(motion4, motion4.size, lo, AssistTuning.DEFAULT_PORT))
            }
            Thread.sleep(150L)
            assertTrue(rx.latest.seq > seqBeforeStartSend)
        } finally {
            rx.stop()
        }
    }

    @Test
    fun selfTestPacketMixedWithGamePacketInSameBatchIsIgnoredPerPacket() {
        val clock = 1_000_000_000L
        val rx = TelemetryReceiver { clock }
        rx.setSelfPortForTest(54321)

        val gameMotion = f1Motion2025(vz = 55f)
        val selfMotion = f1Motion2025(vz = 99f)

        rx.injectBatchForTest(
            packets = listOf(gameMotion to gameMotion.size),
            localPort = 20777,
            senderHost = "192.168.1.50",
            senderPort = 20777,
            nowNs = clock
        )
        rx.injectBatchForTest(
            packets = listOf(selfMotion to selfMotion.size),
            localPort = 20777,
            senderHost = "127.0.0.1",
            senderPort = 54321,
            nowNs = clock
        )

        assertEquals(1L, rx.latest.seq)
        assertEquals(55f, rx.latest.speed, 0.5f)
        assertEquals("192.168.1.50:20777", rx.lastExternalSender)
        assertNull(rx.lastSenderBroadcast)
    }
}
