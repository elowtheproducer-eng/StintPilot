package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Everything the packet CSV records for one telemetry packet. Built on the input thread, formatted on the writer thread. */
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
    val steerAssistOn: Int = 0
)

/** Immutable copy of the telemetry fields we log (the receiver reuses its buffers). */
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
}

/**
 * Always-on session log. Two outputs:
 *  - packets: one CSV row per telemetry packet (every parsed field, the pad inputs, the live forecast)
 *  - events: timestamped text lines (laps, pit events, mode changes, settings, guard state, errors)
 *
 * The input thread only calls [packet] / [event] (non-blocking, drops and counts when the queue is full);
 * a daemon thread formats and writes. Nothing here touches Android, so it is unit tested on the JVM.
 */
class StintSessionLog(
    private val packetsOut: OutputStream,
    private val eventsOut: OutputStream,
    private val header: String
) {
    companion object {
        const val QUEUE = 8192
        val PACKET_HEADER =
            "wall_ms,mono_ms,seq,game,race_on,lap,dist_m,cur_lap_s,last_lap_s,best_lap_s,position," +
            "speed_ms,rpm,gear,game_accel,game_brake,game_steer,game_handbrake,fuel_pct," +
            "wear_fl,wear_fr,wear_rl,wear_rr,ratio_fl,ratio_fr,ratio_rl,ratio_rr," +
            "wheel_fl,wheel_fr,wheel_rl,wheel_rr,comb_fl,comb_fr,comb_rl,comb_rr," +
            "slipang_fl,slipang_fr,slipang_rl,slipang_rr,temp_fl,temp_fr,temp_rl,temp_rr," +
            "vx,vz,angvel_y,acc_x,acc_z,power,torque,car_ordinal,track_ordinal,packet_len," +
            "pad_lx,pad_lt,pad_rt,pad_buttons,out_lx,out_lt,out_rt,out_buttons,brake_trimmed,throttle_trimmed,spin_detected,understeer_detected,trail_braking,steer_assist_on,sent_to_xbox," +
            "fc_mode,fc_lap,fc_progress,fc_fuel_out_lap,fc_fuel_laps_left,fc_burn_pct_lap," +
            "fc_tire_cliff_lap,fc_tire_cliff_laps_left,fc_tire_wear_pct_lap,fc_limiter,fc_pit_by,fc_conf"
    }

    private sealed class Item {
        class Packet(val row: PacketRow) : Item()
        class Event(val wallMs: Long, val text: String) : Item()
        object Stop : Item()
    }

    private val queue = ArrayBlockingQueue<Item>(QUEUE)
    private val dropped = AtomicLong(0)
    private val written = AtomicLong(0)
    @Volatile private var thread: Thread? = null

    val packetsWritten: Long get() = written.get()
    val packetsDropped: Long get() = dropped.get()

    fun start() {
        if (thread != null) return
        val t = Thread({ runWriter() }, "stint-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        thread = t
        t.start()
    }

    fun packet(row: PacketRow) {
        if (!queue.offer(Item.Packet(row))) dropped.incrementAndGet()
    }

    fun event(text: String) {
        // Strictly non-blocking: the input thread must never stall waiting on log queue space.
        queue.offer(Item.Event(System.currentTimeMillis(), text))
    }

    fun stop() {
        val t = thread ?: return
        queue.offer(Item.Stop, 200, TimeUnit.MILLISECONDS)
        t.join(1500L)
        thread = null
    }

    private fun runWriter() {
        val pw = BufferedWriter(OutputStreamWriter(packetsOut, Charsets.UTF_8), 1 shl 16)
        val ew = BufferedWriter(OutputStreamWriter(eventsOut, Charsets.UTF_8), 1 shl 14)
        try {
            ew.write("# StintPilot session log\n")
            for (line in header.lines()) ew.write("# $line\n")
            ew.flush()
            pw.write(PACKET_HEADER); pw.write("\n")
            var lastFlush = System.nanoTime()
            while (true) {
                val item = queue.poll(250, TimeUnit.MILLISECONDS)
                when (item) {
                    is Item.Packet -> { pw.write(formatPacket(item.row)); pw.write("\n"); written.incrementAndGet() }
                    is Item.Event -> { ew.write(formatEvent(item.wallMs, item.text)); ew.write("\n"); ew.flush() }
                    Item.Stop -> {
                        // Counts are final only here, after every queued packet has been written.
                        ew.write(formatEvent(System.currentTimeMillis(),
                            "log closing packets_written=${written.get()} packets_dropped=${dropped.get()}") + "\n")
                        break
                    }
                    null -> {}
                }
                val now = System.nanoTime()
                if (now - lastFlush > 1_000_000_000L) { pw.flush(); lastFlush = now }
            }
        } catch (e: Exception) {
            runCatching { ew.write("${formatEvent(System.currentTimeMillis(), "LOG WRITER ERROR $e")}\n") }
        } finally {
            runCatching { pw.flush(); pw.close() }
            runCatching { ew.flush(); ew.close() }
        }
    }

    private fun f(v: Float): String = if (v.isFinite()) String.format(Locale.US, "%.4f", v) else ""

    fun formatEvent(wallMs: Long, text: String): String = "$wallMs $text"

    fun formatPacket(r: PacketRow): String {
        val t = r.t
        val sb = StringBuilder(640)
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
        return sb.toString()
    }
}
