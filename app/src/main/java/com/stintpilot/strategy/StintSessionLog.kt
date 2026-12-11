package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/** Legacy/test immutable packet row wrapper. The input loop calls [StintSessionLog.logPacket] directly for zero allocation. */
class PacketRow(
    val wallMs: Long, val monoMs: Long, val seq: Long,
    val t: ForzaTelemetryCopy,
    val padLx: Float, val padLt: Float, val padRt: Float,
    val buttons: Int,
    val fc: StintForecast,
    val sentToXbox: Int,
    val outLx: Float = padLx,
    val outLt: Float = padLt,
    val outRt: Float = padRt,
    val outButtons: Int = buttons,
    val brakeTrimmed: Int = 0,
    val throttleTrimmed: Int = 0,
    val spinDetected: Int = 0,
    val understeerDetected: Int = 0,
    val trailBraking: Int = 0,
    val steerAssistOn: Int = 0,
    val latencyMs: Int = -1,
    val queueGrowthMs: Int = 0,
    val dataAgeOk: Int = 1,
    val assistEnabled: Int = 0,
    val brakeCap: Float = 1f,
    val brakeTrimCause: Int = 0,
    val throttleTrimCause: Int = 0
)

/** Immutable copy of the telemetry fields (used in tests). */
class ForzaTelemetryCopy(t: ForzaTelemetry) {
    val game = t.game; val raceOn = t.raceOn; val lap = t.lapNumber; val dist = t.distance
    val curLap = t.curLapS; val lastLap = t.lastLapS; val bestLap = t.bestLapS; val pos = t.racePosition
    val speed = t.speed; val rpm = t.rpm; val gear = t.gear
    val accel = t.accel; val brake = t.brake; val steer = t.steer; val handbrake = t.handBrake
    val fuel = t.fuel
    val wear = floatArrayOf(t.wearFL, t.wearFR, t.wearRL, t.wearRR)
    val ratio = floatArrayOf(t.ratioFL, t.ratioFR, t.ratioRL, t.ratioRR)
    val wheel = floatArrayOf(t.wheelSpeedFL, t.wheelSpeedFR, t.wheelSpeedRL, t.wheelSpeedRR)
    val combined = floatArrayOf(t.combinedFL, t.combinedFR, t.combinedRL, t.combinedRR)
    val slipAngle = floatArrayOf(t.slipFL, t.slipFR, t.slipRL, t.slipRR)
    val temp = floatArrayOf(t.tempFL, t.tempFR, t.tempRL, t.tempRR)
    val vx = t.vx; val vz = t.vz; val angVelY = t.angVelY
    val accX = t.accX; val accZ = t.accZ
    val power = t.power; val torque = t.torque
    val carOrdinal = t.carOrdinal; val track = t.trackOrdinal
    val packetLength = t.packetLength
    val gameTimeMs = t.timestampMs; val frameId = t.frameId
    val pitStatus = t.pitStatus; val pitStops = t.pitStops
    val tyreAge = t.tyreAgeLaps; val tyreCompound = t.tyreCompound
    val gameFuelLaps = t.gameFuelLapsLeft
}

/**
 * Always-on session log (v3).
 *
 * Preallocates a fixed ring of [QUEUE] [PacketSlot]s so [logPacket] and [event] perform **zero
 * heap allocations** and **never block** on the `drift-input` thread.
 */
class StintSessionLog(
    private val packetsOut: OutputStream,
    private val eventsOut: OutputStream,
    private val header: String,
    private val hexOut: OutputStream? = null
) {
    companion object {
        const val QUEUE = 8192
        const val EVENT_QUEUE = 1024
        const val HEX_QUEUE = 48
        const val HEX_MAX_BYTES = 65536
        const val MAX_HEX_PACKET_BYTES = 1500

        val PACKET_HEADER =
            "wall_ms,mono_ms,seq,game,race_on,lap,dist_m,cur_lap_s,last_lap_s,best_lap_s,position," +
            "speed_ms,rpm,gear,game_accel,game_brake,game_steer,game_handbrake,fuel_pct," +
            "wear_fl,wear_fr,wear_rl,wear_rr,ratio_fl,ratio_fr,ratio_rl,ratio_rr," +
            "wheel_fl,wheel_fr,wheel_rl,wheel_rr,comb_fl,comb_fr,comb_rl,comb_rr," +
            "slipang_fl,slipang_fr,slipang_rl,slipang_rr,temp_fl,temp_fr,temp_rl,temp_rr," +
            "vx,vz,angvel_y,acc_x,acc_z,power,torque,car_ordinal,track_ordinal,packet_len," +
            "pad_lx,pad_lt,pad_rt,pad_buttons,out_lx,out_lt,out_rt,out_buttons,brake_trimmed,throttle_trimmed,spin_detected,understeer_detected,trail_braking,steer_assist_on,sent_to_xbox," +
            "fc_mode,fc_lap,fc_progress,fc_fuel_out_lap,fc_fuel_laps_left,fc_burn_pct_lap," +
            "fc_tire_cliff_lap,fc_tire_cliff_laps_left,fc_tire_wear_pct_lap,fc_limiter,fc_pit_by,fc_conf," +
            "game_time_ms,frame_id,latency_ms,queue_growth_ms,data_age_ok,assist_enabled,brake_cap," +
            "pit_status,pit_stops,tyre_age,tyre_compound,game_fuel_laps,brake_trim_cause,throttle_trim_cause"
    }

    private class PacketSlot {
        var wallMs = 0L; var monoMs = 0L; var seq = 0L
        var game = 0; var raceOn = 0; var lap = 0; var dist = 0f
        var curLap = 0f; var lastLap = 0f; var bestLap = 0f; var pos = 0
        var speed = 0f; var rpm = 0f; var gear = 0
        var accel = 0; var brake = 0; var steer = 0; var handbrake = 0
        var fuel = 0f
        var wearFL = 0f; var wearFR = 0f; var wearRL = 0f; var wearRR = 0f
        var ratioFL = 0f; var ratioFR = 0f; var ratioRL = 0f; var ratioRR = 0f
        var wheelFL = 0f; var wheelFR = 0f; var wheelRL = 0f; var wheelRR = 0f
        var combFL = 0f; var combFR = 0f; var combRL = 0f; var combRR = 0f
        var slipFL = 0f; var slipFR = 0f; var slipRL = 0f; var slipRR = 0f
        var tempFL = 0f; var tempFR = 0f; var tempRL = 0f; var tempRR = 0f
        var vx = 0f; var vz = 0f; var angVelY = 0f
        var accX = 0f; var accZ = 0f
        var power = 0f; var torque = 0f
        var carOrdinal = 0; var track = 0; var packetLength = 0
        var padLx = 0f; var padLt = 0f; var padRt = 0f; var buttons = 0
        var outLx = 0f; var outLt = 0f; var outRt = 0f; var outButtons = 0
        var brakeTrimmed = 0; var throttleTrimmed = 0; var spinDetected = 0
        var understeerDetected = 0; var trailBraking = 0; var steerAssistOn = 0; var sentToXbox = 0
        var fcMode: StrategyMode = StrategyMode.PUSH
        var fcLap = 0; var fcProgress = 0f; var fcFuelOutLap = -1
        var fcFuelLapsLeft = Float.NaN; var fcBurnPctLap = Float.NaN
        var fcTireCliffLap = -1; var fcTireCliffLapsLeft = Float.NaN; var fcTireWearPctLap = Float.NaN
        var fcLimiter: Limiter = Limiter.NONE; var fcPitBy = -1; var fcConf = 0f
        var gameTimeMs = 0; var frameId = 0; var latencyMs = -1; var queueGrowthMs = 0
        var dataAgeOk = 1; var assistEnabled = 0; var brakeCap = 1f
        var pitStatus = 0; var pitStops = 0; var tyreAge = 0; var tyreCompound = 0; var gameFuelLaps = 0f
        var brakeTrimCause = 0; var throttleTrimCause = 0
    }

    private class EventSlot {
        var wallMs = 0L
        var text = ""
    }

    private class HexSlot {
        var packetId = 0
        var len = 0
        val bytes = ByteArray(MAX_HEX_PACKET_BYTES)
    }

    private val lock = Any()
    private val slots = Array(QUEUE) { PacketSlot() }
    private val freeStack = IntArray(QUEUE) { it }
    private var freeTop = QUEUE
    private val pendingQueue = IntArray(QUEUE)
    private var pendingHead = 0
    private var pendingCount = 0

    private val events = Array(EVENT_QUEUE) { EventSlot() }
    private var evHead = 0
    private var evCount = 0

    private val hexSlots = Array(HEX_QUEUE) { HexSlot() }
    private var hexHead = 0
    private var hexCount = 0
    private var hexBytesWritten = 0

    private val dropped = AtomicLong(0)
    private val written = AtomicLong(0)
    @Volatile private var stopRequested = false
    @Volatile private var thread: Thread? = null

    val packetsWritten: Long get() = written.get()
    val packetsDropped: Long get() = dropped.get()

    fun start() {
        if (thread != null) return
        stopRequested = false
        val t = Thread({ runWriter() }, "stint-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        thread = t
        t.start()
    }

    /** Zero-allocation packet logging on the input thread. */
    fun logPacket(
        wallMs: Long, monoMs: Long, seq: Long,
        t: ForzaTelemetry,
        padLx: Float, padLt: Float, padRt: Float, buttons: Int,
        fc: StintForecast, sentToXbox: Int,
        outLx: Float, outLt: Float, outRt: Float, outButtons: Int,
        brakeTrimmed: Int, throttleTrimmed: Int, spinDetected: Int,
        understeerDetected: Int, trailBraking: Int, steerAssistOn: Int,
        latencyMs: Int, queueGrowthMs: Int, dataAgeOk: Int,
        assistEnabled: Int, brakeCap: Float,
        brakeTrimCause: Int = 0, throttleTrimCause: Int = 0
    ) {
        val idx: Int
        synchronized(lock) {
            if (freeTop == 0) {
                dropped.incrementAndGet()
                return
            }
            idx = freeStack[--freeTop]
        }
        val s = slots[idx]
        s.wallMs = wallMs; s.monoMs = monoMs; s.seq = seq
        s.game = t.game; s.raceOn = t.raceOn; s.lap = t.lapNumber; s.dist = t.distance
        s.curLap = t.curLapS; s.lastLap = t.lastLapS; s.bestLap = t.bestLapS; s.pos = t.racePosition
        s.speed = t.speed; s.rpm = t.rpm; s.gear = t.gear
        s.accel = t.accel; s.brake = t.brake; s.steer = t.steer; s.handbrake = t.handBrake
        s.fuel = t.fuel
        s.wearFL = t.wearFL; s.wearFR = t.wearFR; s.wearRL = t.wearRL; s.wearRR = t.wearRR
        s.ratioFL = t.ratioFL; s.ratioFR = t.ratioFR; s.ratioRL = t.ratioRL; s.ratioRR = t.ratioRR
        s.wheelFL = t.wheelSpeedFL; s.wheelFR = t.wheelSpeedFR; s.wheelRL = t.wheelSpeedRL; s.wheelRR = t.wheelSpeedRR
        s.combFL = t.combinedFL; s.combFR = t.combinedFR; s.combRL = t.combinedRL; s.combRR = t.combinedRR
        s.slipFL = t.slipFL; s.slipFR = t.slipFR; s.slipRL = t.slipRL; s.slipRR = t.slipRR
        s.tempFL = t.tempFL; s.tempFR = t.tempFR; s.tempRL = t.tempRL; s.tempRR = t.tempRR
        s.vx = t.vx; s.vz = t.vz; s.angVelY = t.angVelY
        s.accX = t.accX; s.accZ = t.accZ
        s.power = t.power; s.torque = t.torque
        s.carOrdinal = t.carOrdinal; s.track = t.trackOrdinal; s.packetLength = t.packetLength
        s.padLx = padLx; s.padLt = padLt; s.padRt = padRt; s.buttons = buttons
        s.outLx = outLx; s.outLt = outLt; s.outRt = outRt; s.outButtons = outButtons
        s.brakeTrimmed = brakeTrimmed; s.throttleTrimmed = throttleTrimmed
        s.spinDetected = spinDetected; s.understeerDetected = understeerDetected
        s.trailBraking = trailBraking; s.steerAssistOn = steerAssistOn; s.sentToXbox = sentToXbox
        s.fcMode = fc.mode; s.fcLap = fc.lap; s.fcProgress = fc.lapProgress
        s.fcFuelOutLap = fc.fuelOutLap; s.fcFuelLapsLeft = fc.fuelLapsLeft; s.fcBurnPctLap = fc.fuelBurnPctPerLap
        s.fcTireCliffLap = fc.tireCliffLap; s.fcTireCliffLapsLeft = fc.tireCliffLapsLeft
        s.fcTireWearPctLap = fc.tireWearPctPerLap; s.fcLimiter = fc.limiter
        s.fcPitBy = fc.pitByLap; s.fcConf = fc.confidence
        s.gameTimeMs = t.timestampMs; s.frameId = t.frameId
        s.latencyMs = latencyMs; s.queueGrowthMs = queueGrowthMs; s.dataAgeOk = dataAgeOk
        s.assistEnabled = assistEnabled; s.brakeCap = brakeCap
        s.pitStatus = t.pitStatus; s.pitStops = t.pitStops
        s.tyreAge = t.tyreAgeLaps; s.tyreCompound = t.tyreCompound; s.gameFuelLaps = t.gameFuelLapsLeft
        s.brakeTrimCause = brakeTrimCause; s.throttleTrimCause = throttleTrimCause

        synchronized(lock) {
            val tail = (pendingHead + pendingCount) % QUEUE
            pendingQueue[tail] = idx
            pendingCount++
        }
        thread?.let { LockSupport.unpark(it) }
    }

    /** Convenience / test entry point that copies [row] into a preallocated slot. */
    fun packet(row: PacketRow) {
        val idx: Int
        synchronized(lock) {
            if (freeTop == 0) {
                dropped.incrementAndGet()
                return
            }
            idx = freeStack[--freeTop]
        }
        val s = slots[idx]
        val t = row.t
        s.wallMs = row.wallMs; s.monoMs = row.monoMs; s.seq = row.seq
        s.game = t.game; s.raceOn = t.raceOn; s.lap = t.lap; s.dist = t.dist
        s.curLap = t.curLap; s.lastLap = t.lastLap; s.bestLap = t.bestLap; s.pos = t.pos
        s.speed = t.speed; s.rpm = t.rpm; s.gear = t.gear
        s.accel = t.accel; s.brake = t.brake; s.steer = t.steer; s.handbrake = t.handbrake
        s.fuel = t.fuel
        s.wearFL = t.wear[0]; s.wearFR = t.wear[1]; s.wearRL = t.wear[2]; s.wearRR = t.wear[3]
        s.ratioFL = t.ratio[0]; s.ratioFR = t.ratio[1]; s.ratioRL = t.ratio[2]; s.ratioRR = t.ratio[3]
        s.wheelFL = t.wheel[0]; s.wheelFR = t.wheel[1]; s.wheelRL = t.wheel[2]; s.wheelRR = t.wheel[3]
        s.combFL = t.combined[0]; s.combFR = t.combined[1]; s.combRL = t.combined[2]; s.combRR = t.combined[3]
        s.slipFL = t.slipAngle[0]; s.slipFR = t.slipAngle[1]; s.slipRL = t.slipAngle[2]; s.slipRR = t.slipAngle[3]
        s.tempFL = t.temp[0]; s.tempFR = t.temp[1]; s.tempRL = t.temp[2]; s.tempRR = t.temp[3]
        s.vx = t.vx; s.vz = t.vz; s.angVelY = t.angVelY
        s.accX = t.accX; s.accZ = t.accZ
        s.power = t.power; s.torque = t.torque
        s.carOrdinal = t.carOrdinal; s.track = t.track; s.packetLength = t.packetLength
        s.padLx = row.padLx; s.padLt = row.padLt; s.padRt = row.padRt; s.buttons = row.buttons
        s.outLx = row.outLx; s.outLt = row.outLt; s.outRt = row.outRt; s.outButtons = row.outButtons
        s.brakeTrimmed = row.brakeTrimmed; s.throttleTrimmed = row.throttleTrimmed
        s.spinDetected = row.spinDetected; s.understeerDetected = row.understeerDetected
        s.trailBraking = row.trailBraking; s.steerAssistOn = row.steerAssistOn; s.sentToXbox = row.sentToXbox
        val fc = row.fc
        s.fcMode = fc.mode; s.fcLap = fc.lap; s.fcProgress = fc.lapProgress
        s.fcFuelOutLap = fc.fuelOutLap; s.fcFuelLapsLeft = fc.fuelLapsLeft; s.fcBurnPctLap = fc.fuelBurnPctPerLap
        s.fcTireCliffLap = fc.tireCliffLap; s.fcTireCliffLapsLeft = fc.tireCliffLapsLeft
        s.fcTireWearPctLap = fc.tireWearPctPerLap; s.fcLimiter = fc.limiter
        s.fcPitBy = fc.pitByLap; s.fcConf = fc.confidence
        s.gameTimeMs = t.gameTimeMs; s.frameId = t.frameId
        s.latencyMs = row.latencyMs; s.queueGrowthMs = row.queueGrowthMs; s.dataAgeOk = row.dataAgeOk
        s.assistEnabled = row.assistEnabled; s.brakeCap = row.brakeCap
        s.pitStatus = t.pitStatus; s.pitStops = t.pitStops
        s.tyreAge = t.tyreAge; s.tyreCompound = t.tyreCompound; s.gameFuelLaps = t.gameFuelLaps
        s.brakeTrimCause = row.brakeTrimCause; s.throttleTrimCause = row.throttleTrimCause

        synchronized(lock) {
            val tail = (pendingHead + pendingCount) % QUEUE
            pendingQueue[tail] = idx
            pendingCount++
        }
        thread?.let { LockSupport.unpark(it) }
    }

    fun event(text: String) {
        val nowMs = System.currentTimeMillis()
        synchronized(lock) {
            if (evCount < EVENT_QUEUE) {
                val tail = (evHead + evCount) % EVENT_QUEUE
                events[tail].wallMs = nowMs
                events[tail].text = text
                evCount++
            }
        }
        thread?.let { LockSupport.unpark(it) }
    }

    /** Queues raw packet bytes for hex capture (capped at 64 KB total). Non-blocking. */
    fun offerHexCapture(packetId: Int, buf: ByteArray, len: Int) {
        if (hexOut == null) return
        val copyLen = len.coerceIn(0, MAX_HEX_PACKET_BYTES)
        synchronized(lock) {
            if (hexCount >= HEX_QUEUE) return
            val tail = (hexHead + hexCount) % HEX_QUEUE
            val slot = hexSlots[tail]
            slot.packetId = packetId
            slot.len = copyLen
            System.arraycopy(buf, 0, slot.bytes, 0, copyLen)
            hexCount++
        }
        thread?.let { LockSupport.unpark(it) }
    }

    fun stop() {
        val t = thread ?: return
        stopRequested = true
        LockSupport.unpark(t)
        t.join(1500L)
        thread = null
    }

    private fun runWriter() {
        val pw = BufferedWriter(OutputStreamWriter(packetsOut, Charsets.UTF_8), 1 shl 16)
        val ew = BufferedWriter(OutputStreamWriter(eventsOut, Charsets.UTF_8), 1 shl 14)
        val hw = hexOut?.let { BufferedWriter(OutputStreamWriter(it, Charsets.UTF_8), 1 shl 14) }
        val sb = StringBuilder(768)
        try {
            ew.write("# StintPilot session log\n")
            for (line in header.lines()) ew.write("# $line\n")
            ew.flush()
            pw.write(PACKET_HEADER); pw.write("\n")
            var lastFlush = System.nanoTime()

            while (true) {
                var didWork = false

                // 1. Drain events
                while (true) {
                    var wallMs = 0L
                    var text = ""
                    val hasEv: Boolean
                    synchronized(lock) {
                        if (evCount > 0) {
                            wallMs = events[evHead].wallMs
                            text = events[evHead].text
                            events[evHead].text = ""
                            evHead = (evHead + 1) % EVENT_QUEUE
                            evCount--
                            hasEv = true
                        } else {
                            hasEv = false
                        }
                    }
                    if (!hasEv) break
                    didWork = true
                    ew.write(formatEvent(wallMs, text)); ew.write("\n"); ew.flush()
                }

                // 2. Drain hex captures
                if (hw != null) {
                    while (true) {
                        val slot: HexSlot?
                        synchronized(lock) {
                            if (hexCount > 0) {
                                slot = hexSlots[hexHead]
                                hexHead = (hexHead + 1) % HEX_QUEUE
                                hexCount--
                            } else {
                                slot = null
                            }
                        }
                        if (slot == null) break
                        didWork = true
                        writeHexSlot(hw, slot)
                    }
                }

                // 3. Drain packets
                var pktIdx: Int
                synchronized(lock) {
                    if (pendingCount > 0) {
                        pktIdx = pendingQueue[pendingHead]
                        pendingHead = (pendingHead + 1) % QUEUE
                        pendingCount--
                    } else {
                        pktIdx = -1
                    }
                }
                if (pktIdx >= 0) {
                    didWork = true
                    sb.setLength(0)
                    formatSlot(slots[pktIdx], sb)
                    pw.write(sb.toString()); pw.write("\n")
                    written.incrementAndGet()
                    synchronized(lock) {
                        freeStack[freeTop++] = pktIdx
                    }
                }

                val now = System.nanoTime()
                if (now - lastFlush > 1_000_000_000L) {
                    pw.flush()
                    hw?.flush()
                    lastFlush = now
                }

                if (!didWork) {
                    if (stopRequested) {
                        ew.write(formatEvent(System.currentTimeMillis(),
                            "log closing packets_written=${written.get()} packets_dropped=${dropped.get()}") + "\n")
                        break
                    }
                    LockSupport.parkNanos(50_000_000L)
                }
            }
        } catch (e: Exception) {
            runCatching { ew.write("${formatEvent(System.currentTimeMillis(), "LOG WRITER ERROR $e")}\n") }
        } finally {
            runCatching { pw.flush(); pw.close() }
            runCatching { ew.flush(); ew.close() }
            runCatching { hw?.flush(); hw?.close() }
        }
    }

    private fun writeHexSlot(hw: BufferedWriter, slot: HexSlot) {
        if (hexBytesWritten >= HEX_MAX_BYTES) return
        val line = buildString(slot.len * 3 + 32) {
            append("id=").append(slot.packetId).append(" len=").append(slot.len).append(" ")
            for (i in 0 until slot.len) {
                val v = slot.bytes[i].toInt() and 0xFF
                append("0123456789abcdef"[v shr 4]).append("0123456789abcdef"[v and 0x0F])
                if (i < slot.len - 1) append(' ')
            }
            append('\n')
        }
        val bytesLen = line.length
        if (hexBytesWritten + bytesLen <= HEX_MAX_BYTES) {
            hw.write(line)
            hexBytesWritten += bytesLen
        } else {
            val rem = HEX_MAX_BYTES - hexBytesWritten
            if (rem > 0) hw.write(line, 0, rem)
            hexBytesWritten = HEX_MAX_BYTES
        }
    }

    private fun f(v: Float): String = if (v.isFinite()) String.format(Locale.US, "%.4f", v) else ""

    fun formatEvent(wallMs: Long, text: String): String = "$wallMs $text"

    private fun formatSlot(s: PacketSlot, sb: StringBuilder) {
        sb.append(s.wallMs).append(',').append(s.monoMs).append(',').append(s.seq).append(',')
            .append(s.game).append(',').append(s.raceOn).append(',').append(s.lap).append(',')
            .append(f(s.dist)).append(',').append(f(s.curLap)).append(',').append(f(s.lastLap)).append(',')
            .append(f(s.bestLap)).append(',').append(s.pos).append(',')
            .append(f(s.speed)).append(',').append(f(s.rpm)).append(',').append(s.gear).append(',')
            .append(s.accel).append(',').append(s.brake).append(',').append(s.steer).append(',')
            .append(s.handbrake).append(',').append(f(s.fuel * 100f))
        sb.append(',').append(f(s.wearFL)).append(',').append(f(s.wearFR)).append(',').append(f(s.wearRL)).append(',').append(f(s.wearRR))
            .append(',').append(f(s.ratioFL)).append(',').append(f(s.ratioFR)).append(',').append(f(s.ratioRL)).append(',').append(f(s.ratioRR))
            .append(',').append(f(s.wheelFL)).append(',').append(f(s.wheelFR)).append(',').append(f(s.wheelRL)).append(',').append(f(s.wheelRR))
            .append(',').append(f(s.combFL)).append(',').append(f(s.combFR)).append(',').append(f(s.combRL)).append(',').append(f(s.combRR))
            .append(',').append(f(s.slipFL)).append(',').append(f(s.slipFR)).append(',').append(f(s.slipRL)).append(',').append(f(s.slipRR))
            .append(',').append(f(s.tempFL)).append(',').append(f(s.tempFR)).append(',').append(f(s.tempRL)).append(',').append(f(s.tempRR))
        sb.append(',').append(f(s.vx)).append(',').append(f(s.vz)).append(',').append(f(s.angVelY))
            .append(',').append(f(s.accX)).append(',').append(f(s.accZ))
            .append(',').append(f(s.power)).append(',').append(f(s.torque))
            .append(',').append(s.carOrdinal).append(',').append(s.track).append(',').append(s.packetLength)
        sb.append(',').append(f(s.padLx)).append(',').append(f(s.padLt)).append(',').append(f(s.padRt))
            .append(',').append(s.buttons)
            .append(',').append(f(s.outLx)).append(',').append(f(s.outLt)).append(',').append(f(s.outRt))
            .append(',').append(s.outButtons)
            .append(',').append(s.brakeTrimmed).append(',').append(s.throttleTrimmed)
            .append(',').append(s.spinDetected).append(',').append(s.understeerDetected)
            .append(',').append(s.trailBraking).append(',').append(s.steerAssistOn)
            .append(',').append(s.sentToXbox)
        sb.append(',').append(s.fcMode.name).append(',').append(s.fcLap).append(',').append(f(s.fcProgress))
            .append(',').append(s.fcFuelOutLap).append(',').append(f(s.fcFuelLapsLeft)).append(',').append(f(s.fcBurnPctLap))
            .append(',').append(s.fcTireCliffLap).append(',').append(f(s.fcTireCliffLapsLeft)).append(',').append(f(s.fcTireWearPctLap))
            .append(',').append(s.fcLimiter.name).append(',').append(s.fcPitBy).append(',').append(f(s.fcConf))
        sb.append(',').append(s.gameTimeMs).append(',').append(s.frameId)
            .append(',').append(s.latencyMs).append(',').append(s.queueGrowthMs).append(',').append(s.dataAgeOk)
            .append(',').append(s.assistEnabled).append(',').append(f(s.brakeCap))
            .append(',').append(s.pitStatus).append(',').append(s.pitStops)
            .append(',').append(s.tyreAge).append(',').append(s.tyreCompound).append(',').append(f(s.gameFuelLaps))
            .append(',').append(s.brakeTrimCause).append(',').append(s.throttleTrimCause)
    }

    fun formatPacket(r: PacketRow): String {
        val t = r.t
        val sb = StringBuilder(768)
        sb.append(r.wallMs).append(',').append(r.monoMs).append(',').append(r.seq).append(',')
            .append(t.game).append(',').append(t.raceOn).append(',').append(t.lap).append(',')
            .append(f(t.dist)).append(',').append(f(t.curLap)).append(',').append(f(t.lastLap)).append(',')
            .append(f(t.bestLap)).append(',').append(t.pos).append(',')
            .append(f(t.speed)).append(',').append(f(t.rpm)).append(',').append(t.gear).append(',')
            .append(t.accel).append(',').append(t.brake).append(',').append(t.steer).append(',')
            .append(t.handbrake).append(',').append(f(t.fuel * 100f))
        for (a in arrayOf(t.wear, t.ratio, t.wheel, t.combined, t.slipAngle, t.temp)) {
            for (v in a) sb.append(',').append(f(v))
        }
        sb.append(',').append(f(t.vx)).append(',').append(f(t.vz)).append(',').append(f(t.angVelY))
            .append(',').append(f(t.accX)).append(',').append(f(t.accZ))
            .append(',').append(f(t.power)).append(',').append(f(t.torque))
            .append(',').append(t.carOrdinal).append(',').append(t.track).append(',').append(t.packetLength)
        sb.append(',').append(f(r.padLx)).append(',').append(f(r.padLt)).append(',').append(f(r.padRt))
            .append(',').append(r.buttons)
            .append(',').append(f(r.outLx)).append(',').append(f(r.outLt)).append(',').append(f(r.outRt))
            .append(',').append(r.outButtons)
            .append(',').append(r.brakeTrimmed).append(',').append(r.throttleTrimmed)
            .append(',').append(r.spinDetected).append(',').append(r.understeerDetected)
            .append(',').append(r.trailBraking).append(',').append(r.steerAssistOn)
            .append(',').append(r.sentToXbox)
        val c = r.fc
        sb.append(',').append(c.mode.name).append(',').append(c.lap).append(',').append(f(c.lapProgress))
            .append(',').append(c.fuelOutLap).append(',').append(f(c.fuelLapsLeft)).append(',').append(f(c.fuelBurnPctPerLap))
            .append(',').append(c.tireCliffLap).append(',').append(f(c.tireCliffLapsLeft)).append(',').append(f(c.tireWearPctPerLap))
            .append(',').append(c.limiter.name).append(',').append(c.pitByLap).append(',').append(f(c.confidence))
        sb.append(',').append(t.gameTimeMs).append(',').append(t.frameId)
            .append(',').append(r.latencyMs).append(',').append(r.queueGrowthMs).append(',').append(r.dataAgeOk)
            .append(',').append(r.assistEnabled).append(',').append(f(r.brakeCap))
            .append(',').append(t.pitStatus).append(',').append(t.pitStops)
            .append(',').append(t.tyreAge).append(',').append(t.tyreCompound).append(',').append(f(t.gameFuelLaps))
            .append(',').append(r.brakeTrimCause).append(',').append(r.throttleTrimCause)
        return sb.toString()
    }
}
