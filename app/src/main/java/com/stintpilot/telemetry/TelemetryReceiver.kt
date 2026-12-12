package com.stintpilot.telemetry

import com.stintpilot.assist.AssistTuning
import com.stintpilot.strategy.SessionGuard
import com.stintpilot.strategy.StintHub
import com.stintpilot.strategy.F1EventDecoder
import com.stintpilot.strategy.F1GameEvent
import com.stintpilot.strategy.StintSessionLog
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.StandardProtocolFamily
import java.nio.ByteBuffer
import java.nio.channels.ClosedSelectorException
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.util.concurrent.CopyOnWriteArrayList

enum class ReceiverState { STOPPED, STARTING, LISTENING, ERROR }

internal data class DrainedPacket(
    val data: ByteArray,
    val len: Int,
    val from: InetAddress?,
    val fromPort: Int
)

/**
 * Listens for racing game "Data Out" UDP telemetry packets using a non-blocking [Selector]
 * drain with a zero-allocation hot path, and publishes each usable batch into a ring of
 * preallocated [ForzaTelemetry] buffers with a single volatile swap.
 * The input thread only ever reads [latest]; it never blocks on this class.
 */
class TelemetryReceiver(
    private val clockNs: () -> Long = System::nanoTime
) {
    companion object {
        private const val BUFFER_COUNT = 4
        const val RECV_BUF_BYTES = 1 shl 16 // 64 KB
        private const val PACKET_BUF_BYTES = 4096
        private const val MAX_DRAIN_PER_WAKE = 64
        private const val SOCKET_TIMEOUT_MS = 200
        private const val PROBE_TIMEOUT_MS = 500
        private const val LIVE_WINDOW_NS = 1_000_000_000L
        private const val JOIN_MS = 800L
        private const val PROBE_JOIN_MS = 100L
        private const val SAMPLE_INTERVAL_NS = 500_000_000L
        const val PROBE_SHUTDOWN_DELAY_NS = 3_000_000_000L // 3 s
        private const val HEX_BYTES = 24
        private const val F1_WANTED_PACKET_MASK =
            (1 shl 0) or (1 shl 1) or (1 shl 2) or (1 shl 3) or (1 shl 6) or (1 shl 7) or (1 shl 10) or (1 shl 11) or (1 shl 12) or (1 shl 13) or (1 shl 15)
        private val WILDCARD_IPV4: InetAddress = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
        private val IPV4_REGEX = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        @JvmField @Volatile var listenOnExtraPorts: Boolean = true

        @JvmField val PROBE_PORTS: IntArray = intArrayOf(
            20440, 20777, 20778, 5606, 9999, 8888, 8000, 7777, 6000, 5555, 5400, 4444, 1234, 12345, 10000, 4843, 9000, 30000, 50000
        )
    }

    private val buffers = Array(BUFFER_COUNT) { ForzaTelemetry() }

    @Volatile var latest: ForzaTelemetry = buffers[0]
        private set
    @Volatile var state: ReceiverState = ReceiverState.STOPPED
        private set
    @Volatile var errorMessage: String = ""
        private set
    @Volatile var port: Int = 0
        private set
    @Volatile var packetsPerSec: Int = 0
        private set
    @Volatile var lastPacketNs: Long = 0L
        private set
    @Volatile var lastLength: Int = 0
        private set
    @Volatile var acceptedCount: Long = 0L
        private set
    @Volatile var rejectedCount: Long = 0L
        private set
    @Volatile var lastRejectReason: String = ""
        private set
    @Volatile var receivedCount: Long = 0L
        private set
    @Volatile var externalCount: Long = 0L
        private set
    @Volatile var lastSender: String = ""
        private set
    @Volatile var lastExternalSender: String = ""
        private set
    /** null when broadcast vs unicast cannot be determined from the socket's source address. */
    @Volatile var lastSenderBroadcast: Boolean? = null
        private set
    @Volatile var lastExternalLength: Int = 0
        private set
    @Volatile var lastExternalPort: Int = 0
        private set
    @Volatile var lastHeadHex: String = ""
        private set
    @Volatile var boundTo: String = ""
        private set
    @Volatile var probePortsBound: Int = 0
        private set
    @Volatile var selfTestResult: String = ""
        private set
    @Volatile var drainedPerWake: Int = 0
        private set
    @Volatile var maxDrain: Int = 0
        private set

    @JvmField val f1PacketRates = IntArray(16)
    private val f1WindowCounts = IntArray(16)
    private val f1HexCaptured = IntArray(16)

    @Volatile var bindIp: String = ""
        private set

    @Volatile var stintHub: StintHub? = null
    @Volatile var stintLog: StintSessionLog? = null
    @Volatile var onF1Event: ((F1GameEvent) -> Unit)? = null

    @Volatile private var selfPort: Int = 0
    private var worker: Worker? = null
    private val probes = CopyOnWriteArrayList<Worker>()

    private val rxLock = Any()
    private var nextIdx = 0
    private var seq = 0L
    private var windowStartNs = clockNs()
    private var windowCount = 0
    private var lastSenderNs = 0L
    private var lastSampleNs = 0L
    private var firstExternalNs = 0L
    @Volatile var probesStoppedAfterArrival: Boolean = false
        private set

    // Preallocated per-batch scratch fields guarded by rxLock (zero per-packet heap allocation).
    private var batchOut: ForzaTelemetry = buffers[0]
    private var batchBaseLoaded = false
    private var batchAnyUsable = false
    private var batchExtAdded = 0
    private var batchSelfAdded = 0

    fun boundProbePorts(): List<Int> = probes.filter { it.bound && it.alive }.map { it.workerPort }

    fun isLive(nowNs: Long): Boolean {
        val last = lastPacketNs
        return state == ReceiverState.LISTENING && last != 0L && (nowNs - last) in 0..LIVE_WINDOW_NS
    }

    @Synchronized
    fun start(newPort: Int) {
        val running = worker
        if (running != null && running.alive && port == newPort &&
            (state == ReceiverState.LISTENING || state == ReceiverState.STARTING)
        ) return

        stopInternal()
        port = newPort
        resetStats()
        if (!AssistTuning.isPortAllowed(newPort)) {
            state = ReceiverState.ERROR
            errorMessage = if (newPort in AssistTuning.RESERVED_PORT_FIRST..AssistTuning.RESERVED_PORT_LAST) {
                "Port $newPort is reserved by the game (5200-5300)"
            } else {
                "Port must be ${AssistTuning.MIN_PORT}-${AssistTuning.MAX_PORT}"
            }
            return
        }
        state = ReceiverState.STARTING
        errorMessage = ""
        val w = Worker(newPort, primary = true, owner = null)
        worker = w
        val t = Thread(w, "forza-telemetry")
        t.isDaemon = true
        w.thread = t
        t.start()
    }

    fun selfTest(localIps: List<String>) {
        val p = port
        if (state != ReceiverState.LISTENING) {
            selfTestResult = "Receiver is $state, nothing to test"
            return
        }
        selfTestResult = "testing..."
        val payload = ByteArray(ForzaOffsets.PACKET_LENGTH)
        val sb = StringBuilder()
        try {
            DatagramSocket().use { s ->
                selfPort = s.localPort
                val targets = (listOf("127.0.0.1") + localIps).distinct()
                for (target in targets) {
                    val before = receivedCount
                    val ok = try {
                        s.send(DatagramPacket(payload, payload.size, InetAddress.getByName(target), p))
                        val end = clockNs() + 400_000_000L
                        while (receivedCount == before && clockNs() < end) Thread.sleep(10)
                        receivedCount > before
                    } catch (e: Exception) {
                        false
                    }
                    sb.append(target).append(if (ok) ": OK  " else ": NO  ")
                }
            }
        } catch (e: Exception) {
            sb.append("error: ").append(e.message)
        } finally {
            selfPort = 0
        }
        selfTestResult = sb.toString().trim()
    }

    @Synchronized
    fun configure(newPort: Int, newBindIp: String) {
        val b = newBindIp.trim()
        if (b != bindIp) {
            bindIp = b
            stopInternal()
            state = ReceiverState.STOPPED
        }
        start(newPort)
    }

    @Synchronized
    fun stop() {
        stopInternal()
        state = ReceiverState.STOPPED
    }

    @Synchronized
    fun restart() {
        val p = port
        if (p == 0) return
        stopInternal()
        state = ReceiverState.STOPPED
        start(p)
    }

    private fun stopInternal() {
        val w = worker
        worker = null
        if (w != null) {
            w.alive = false
            runCatching { w.selector?.wakeup() }
            runCatching { w.selector?.close() }
            runCatching { w.socket?.close() }
            runCatching { w.channel?.close() }
        }
        val ps = probes.toList()
        probes.clear()
        for (pw in ps) {
            pw.alive = false
            runCatching { pw.selector?.wakeup() }
            runCatching { pw.selector?.close() }
            runCatching { pw.socket?.close() }
            runCatching { pw.channel?.close() }
        }
        for (pw in ps) {
            val t = pw.thread
            if (t != null && t !== Thread.currentThread()) runCatching { t.join(PROBE_JOIN_MS) }
        }
        val t = w?.thread
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(JOIN_MS) }
        }
        probePortsBound = 0
    }

    private fun resetStats() {
        synchronized(rxLock) {
            packetsPerSec = 0
            lastPacketNs = 0L
            lastLength = 0
            acceptedCount = 0L
            rejectedCount = 0L
            lastRejectReason = ""
            receivedCount = 0L
            externalCount = 0L
            lastSender = ""
            lastExternalSender = ""
            lastSenderBroadcast = null
            lastExternalLength = 0
            lastExternalPort = 0
            lastHeadHex = ""
            boundTo = ""
            probePortsBound = 0
            drainedPerWake = 0
            maxDrain = 0
            f1PacketRates.fill(0)
            f1WindowCounts.fill(0)
            f1HexCaptured.fill(0)
            windowStartNs = clockNs()
            windowCount = 0
            lastSenderNs = 0L
            lastSampleNs = 0L
            firstExternalNs = 0L
            probesStoppedAfterArrival = false
        }
    }

    fun rollWindow(nowNs: Long = clockNs()) {
        synchronized(rxLock) {
            val elapsed = nowNs - windowStartNs
            if (elapsed >= 1_000_000_000L) {
                packetsPerSec = ((windowCount * 1_000_000_000L + elapsed / 2) / elapsed).toInt()
                windowCount = 0
                for (i in 0 until 16) {
                    f1PacketRates[i] = ((f1WindowCounts[i] * 1_000_000_000L + elapsed / 2) / elapsed).toInt()
                    f1WindowCounts[i] = 0
                }
                windowStartNs = nowNs
            }
        }
        checkProbeShutdown(nowNs)
    }

    /**
     * Stops extra probe sockets 3 s after the first external packet arrives on a port.
     * If traffic arrived on a probe port, promotes that probe to [worker] and detaches its
     * [Worker.owner] reference BEFORE stopping the old primary worker so the kept listener stays alive.
     */
    @Synchronized
    fun checkProbeShutdown(nowNs: Long = clockNs()) {
        val firstNs: Long
        val keepPort: Int
        synchronized(rxLock) {
            if (probesStoppedAfterArrival) return
            firstNs = firstExternalNs
            keepPort = lastExternalPort
            if (firstNs == 0L || keepPort == 0) return
            if (nowNs - firstNs < PROBE_SHUTDOWN_DELAY_NS) return
            probesStoppedAfterArrival = true
        }

        val oldPrimary = worker
        val keptProbe = probes.firstOrNull { it.workerPort == keepPort && it.alive }
        if (oldPrimary != null && oldPrimary.workerPort != keepPort && keptProbe != null) {
            // Promote keptProbe before stopping oldPrimary so keptProbe.running() never sees owner.alive == false
            keptProbe.owner = null
            keptProbe.primary = true
            keptProbe.isWindowOwner = true
            worker = keptProbe
            probes.remove(keptProbe)
            boundTo = "0.0.0.0:$keepPort"
            oldPrimary.alive = false
            runCatching { oldPrimary.selector?.wakeup() }
            runCatching { oldPrimary.selector?.close() }
            runCatching { oldPrimary.socket?.close() }
            runCatching { oldPrimary.channel?.close() }
        }

        val toStop = ArrayList<Worker>()
        for (pw in probes) {
            if (pw.workerPort != keepPort) {
                pw.alive = false
                runCatching { pw.selector?.wakeup() }
                runCatching { pw.selector?.close() }
                runCatching { pw.socket?.close() }
                runCatching { pw.channel?.close() }
                toStop.add(pw)
            } else {
                pw.isWindowOwner = true
            }
        }
        probes.removeAll(toStop.toSet())
        probePortsBound = probes.count { it.bound && it.alive }
    }

    private fun isOwnSelfTest(from: InetAddress?, fromPort: Int): Boolean {
        val sp = selfPort
        if (sp == 0 || fromPort != sp) return false
        if (from == null || from.isLoopbackAddress) return true
        return try {
            NetworkInterface.getByInetAddress(from) != null
        } catch (_: Exception) {
            false
        }
    }

    private fun beginBatchLocked() {
        batchOut = buffers[nextIdx]
        batchBaseLoaded = false
        batchAnyUsable = false
        batchExtAdded = 0
        batchSelfAdded = 0
    }

    private fun processPacketLocked(
        buf: ByteArray,
        len: Int,
        from: InetAddress?,
        fromPort: Int,
        localPort: Int,
        nowNs: Long,
        broadcastOverride: Boolean?
    ) {
        if (nowNs - lastSenderNs > SAMPLE_INTERVAL_NS) {
            lastSenderNs = nowNs
            lastSender = "${from?.hostAddress}:$fromPort"
        }
        if (isOwnSelfTest(from, fromPort)) {
            batchSelfAdded++
            return
        }

        if (firstExternalNs == 0L) {
            firstExternalNs = nowNs
        }
        lastExternalPort = localPort
        lastSenderBroadcast = broadcastOverride

        batchExtAdded++
        lastLength = len
        lastExternalLength = len
        if (nowNs - lastSampleNs > SAMPLE_INTERVAL_NS) {
            lastSampleNs = nowNs
            lastExternalSender = "${from?.hostAddress}:$fromPort"
            lastHeadHex = hexHead(buf, len)
        }

        val isF1 = ForzaPacket.isF1Packet(buf, len)
        if (!batchBaseLoaded && isF1 && latest.game == GameKind.F1) {
            batchOut.copyFrom(latest)
            batchBaseLoaded = true
        }
        if (isF1) {
            val pktId = ForzaPacket.f1PacketId(buf, len)
            if (pktId in 0..15) {
                f1WindowCounts[pktId]++
                if (f1HexCaptured[pktId] < 3) {
                    f1HexCaptured[pktId]++
                    stintLog?.offerHexCapture(pktId, buf, len)
                }
                stintLog?.offerRawPacket(pktId, buf, len)
                if (pktId == 3) {
                    F1EventDecoder.decode(buf, len)?.let { ev ->
                        onF1Event?.invoke(ev)
                    }
                }
                if ((F1_WANTED_PACKET_MASK and (1 shl pktId)) == 0) {
                    return
                }
            }
        } else {
            stintLog?.offerRawPacket(-1, buf, len)
        }

        val result = ForzaPacket.parse(buf, len, batchOut)
        if (ForzaPacket.isUsable(result)) {
            batchAnyUsable = true
            batchBaseLoaded = true
            windowCount++
            acceptedCount++
        } else {
            lastRejectReason = ForzaPacket.reasonText(result) + " (len $len)"
            rejectedCount++
        }
    }

    private fun finishBatchLocked(nowNs: Long) {
        receivedCount += batchSelfAdded + batchExtAdded
        externalCount += batchExtAdded
        if (batchExtAdded > 0) {
            drainedPerWake = batchExtAdded
            if (batchExtAdded > maxDrain) maxDrain = batchExtAdded
        }

        if (batchAnyUsable) {
            seq++
            batchOut.rxNs = nowNs
            batchOut.seq = seq
            latest = batchOut
            nextIdx = (nextIdx + 1) % BUFFER_COUNT
            lastPacketNs = nowNs
            if (batchOut.netGameFlag != SessionGuard.NET_UNKNOWN) {
                stintHub?.gameNetFlag = batchOut.netGameFlag
            }
        }
    }

    internal fun processBatch(
        packets: List<DrainedPacket>,
        localPort: Int,
        nowNs: Long = clockNs(),
        broadcastOverride: Boolean? = null
    ) {
        if (packets.isEmpty()) return
        synchronized(rxLock) {
            beginBatchLocked()
            for (pkt in packets) {
                processPacketLocked(
                    buf = pkt.data,
                    len = pkt.len,
                    from = pkt.from,
                    fromPort = pkt.fromPort,
                    localPort = localPort,
                    nowNs = nowNs,
                    broadcastOverride = broadcastOverride
                )
            }
            finishBatchLocked(nowNs)
        }
    }

    internal fun setSelfPortForTest(p: Int) {
        selfPort = p
    }

    internal fun injectBatchForTest(
        packets: List<Pair<ByteArray, Int>>,
        localPort: Int = port.takeIf { it > 0 } ?: 20440,
        senderHost: String = "192.168.1.50",
        senderPort: Int = 55000,
        nowNs: Long = clockNs(),
        isBroadcast: Boolean? = null
    ) {
        val addr = runCatching { InetAddress.getByName(senderHost) }.getOrNull()
        val drained = packets.map { (b, l) -> DrainedPacket(b, l, addr, senderPort) }
        processBatch(drained, localPort, nowNs, broadcastOverride = isBroadcast)
    }

    private fun hexHead(buf: ByteArray, len: Int): String {
        val n = if (len < HEX_BYTES) len else HEX_BYTES
        val sb = StringBuilder(n * 3)
        for (i in 0 until n) {
            val v = buf[i].toInt() and 0xFF
            sb.append("0123456789abcdef"[v shr 4]).append("0123456789abcdef"[v and 0x0F])
            if (i < n - 1) sb.append(' ')
        }
        return sb.toString()
    }

    private fun startProbes(primary: Worker) {
        if (!listenOnExtraPorts) return
        for (p in PROBE_PORTS) {
            if (!primary.alive) return
            if (p == primary.workerPort || !AssistTuning.isPortAllowed(p)) continue
            val pw = Worker(p, primary = false, owner = primary)
            probes.add(pw)
            val t = Thread(pw, "forza-probe-$p")
            t.isDaemon = true
            pw.thread = t
            t.start()
        }
    }

    private fun openUdpSocket(): Pair<DatagramChannel?, DatagramSocket> {
        return try {
            val ch = DatagramChannel.open(StandardProtocolFamily.INET)
            val s = ch.socket()
            ch to s
        } catch (_: Exception) {
            null to DatagramSocket(null)
        }
    }

    private inner class Worker(
        val workerPort: Int,
        @Volatile var primary: Boolean,
        @Volatile var owner: Worker?
    ) : Runnable {
        @Volatile var alive = true
        @Volatile var bound = false
        @Volatile var isWindowOwner = primary
        @Volatile var socket: DatagramSocket? = null
        @Volatile var channel: DatagramChannel? = null
        @Volatile var selector: Selector? = null
        @Volatile var thread: Thread? = null

        private fun running(): Boolean {
            val o = owner
            return alive && (o == null || o.alive)
        }

        override fun run() {
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
            }
            var resolvedBoundLabel = "0.0.0.0:$workerPort"
            val sock: DatagramSocket = try {
                val (ch, s) = openUdpSocket()
                channel = ch
                socket = s
                s.reuseAddress = true
                runCatching { s.broadcast = true }
                runCatching { s.receiveBufferSize = RECV_BUF_BYTES }

                val typedIp = bindIp
                if (typedIp.isNotEmpty() && IPV4_REGEX.matches(typedIp)) {
                    try {
                        s.bind(InetSocketAddress(InetAddress.getByName(typedIp), workerPort))
                        resolvedBoundLabel = "$typedIp:$workerPort"
                    } catch (_: Exception) {
                        s.bind(InetSocketAddress(WILDCARD_IPV4, workerPort))
                        resolvedBoundLabel = "0.0.0.0:$workerPort"
                    }
                } else {
                    s.bind(InetSocketAddress(WILDCARD_IPV4, workerPort))
                    resolvedBoundLabel = "0.0.0.0:$workerPort"
                }
                s.soTimeout = if (primary) SOCKET_TIMEOUT_MS else PROBE_TIMEOUT_MS
                s
            } catch (e: Exception) {
                if (primary && alive && worker === this) {
                    errorMessage = "Cannot listen on $workerPort: ${e.message ?: e.javaClass.simpleName}"
                    state = ReceiverState.ERROR
                }
                runCatching { socket?.close() }
                runCatching { channel?.close() }
                return
            }
            if (!running()) {
                runCatching { sock.close() }
                runCatching { channel?.close() }
                return
            }

            val ch = channel
            val sel: Selector? = if (ch != null) {
                runCatching {
                    ch.configureBlocking(false)
                    Selector.open().also { s ->
                        ch.register(s, SelectionKey.OP_READ)
                    }
                }.getOrElse {
                    runCatching { ch.configureBlocking(true) }
                    null
                }
            } else null
            selector = sel

            bound = true
            if (primary) {
                boundTo = resolvedBoundLabel
                state = ReceiverState.LISTENING
                startProbes(this)
            } else {
                synchronized(rxLock) { probePortsBound++ }
            }

            val drainBuf = ByteArray(PACKET_BUF_BYTES)
            val nioDrainBuf = ByteBuffer.wrap(drainBuf)
            val pkt = DatagramPacket(drainBuf, drainBuf.size)
            val selectTimeoutMs = if (primary) SOCKET_TIMEOUT_MS.toLong() else PROBE_TIMEOUT_MS.toLong()

            try {
                while (running()) {
                    try {
                        if (ch != null && sel != null) {
                            val ready = sel.select(selectTimeoutMs)
                            if (!running()) break
                            if (ready > 0) {
                                sel.selectedKeys().clear()
                                val nowNs = clockNs()
                                var drained = 0
                                synchronized(rxLock) {
                                    beginBatchLocked()
                                    while (drained < MAX_DRAIN_PER_WAKE) {
                                        nioDrainBuf.clear()
                                        val remote = ch.receive(nioDrainBuf) as? InetSocketAddress ?: break
                                        val dLen = nioDrainBuf.position()
                                        if (dLen > 0) {
                                            drained++
                                            processPacketLocked(
                                                buf = drainBuf,
                                                len = dLen,
                                                from = remote.address,
                                                fromPort = remote.port,
                                                localPort = workerPort,
                                                nowNs = nowNs,
                                                broadcastOverride = null
                                            )
                                        }
                                    }
                                    if (drained > 0) {
                                        finishBatchLocked(nowNs)
                                    }
                                }
                            }
                        } else {
                            pkt.length = drainBuf.size
                            sock.receive(pkt)
                            val nowNs = clockNs()
                            synchronized(rxLock) {
                                beginBatchLocked()
                                processPacketLocked(
                                    buf = drainBuf,
                                    len = pkt.length,
                                    from = pkt.address,
                                    fromPort = pkt.port,
                                    localPort = workerPort,
                                    nowNs = nowNs,
                                    broadcastOverride = null
                                )
                                finishBatchLocked(nowNs)
                            }
                        }
                    } catch (_: SocketTimeoutException) {
                        // normal: lets us notice stop() and refresh packets/s while idle
                    } catch (_: ClosedSelectorException) {
                        break
                    } catch (e: IOException) {
                        if (primary && alive && worker === this) {
                            errorMessage = "Socket error: ${e.message ?: e.javaClass.simpleName}"
                            state = ReceiverState.ERROR
                        }
                        break
                    } catch (e: RuntimeException) {
                        if (primary && alive && worker === this) {
                            errorMessage = "Receiver error: ${e.javaClass.simpleName}"
                            state = ReceiverState.ERROR
                        }
                        break
                    }
                    if (isWindowOwner) rollWindow()
                }
            } finally {
                runCatching { sel?.close() }
                runCatching { sock.close() }
                runCatching { channel?.close() }
            }
        }
    }
}
