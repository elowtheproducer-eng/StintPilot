package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

enum class RawCapturePolicy { AUTO, FULL, WINDOWED, PARSED_ONLY }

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
    val throttleTrimCause: Int = 0,
    val modeLevel: ModeLevel = ModeLevel.BASE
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
    val sessionUid = t.f1SessionUid
    val weather = t.weather; val trackTempC = t.trackTempC; val airTempC = t.airTempC
    val totalLaps = t.totalLaps; val trackLengthM = t.trackLengthM; val sessionType = t.sessionType
    val formula = t.formula; val sessionTimeLeftS = t.sessionTimeLeftS
    val pitSpeedLimitKmh = t.pitSpeedLimitKmh; val safetyCarStatus = t.safetyCarStatus
    val sessionLengthRaw = t.sessionLengthRaw
    val fuelMix = t.fuelMix; val fuelCapacityKg = t.fuelCapacityKg; val maxGears = t.maxGears
    val visualCompound = t.visualTyreCompound
    val powerIceW = t.enginePowerIceW; val powerMgukW = t.enginePowerMgukW
    val ersStoreJ = t.ersStoreJ; val ersDeployMode = t.ersDeployMode
    val ersHarvestedMgukJ = t.ersHarvestedMgukJ; val ersHarvestedMguhJ = t.ersHarvestedMguhJ
    val ersDeployedLapJ = t.ersDeployedLapJ
    val drsAllowed = t.drsAllowed; val drsActive = t.drsActive; val revLightsPct = t.revLightsPct
    val engineTempC = t.engineTempC
    val brkTemp = intArrayOf(t.brakeTempFL, t.brakeTempFR, t.brakeTempRL, t.brakeTempRR)
    val tyreInTemp = intArrayOf(t.tyreInnerTempFL, t.tyreInnerTempFR, t.tyreInnerTempRL, t.tyreInnerTempRR)
    val tyreP = floatArrayOf(t.tyrePressureFL, t.tyrePressureFR, t.tyrePressureRL, t.tyrePressureRR)
    val lapDistM = t.lapDistanceM; val s1Ms = t.sector1TimeMs; val s2Ms = t.sector2TimeMs
    val deltaFrontS = t.deltaFrontS; val deltaLeaderS = t.deltaLeaderS; val deltaBehindS = t.deltaBehindS
    val sector = t.sector; val penaltiesS = t.penaltiesS; val warnings = t.warningsCount
    val gbDmg = t.gearboxDamagePct; val engDmg = t.engineDamagePct
    val mguhWear = t.engineMguhWear; val esWear = t.engineEsWear; val ceWear = t.engineCeWear
    val iceWear = t.engineIceWear; val mgukWear = t.engineMgukWear; val tcWear = t.engineTcWear
    val engBlown = t.engineBlown; val engSeized = t.engineSeized
    val tyreSetIdx = t.fittedTyreSetIdx; val tyreSetLife = t.fittedTyreSetLifeSpan
}

/**
 * Always-on session log (v4).
 *
 * Preallocates fixed rings so [logPacket], [event], [offerHexCapture], and [offerRawPacket]
 * perform **zero heap allocations** and **never block** on `drift-input` or `forza-telemetry`.
 * Supports lazy raw/hex stream creation (never creates 0-byte files), compressed multi-part CSV,
 * and storage-guard shedding (stops raw first, then CSV detail, never events).
 */
class StintSessionLog(
    private val packetsOut: OutputStream,
    private val eventsOut: OutputStream,
    private val header: String,
    private val hexOut: OutputStream? = null,
    private val runId: String = "",
    private val buildVersion: String = "1.0.0",
    private val deviceId: String = "",
    private val rawOutFactory: (() -> OutputStream?)? = null,
    private val hexOutFactory: (() -> OutputStream?)? = null,
    private val csvPartFactory: ((partNum: Int) -> OutputStream?)? = null,
    private val csvPartIntervalMs: Long = 30L * 60_000L,
    private val rawPolicy: RawCapturePolicy = RawCapturePolicy.AUTO,
    private val rawCapBytes: Long = 150L * 1024 * 1024,
    private val rawEventWindowMs: Long = 30_000L
) {
    companion object {
        const val LOG_VERSION = 4
        const val QUEUE = 8192
        const val EVENT_QUEUE = 1024
        const val HEX_QUEUE = 48
        const val RAW_QUEUE = 128
        const val HEX_MAX_BYTES = 65536
        const val MAX_HEX_PACKET_BYTES = 1500

        val PACKET_HEADER =
            "wall_ms,mono_ms,seq,run_id,session_uid,build_version,device_id," +
            "game,race_on,lap,dist_m,cur_lap_s,last_lap_s,best_lap_s,position," +
            "speed_ms,rpm,gear,game_accel,game_brake,game_steer,game_handbrake,fuel_pct," +
            "wear_fl,wear_fr,wear_rl,wear_rr,ratio_fl,ratio_fr,ratio_rl,ratio_rr," +
            "wheel_fl,wheel_fr,wheel_rl,wheel_rr,comb_fl,comb_fr,comb_rl,comb_rr," +
            "slipang_fl,slipang_fr,slipang_rl,slipang_rr,temp_fl,temp_fr,temp_rl,temp_rr," +
            "vx,vz,angvel_y,acc_x,acc_z,power,torque,car_ordinal,track_ordinal,packet_len," +
            "pad_lx,pad_lt,pad_rt,pad_buttons,out_lx,out_lt,out_rt,out_buttons," +
            "brake_trimmed,throttle_trimmed,spin_detected,understeer_detected,trail_braking,steer_assist_on,sent_to_xbox," +
            "fc_mode,fc_mode_level,fc_lap,fc_progress,fc_fuel_out_lap,fc_fuel_laps_left,fc_burn_pct_lap," +
            "fc_tire_cliff_lap,fc_tire_cliff_laps_left,fc_tire_wear_pct_lap,fc_limiter,fc_pit_by,fc_conf," +
            "game_time_ms,frame_id,latency_ms,queue_growth_ms,data_age_ok,assist_enabled,brake_cap," +
            "pit_status,pit_stops,tyre_age,tyre_compound,game_fuel_laps,brake_trim_cause,throttle_trim_cause," +
            "weather,track_temp_c,air_temp_c,total_laps,track_len_m,session_type,formula,session_time_left_s," +
            "pit_speed_limit,safety_car,session_length_raw," +
            "fuel_mix,fuel_cap_kg,max_gears,visual_compound,power_ice_w,power_mguk_w," +
            "ers_store_j,ers_mode,ers_harv_mguk_j,ers_harv_mguh_j,ers_dep_lap_j," +
            "drs_allowed,drs_active,rev_lights_pct,engine_temp_c," +
            "brk_temp_fl,brk_temp_fr,brk_temp_rl,brk_temp_rr," +
            "tyre_in_fl,tyre_in_fr,tyre_in_rl,tyre_in_rr," +
            "tyre_p_fl,tyre_p_fr,tyre_p_rl,tyre_p_rr," +
            "lap_dist_m,s1_ms,s2_ms,delta_front_s,delta_leader_s,delta_behind_s,sector,penalties_s,warnings," +
            "gb_dmg,eng_dmg,mguh_wear,es_wear,ce_wear,ice_wear,mguk_wear,tc_wear,eng_blown,eng_seized," +
            "tyre_set_idx,tyre_set_life"
    }

    private class PacketSlot {
        var wallMs = 0L; var monoMs = 0L; var seq = 0L; var sessionUid = 0L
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
        var fcModeLevel: ModeLevel = ModeLevel.BASE
        var fcLap = 0; var fcProgress = 0f; var fcFuelOutLap = -1
        var fcFuelLapsLeft = Float.NaN; var fcBurnPctLap = Float.NaN
        var fcTireCliffLap = -1; var fcTireCliffLapsLeft = Float.NaN; var fcTireWearPctLap = Float.NaN
        var fcLimiter: Limiter = Limiter.NONE; var fcPitBy = -1; var fcConf = 0f
        var gameTimeMs = 0; var frameId = 0; var latencyMs = -1; var queueGrowthMs = 0
        var dataAgeOk = 1; var assistEnabled = 0; var brakeCap = 1f
        var pitStatus = 0; var pitStops = 0; var tyreAge = 0; var tyreCompound = 0; var gameFuelLaps = 0f
        var brakeTrimCause = 0; var throttleTrimCause = 0
        var weather = 0; var trackTempC = 0; var airTempC = 0; var totalLaps = 0; var trackLenM = 0
        var sessionType = 0; var formula = 0; var sessionTimeLeftS = 0; var pitSpeedLimit = 0
        var safetyCar = 0; var sessionLengthRaw = 0
        var fuelMix = 0; var fuelCapKg = 0f; var maxGears = 8; var visualCompound = 0
        var powerIceW = 0f; var powerMgukW = 0f
        var ersStoreJ = 0f; var ersMode = 0; var ersHarvMgukJ = 0f; var ersHarvMguhJ = 0f; var ersDepLapJ = 0f
        var drsAllowed = 0; var drsActive = 0; var revLightsPct = 0; var engineTempC = 0
        var brkTempFL = 0; var brkTempFR = 0; var brkTempRL = 0; var brkTempRR = 0
        var tyreInFL = 0; var tyreInFR = 0; var tyreInRL = 0; var tyreInRR = 0
        var tyrePFL = 0f; var tyrePFR = 0f; var tyrePRL = 0f; var tyrePRR = 0f
        var lapDistM = 0f; var s1Ms = 0; var s2Ms = 0
        var deltaFrontS = 0f; var deltaLeaderS = 0f; var deltaBehindS = 0f
        var sector = 0; var penaltiesS = 0; var warnings = 0
        var gbDmg = 0; var engDmg = 0; var mguhWear = 0; var esWear = 0; var ceWear = 0
        var iceWear = 0; var mgukWear = 0; var tcWear = 0; var engBlown = 0; var engSeized = 0
        var tyreSetIdx = -1; var tyreSetLife = 0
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
    private var hexPacketsCaptured = 0

    private val rawSlots = Array(RAW_QUEUE) { HexSlot() }
    private val rawWallMs = LongArray(RAW_QUEUE)
    private var rawHead = 0
    private var rawCount = 0
    private var rawBytesWritten = 0L
    private var rawPacketsCaptured = 0L
    private var rawWindowUntilWallMs = 0L
    private var sessionStartWallMs = System.currentTimeMillis()
    @Volatile private var rawShed = false
    @Volatile private var csvShed = false
    @Volatile private var rotateReason: String? = null
    private var currentPartNum = 1
    private var partStartWallMs = System.currentTimeMillis()

    private val dropped = AtomicLong(0)
    private val written = AtomicLong(0)
    @Volatile private var stopRequested = false
    @Volatile private var thread: Thread? = null

    val packetsWritten: Long get() = written.get()
    val packetsDropped: Long get() = dropped.get()
    val rawCapturedCount: Long get() = rawPacketsCaptured
    val rawCapturedBytes: Long get() = rawBytesWritten

    fun start() {
        if (thread != null) return
        stopRequested = false
        sessionStartWallMs = System.currentTimeMillis()
        partStartWallMs = sessionStartWallMs
        val t = Thread({ runWriter() }, "stint-log").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        thread = t
        t.start()
    }

    fun triggerRawWindow(durationMs: Long = rawEventWindowMs) {
        val until = System.currentTimeMillis() + durationMs
        if (until > rawWindowUntilWallMs) rawWindowUntilWallMs = until
    }

    fun shedRawCapture(reason: String = "low_space") {
        if (!rawShed) {
            rawShed = true
            event("raw_capture_stopped reason=$reason bytes=$rawBytesWritten")
        }
    }

    fun shedCsvDetail(reason: String = "low_space") {
        if (!csvShed) {
            csvShed = true
            event("csv_detail_stopped reason=$reason packets_written=${written.get()}")
        }
    }

    fun requestCsvRotate(reason: String) {
        if (csvPartFactory != null) rotateReason = reason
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
        brakeTrimCause: Int = 0, throttleTrimCause: Int = 0,
        modeLevel: ModeLevel = ModeLevel.BASE
    ) {
        if (csvShed) return
        val idx: Int
        synchronized(lock) {
            if (freeTop == 0) {
                dropped.incrementAndGet()
                return
            }
            idx = freeStack[--freeTop]
        }
        val s = slots[idx]
        s.wallMs = wallMs; s.monoMs = monoMs; s.seq = seq; s.sessionUid = t.f1SessionUid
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
        s.fcMode = fc.mode; s.fcModeLevel = modeLevel; s.fcLap = fc.lap; s.fcProgress = fc.lapProgress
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

        s.weather = t.weather; s.trackTempC = t.trackTempC; s.airTempC = t.airTempC
        s.totalLaps = t.totalLaps; s.trackLenM = t.trackLengthM; s.sessionType = t.sessionType
        s.formula = t.formula; s.sessionTimeLeftS = t.sessionTimeLeftS; s.pitSpeedLimit = t.pitSpeedLimitKmh
        s.safetyCar = t.safetyCarStatus; s.sessionLengthRaw = t.sessionLengthRaw
        s.fuelMix = t.fuelMix; s.fuelCapKg = t.fuelCapacityKg; s.maxGears = t.maxGears
        s.visualCompound = t.visualTyreCompound; s.powerIceW = t.enginePowerIceW; s.powerMgukW = t.enginePowerMgukW
        s.ersStoreJ = t.ersStoreJ; s.ersMode = t.ersDeployMode
        s.ersHarvMgukJ = t.ersHarvestedMgukJ; s.ersHarvMguhJ = t.ersHarvestedMguhJ; s.ersDepLapJ = t.ersDeployedLapJ
        s.drsAllowed = t.drsAllowed; s.drsActive = t.drsActive; s.revLightsPct = t.revLightsPct
        s.engineTempC = t.engineTempC
        s.brkTempFL = t.brakeTempFL; s.brkTempFR = t.brakeTempFR; s.brkTempRL = t.brakeTempRL; s.brkTempRR = t.brakeTempRR
        s.tyreInFL = t.tyreInnerTempFL; s.tyreInFR = t.tyreInnerTempFR; s.tyreInRL = t.tyreInnerTempRL; s.tyreInRR = t.tyreInnerTempRR
        s.tyrePFL = t.tyrePressureFL; s.tyrePFR = t.tyrePressureFR; s.tyrePRL = t.tyrePressureRL; s.tyrePRR = t.tyrePressureRR
        s.lapDistM = t.lapDistanceM; s.s1Ms = t.sector1TimeMs; s.s2Ms = t.sector2TimeMs
        s.deltaFrontS = t.deltaFrontS; s.deltaLeaderS = t.deltaLeaderS; s.deltaBehindS = t.deltaBehindS
        s.sector = t.sector; s.penaltiesS = t.penaltiesS; s.warnings = t.warningsCount
        s.gbDmg = t.gearboxDamagePct; s.engDmg = t.engineDamagePct
        s.mguhWear = t.engineMguhWear; s.esWear = t.engineEsWear; s.ceWear = t.engineCeWear
        s.iceWear = t.engineIceWear; s.mgukWear = t.engineMgukWear; s.tcWear = t.engineTcWear
        s.engBlown = t.engineBlown; s.engSeized = t.engineSeized
        s.tyreSetIdx = t.fittedTyreSetIdx; s.tyreSetLife = t.fittedTyreSetLifeSpan

        synchronized(lock) {
            val tail = (pendingHead + pendingCount) % QUEUE
            pendingQueue[tail] = idx
            pendingCount++
        }
        thread?.let { LockSupport.unpark(it) }
    }

    /** Convenience / test entry point that copies [row] into a preallocated slot. */
    fun packet(row: PacketRow) {
        if (csvShed) return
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
        s.wallMs = row.wallMs; s.monoMs = row.monoMs; s.seq = row.seq; s.sessionUid = t.sessionUid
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
        s.fcMode = fc.mode; s.fcModeLevel = row.modeLevel; s.fcLap = fc.lap; s.fcProgress = fc.lapProgress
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
        s.weather = t.weather; s.trackTempC = t.trackTempC; s.airTempC = t.airTempC
        s.totalLaps = t.totalLaps; s.trackLenM = t.trackLengthM; s.sessionType = t.sessionType
        s.formula = t.formula; s.sessionTimeLeftS = t.sessionTimeLeftS; s.pitSpeedLimit = t.pitSpeedLimitKmh
        s.safetyCar = t.safetyCarStatus; s.sessionLengthRaw = t.sessionLengthRaw
        s.fuelMix = t.fuelMix; s.fuelCapKg = t.fuelCapacityKg; s.maxGears = t.maxGears
        s.visualCompound = t.visualCompound; s.powerIceW = t.powerIceW; s.powerMgukW = t.powerMgukW
        s.ersStoreJ = t.ersStoreJ; s.ersMode = t.ersDeployMode
        s.ersHarvMgukJ = t.ersHarvestedMgukJ; s.ersHarvMguhJ = t.ersHarvestedMguhJ; s.ersDepLapJ = t.ersDeployedLapJ
        s.drsAllowed = t.drsAllowed; s.drsActive = t.drsActive; s.revLightsPct = t.revLightsPct
        s.engineTempC = t.engineTempC
        s.brkTempFL = t.brkTemp[0]; s.brkTempFR = t.brkTemp[1]; s.brkTempRL = t.brkTemp[2]; s.brkTempRR = t.brkTemp[3]
        s.tyreInFL = t.tyreInTemp[0]; s.tyreInFR = t.tyreInTemp[1]; s.tyreInRL = t.tyreInTemp[2]; s.tyreInRR = t.tyreInTemp[3]
        s.tyrePFL = t.tyreP[0]; s.tyrePFR = t.tyreP[1]; s.tyrePRL = t.tyreP[2]; s.tyrePRR = t.tyreP[3]
        s.lapDistM = t.lapDistM; s.s1Ms = t.s1Ms; s.s2Ms = t.s2Ms
        s.deltaFrontS = t.deltaFrontS; s.deltaLeaderS = t.deltaLeaderS; s.deltaBehindS = t.deltaBehindS
        s.sector = t.sector; s.penaltiesS = t.penaltiesS; s.warnings = t.warnings
        s.gbDmg = t.gbDmg; s.engDmg = t.engDmg; s.mguhWear = t.mguhWear; s.esWear = t.esWear; s.ceWear = t.ceWear
        s.iceWear = t.iceWear; s.mgukWear = t.mgukWear; s.tcWear = t.tcWear; s.engBlown = t.engBlown; s.engSeized = t.engSeized
        s.tyreSetIdx = t.tyreSetIdx; s.tyreSetLife = t.tyreSetLife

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

    fun offerHexCapture(packetId: Int, buf: ByteArray, len: Int) {
        if (hexOut == null && hexOutFactory == null) return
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

    /** Queues raw UDP packet bytes under the active [RawCapturePolicy]. Zero-alloc on receiver thread. */
    fun offerRawPacket(packetId: Int, buf: ByteArray, len: Int) {
        if (rawShed || rawOutFactory == null || rawPolicy == RawCapturePolicy.PARSED_ONLY) return
        if (rawBytesWritten >= rawCapBytes) return
        val nowMs = System.currentTimeMillis()
        if (rawPolicy == RawCapturePolicy.WINDOWED) {
            val inFirst10Min = (nowMs - sessionStartWallMs) <= 600_000L
            val inEventWin = nowMs <= rawWindowUntilWallMs
            if (!inFirst10Min && !inEventWin) return
        }
        val copyLen = len.coerceIn(0, MAX_HEX_PACKET_BYTES)
        synchronized(lock) {
            if (rawCount >= RAW_QUEUE) return
            val tail = (rawHead + rawCount) % RAW_QUEUE
            val slot = rawSlots[tail]
            slot.packetId = packetId
            slot.len = copyLen
            rawWallMs[tail] = nowMs
            System.arraycopy(buf, 0, slot.bytes, 0, copyLen)
            rawCount++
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
        var curPacketsOut = packetsOut
        var pw = BufferedWriter(OutputStreamWriter(curPacketsOut, Charsets.UTF_8), 1 shl 16)
        val ew = BufferedWriter(OutputStreamWriter(eventsOut, Charsets.UTF_8), 1 shl 14)
        var hw: BufferedWriter? = hexOut?.let { BufferedWriter(OutputStreamWriter(it, Charsets.UTF_8), 1 shl 14) }
        var rw: BufferedOutputStream? = null
        val sb = StringBuilder(1280)
        try {
            ew.write("# StintPilot session log\n")
            for (line in header.lines()) {
                if (line.isNotEmpty()) ew.write("# $line\n")
            }
            ew.flush()
            pw.write(PACKET_HEADER); pw.write("\n")
            var lastFlush = System.nanoTime()

            while (true) {
                var didWork = false

                // Check CSV part rotation
                val rReason = rotateReason
                val partFactory = csvPartFactory
                val timeRotate = partFactory != null && (System.currentTimeMillis() - partStartWallMs) >= csvPartIntervalMs
                if ((rReason != null || timeRotate) && partFactory != null && !csvShed) {
                    rotateReason = null
                    val nextPart = currentPartNum + 1
                    val nextOut = runCatching { partFactory.invoke(nextPart) }.getOrNull()
                    if (nextOut != null) {
                        runCatching { pw.flush(); pw.close() }
                        curPacketsOut = nextOut
                        pw = BufferedWriter(OutputStreamWriter(curPacketsOut, Charsets.UTF_8), 1 shl 16)
                        pw.write(PACKET_HEADER); pw.write("\n")
                        currentPartNum = nextPart
                        partStartWallMs = System.currentTimeMillis()
                        ew.write(formatEvent(partStartWallMs, "csv_part_rotated part=$nextPart reason=${rReason ?: "interval"}") + "\n")
                    }
                }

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

                // 2. Drain hex captures (lazy open so never 0-byte)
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
                    val hexFac = hexOutFactory
                    if (hw == null && hexFac != null) {
                        hw = runCatching { hexFac.invoke()?.let { BufferedWriter(OutputStreamWriter(it, Charsets.UTF_8), 1 shl 14) } }.getOrNull()
                    }
                    hw?.let {
                        writeHexSlot(it, slot)
                        hexPacketsCaptured++
                    }
                }

                // 3. Drain raw binary capture (lazy open so never 0-byte)
                while (true) {
                    val slot: HexSlot?
                    var pktWall = 0L
                    synchronized(lock) {
                        if (rawCount > 0) {
                            slot = rawSlots[rawHead]
                            pktWall = rawWallMs[rawHead]
                            rawHead = (rawHead + 1) % RAW_QUEUE
                            rawCount--
                        } else {
                            slot = null
                        }
                    }
                    if (slot == null) break
                    didWork = true
                    if (!rawShed && rawBytesWritten < rawCapBytes) {
                        val rawFac = rawOutFactory
                        if (rw == null && rawFac != null) {
                            rw = runCatching { rawFac.invoke()?.let { BufferedOutputStream(it, 1 shl 15) } }.getOrNull()
                        }
                        rw?.let { out ->
                            writeRawSlot(out, pktWall, slot)
                            rawPacketsCaptured++
                        }
                    }
                }

                // 4. Drain packets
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
                    rw?.flush()
                    lastFlush = now
                }

                if (!didWork) {
                    if (stopRequested) {
                        val closeMs = System.currentTimeMillis()
                        val hexReason = if (hexPacketsCaptured == 0) "no_f1_packets" else "ok"
                        val rawReason = when {
                            rawPolicy == RawCapturePolicy.PARSED_ONLY -> "policy_parsed_only"
                            rawShed -> "storage_guard"
                            rawPacketsCaptured == 0L -> "no_packets_captured"
                            else -> "ok"
                        }
                        ew.write(formatEvent(closeMs, "hex_capture packets=$hexPacketsCaptured bytes=$hexBytesWritten reason=$hexReason") + "\n")
                        ew.write(formatEvent(closeMs, "raw_capture packets=$rawPacketsCaptured bytes=$rawBytesWritten policy=${rawPolicy.name} reason=$rawReason") + "\n")
                        ew.write(formatEvent(closeMs, "log closing packets_written=${written.get()} packets_dropped=${dropped.get()} parts=$currentPartNum") + "\n")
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
            runCatching { rw?.flush(); rw?.close() }
        }
    }

    private fun writeRawSlot(out: BufferedOutputStream, wallMs: Long, slot: HexSlot) {
        val len = slot.len
        out.write(((wallMs ushr 24) and 0xFF).toInt())
        out.write(((wallMs ushr 16) and 0xFF).toInt())
        out.write(((wallMs ushr 8) and 0xFF).toInt())
        out.write((wallMs and 0xFF).toInt())
        out.write(slot.packetId and 0xFF)
        out.write((len ushr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(slot.bytes, 0, len)
        rawBytesWritten += 7 + len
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
            .append(runId).append(',').append(s.sessionUid).append(',').append(buildVersion).append(',').append(deviceId).append(',')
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
        sb.append(',').append(s.fcMode.name).append(',').append(s.fcModeLevel.name)
            .append(',').append(s.fcLap).append(',').append(f(s.fcProgress))
            .append(',').append(s.fcFuelOutLap).append(',').append(f(s.fcFuelLapsLeft)).append(',').append(f(s.fcBurnPctLap))
            .append(',').append(s.fcTireCliffLap).append(',').append(f(s.fcTireCliffLapsLeft)).append(',').append(f(s.fcTireWearPctLap))
            .append(',').append(s.fcLimiter.name).append(',').append(s.fcPitBy).append(',').append(f(s.fcConf))
        sb.append(',').append(s.gameTimeMs).append(',').append(s.frameId)
            .append(',').append(s.latencyMs).append(',').append(s.queueGrowthMs).append(',').append(s.dataAgeOk)
            .append(',').append(s.assistEnabled).append(',').append(f(s.brakeCap))
            .append(',').append(s.pitStatus).append(',').append(s.pitStops)
            .append(',').append(s.tyreAge).append(',').append(s.tyreCompound).append(',').append(f(s.gameFuelLaps))
            .append(',').append(s.brakeTrimCause).append(',').append(s.throttleTrimCause)
        sb.append(',').append(s.weather).append(',').append(s.trackTempC).append(',').append(s.airTempC)
            .append(',').append(s.totalLaps).append(',').append(s.trackLenM).append(',').append(s.sessionType)
            .append(',').append(s.formula).append(',').append(s.sessionTimeLeftS).append(',').append(s.pitSpeedLimit)
            .append(',').append(s.safetyCar).append(',').append(s.sessionLengthRaw)
            .append(',').append(s.fuelMix).append(',').append(f(s.fuelCapKg)).append(',').append(s.maxGears)
            .append(',').append(s.visualCompound).append(',').append(f(s.powerIceW)).append(',').append(f(s.powerMgukW))
            .append(',').append(f(s.ersStoreJ)).append(',').append(s.ersMode)
            .append(',').append(f(s.ersHarvMgukJ)).append(',').append(f(s.ersHarvMguhJ)).append(',').append(f(s.ersDepLapJ))
            .append(',').append(s.drsAllowed).append(',').append(s.drsActive).append(',').append(s.revLightsPct)
            .append(',').append(s.engineTempC)
            .append(',').append(s.brkTempFL).append(',').append(s.brkTempFR).append(',').append(s.brkTempRL).append(',').append(s.brkTempRR)
            .append(',').append(s.tyreInFL).append(',').append(s.tyreInFR).append(',').append(s.tyreInRL).append(',').append(s.tyreInRR)
            .append(',').append(f(s.tyrePFL)).append(',').append(f(s.tyrePFR)).append(',').append(f(s.tyrePRL)).append(',').append(f(s.tyrePRR))
            .append(',').append(f(s.lapDistM)).append(',').append(s.s1Ms).append(',').append(s.s2Ms)
            .append(',').append(f(s.deltaFrontS)).append(',').append(f(s.deltaLeaderS)).append(',').append(f(s.deltaBehindS))
            .append(',').append(s.sector).append(',').append(s.penaltiesS).append(',').append(s.warnings)
            .append(',').append(s.gbDmg).append(',').append(s.engDmg)
            .append(',').append(s.mguhWear).append(',').append(s.esWear).append(',').append(s.ceWear)
            .append(',').append(s.iceWear).append(',').append(s.mgukWear).append(',').append(s.tcWear)
            .append(',').append(s.engBlown).append(',').append(s.engSeized)
            .append(',').append(s.tyreSetIdx).append(',').append(s.tyreSetLife)
    }

    fun formatPacket(r: PacketRow): String {
        val t = r.t
        val sb = StringBuilder(1280)
        sb.append(r.wallMs).append(',').append(r.monoMs).append(',').append(r.seq).append(',')
            .append(runId).append(',').append(t.sessionUid).append(',').append(buildVersion).append(',').append(deviceId).append(',')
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
        sb.append(',').append(c.mode.name).append(',').append(r.modeLevel.name)
            .append(',').append(c.lap).append(',').append(f(c.lapProgress))
            .append(',').append(c.fuelOutLap).append(',').append(f(c.fuelLapsLeft)).append(',').append(f(c.fuelBurnPctPerLap))
            .append(',').append(c.tireCliffLap).append(',').append(f(c.tireCliffLapsLeft)).append(',').append(f(c.tireWearPctPerLap))
            .append(',').append(c.limiter.name).append(',').append(c.pitByLap).append(',').append(f(c.confidence))
        sb.append(',').append(t.gameTimeMs).append(',').append(t.frameId)
            .append(',').append(r.latencyMs).append(',').append(r.queueGrowthMs).append(',').append(r.dataAgeOk)
            .append(',').append(r.assistEnabled).append(',').append(f(r.brakeCap))
            .append(',').append(t.pitStatus).append(',').append(t.pitStops)
            .append(',').append(t.tyreAge).append(',').append(t.tyreCompound).append(',').append(f(t.gameFuelLaps))
            .append(',').append(r.brakeTrimCause).append(',').append(r.throttleTrimCause)
        sb.append(',').append(t.weather).append(',').append(t.trackTempC).append(',').append(t.airTempC)
            .append(',').append(t.totalLaps).append(',').append(t.trackLengthM).append(',').append(t.sessionType)
            .append(',').append(t.formula).append(',').append(t.sessionTimeLeftS).append(',').append(t.pitSpeedLimitKmh)
            .append(',').append(t.safetyCarStatus).append(',').append(t.sessionLengthRaw)
            .append(',').append(t.fuelMix).append(',').append(f(t.fuelCapacityKg)).append(',').append(t.maxGears)
            .append(',').append(t.visualCompound).append(',').append(f(t.powerIceW)).append(',').append(f(t.powerMgukW))
            .append(',').append(f(t.ersStoreJ)).append(',').append(t.ersDeployMode)
            .append(',').append(f(t.ersHarvestedMgukJ)).append(',').append(f(t.ersHarvestedMguhJ)).append(',').append(f(t.ersDeployedLapJ))
            .append(',').append(t.drsAllowed).append(',').append(t.drsActive).append(',').append(t.revLightsPct)
            .append(',').append(t.engineTempC)
            .append(',').append(t.brkTemp[0]).append(',').append(t.brkTemp[1]).append(',').append(t.brkTemp[2]).append(',').append(t.brkTemp[3])
            .append(',').append(t.tyreInTemp[0]).append(',').append(t.tyreInTemp[1]).append(',').append(t.tyreInTemp[2]).append(',').append(t.tyreInTemp[3])
            .append(',').append(f(t.tyreP[0])).append(',').append(f(t.tyreP[1])).append(',').append(f(t.tyreP[2])).append(',').append(f(t.tyreP[3]))
            .append(',').append(f(t.lapDistM)).append(',').append(t.s1Ms).append(',').append(t.s2Ms)
            .append(',').append(f(t.deltaFrontS)).append(',').append(f(t.deltaLeaderS)).append(',').append(f(t.deltaBehindS))
            .append(',').append(t.sector).append(',').append(t.penaltiesS).append(',').append(t.warnings)
            .append(',').append(t.gbDmg).append(',').append(t.engDmg)
            .append(',').append(t.mguhWear).append(',').append(t.esWear).append(',').append(t.ceWear)
            .append(',').append(t.iceWear).append(',').append(t.mgukWear).append(',').append(t.tcWear)
            .append(',').append(t.engBlown).append(',').append(t.engSeized)
            .append(',').append(t.tyreSetIdx).append(',').append(t.tyreSetLife)
        return sb.toString()
    }
}
