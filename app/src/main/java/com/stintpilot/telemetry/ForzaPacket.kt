package com.stintpilot.telemetry

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Byte offsets inside the Forza "Data Out" UDP packet (little-endian).
 */
object ForzaOffsets {
    const val PACKET_LENGTH = 324
    const val PACKET_LENGTH_SHORT = 323
    const val PACKET_LENGTH_MAX = 1500

    const val IS_RACE_ON = 0            // S32
    const val TIMESTAMP_MS = 4          // U32
    const val ENGINE_MAX_RPM = 8        // F32
    const val ENGINE_IDLE_RPM = 12      // F32
    const val CURRENT_RPM = 16          // F32
    const val YAW = 56                  // F32 rad
    const val PITCH = 60                // F32 rad
    const val ROLL = 64                 // F32 rad
    const val TIRE_SLIP_RATIO_FL = 84   // F32
    const val WHEEL_SPEED_FL = 100      // F32 rad/s, FL FR RL RR
    const val TIRE_COMBINED_SLIP_FL = 180
    const val ACCELERATION_X = 20       // F32 m/s^2
    const val ACCELERATION_Y = 24       // F32
    const val ACCELERATION_Z = 28       // F32
    const val VELOCITY_X = 32           // F32
    const val VELOCITY_Y = 36           // F32
    const val VELOCITY_Z = 40           // F32
    const val ANGULAR_VELOCITY_Y = 48   // F32 rad/s
    const val TIRE_SLIP_ANGLE_FL = 164  // F32
    const val TIRE_SLIP_ANGLE_FR = 168
    const val TIRE_SLIP_ANGLE_RL = 172
    const val TIRE_SLIP_ANGLE_RR = 176
    const val CAR_ORDINAL = 212         // S32
    const val SPEED = 256               // F32 m/s
    const val ACCEL = 315               // U8
    const val BRAKE = 316               // U8
    const val CLUTCH = 317              // U8
    const val HANDBRAKE = 318           // U8
    const val GEAR = 319                // U8
    const val STEER = 320               // S8

    const val HORIZON_GAP = 12
    const val SPEED_MOTORSPORT = SPEED - HORIZON_GAP
    const val ACCEL_MOTORSPORT = ACCEL - HORIZON_GAP
    const val BRAKE_MOTORSPORT = BRAKE - HORIZON_GAP
    const val CLUTCH_MOTORSPORT = CLUTCH - HORIZON_GAP
    const val HANDBRAKE_MOTORSPORT = HANDBRAKE - HORIZON_GAP
    const val GEAR_MOTORSPORT = GEAR - HORIZON_GAP
    const val STEER_MOTORSPORT = STEER - HORIZON_GAP

    const val POWER_MS = 248            // F32 W
    const val TORQUE_MS = 252           // F32 Nm
    const val TIRE_TEMP_FL_MS = 256     // F32, FL FR RL RR
    const val BOOST_MS = 272            // F32
    const val FUEL_MS = 276             // F32, 0..1
    const val DISTANCE_MS = 280         // F32 m
    const val BEST_LAP_MS = 284         // F32 s
    const val LAST_LAP_MS = 288         // F32 s
    const val CUR_LAP_MS = 292          // F32 s
    const val RACE_TIME_MS = 296        // F32 s
    const val LAP_NUMBER_MS = 300       // U16, zero-based
    const val RACE_POSITION_MS = 302    // U8
    const val TIRE_WEAR_FL_FM = 311     // F32 x4
    const val TRACK_ORDINAL_FM = 327    // S32
    const val FM2023_LENGTH = 331

    const val MIN_BYTES_READ = STEER + 1
    const val MIN_CORE_BYTES = ANGULAR_VELOCITY_Y + 4
}

/**
 * Preallocated, mutable parsed packet. Zero allocation on the hot path.
 */
class ForzaTelemetry {
    @JvmField var raceOn: Int = 0
    @JvmField var timestampMs: Int = 0
    @JvmField var accX: Float = 0f
    @JvmField var accY: Float = 0f
    @JvmField var accZ: Float = 0f
    @JvmField var vx: Float = 0f
    @JvmField var vy: Float = 0f
    @JvmField var vz: Float = 0f
    @JvmField var angVelY: Float = 0f
    @JvmField var speed: Float = 0f
    @JvmField var slipFL: Float = 0f
    @JvmField var slipFR: Float = 0f
    @JvmField var slipRL: Float = 0f
    @JvmField var slipRR: Float = 0f
    @JvmField var carOrdinal: Int = 0
    @JvmField var accel: Int = 0
    @JvmField var brake: Int = 0
    @JvmField var clutch: Int = 0
    @JvmField var handBrake: Int = 0
    @JvmField var gear: Int = 0
    @JvmField var steer: Int = 0
    @JvmField var rpm: Float = 0f
    @JvmField var rpmMax: Float = 0f
    @JvmField var rpmIdle: Float = 0f
    @JvmField var yaw: Float = 0f
    @JvmField var pitch: Float = 0f
    @JvmField var roll: Float = 0f
    @JvmField var ratioFL: Float = 0f
    @JvmField var ratioFR: Float = 0f
    @JvmField var ratioRL: Float = 0f
    @JvmField var ratioRR: Float = 0f
    @JvmField var wheelSpeedFL: Float = 0f
    @JvmField var wheelSpeedFR: Float = 0f
    @JvmField var wheelSpeedRL: Float = 0f
    @JvmField var wheelSpeedRR: Float = 0f
    @JvmField var combinedFL: Float = 0f
    @JvmField var combinedFR: Float = 0f
    @JvmField var combinedRL: Float = 0f
    @JvmField var combinedRR: Float = 0f
    @JvmField var power: Float = 0f
    @JvmField var torque: Float = 0f
    @JvmField var tempFL: Float = 0f
    @JvmField var tempFR: Float = 0f
    @JvmField var tempRL: Float = 0f
    @JvmField var tempRR: Float = 0f
    @JvmField var fuel: Float = 0f
    @JvmField var distance: Float = 0f
    @JvmField var bestLapS: Float = 0f
    @JvmField var lastLapS: Float = 0f
    @JvmField var curLapS: Float = 0f
    @JvmField var raceTimeS: Float = 0f
    @JvmField var lapNumber: Int = 0
    @JvmField var racePosition: Int = 0
    @JvmField var wearFL: Float = 0f
    @JvmField var wearFR: Float = 0f
    @JvmField var wearRL: Float = 0f
    @JvmField var wearRR: Float = 0f
    @JvmField var trackOrdinal: Int = 0
    @JvmField var game: Int = GameKind.UNKNOWN
    @JvmField var packetLength: Int = 0
    @JvmField var layoutGap: Int = 0
    @JvmField var rxNs: Long = 0L
    @JvmField var seq: Long = 0L

    // ---- Section 7C/7D F1 strategy & session fields ----
    @JvmField var pitStatus: Int = 0
    @JvmField var pitStops: Int = 0
    @JvmField var lapInvalid: Int = 0
    @JvmField var gameFuelLapsLeft: Float = 0f
    @JvmField var tyreCompound: Int = 0
    @JvmField var tyreAgeLaps: Int = 0
    @JvmField var netGameFlag: Int = -1
    @JvmField var f1SessionUid: Long = 0L
    @JvmField var frameId: Int = 0
    @JvmField var f1ParseIssueMask: Int = 0
    @JvmField var rewindCount: Int = 0
    @JvmField var f1LastSessionTimeMs: Int = -1
    @JvmField var f1RewindAckLap: Int = 0

    // ---- Section 10A F1 25 extended telemetry fields (Appendix A) ----
    @JvmField var weather: Int = 0
    @JvmField var trackTempC: Int = 0
    @JvmField var airTempC: Int = 0
    @JvmField var totalLaps: Int = 0
    @JvmField var trackLengthM: Int = 0
    @JvmField var sessionType: Int = 0
    @JvmField var formula: Int = 0
    @JvmField var sessionTimeLeftS: Int = 0
    @JvmField var sessionDurationS: Int = 0
    @JvmField var pitSpeedLimitKmh: Int = 0
    @JvmField var gamePaused: Int = 0
    @JvmField var safetyCarStatus: Int = 0
    @JvmField var sessionLengthRaw: Int = 0
    @JvmField var gameMode: Int = 0
    @JvmField var ruleSet: Int = 0
    @JvmField var pitWindowIdealLap: Int = 0
    @JvmField var pitWindowLatestLap: Int = 0
    @JvmField var sector2StartM: Float = 0f
    @JvmField var sector3StartM: Float = 0f
    @JvmField var fuelMix: Int = 0
    @JvmField var fuelCapacityKg: Float = 0f
    @JvmField var maxGears: Int = 8
    @JvmField var visualTyreCompound: Int = 0
    @JvmField var enginePowerIceW: Float = 0f
    @JvmField var enginePowerMgukW: Float = 0f
    @JvmField var ersStoreJ: Float = 0f
    @JvmField var ersDeployMode: Int = 0
    @JvmField var ersHarvestedMgukJ: Float = 0f
    @JvmField var ersHarvestedMguhJ: Float = 0f
    @JvmField var ersDeployedLapJ: Float = 0f
    @JvmField var drsAllowed: Int = 0
    @JvmField var drsActive: Int = 0
    @JvmField var revLightsPct: Int = 0
    @JvmField var engineTempC: Int = 0
    @JvmField var brakeTempFL: Int = 0
    @JvmField var brakeTempFR: Int = 0
    @JvmField var brakeTempRL: Int = 0
    @JvmField var brakeTempRR: Int = 0
    @JvmField var tyreInnerTempFL: Int = 0
    @JvmField var tyreInnerTempFR: Int = 0
    @JvmField var tyreInnerTempRL: Int = 0
    @JvmField var tyreInnerTempRR: Int = 0
    @JvmField var tyrePressureFL: Float = 0f
    @JvmField var tyrePressureFR: Float = 0f
    @JvmField var tyrePressureRL: Float = 0f
    @JvmField var tyrePressureRR: Float = 0f
    @JvmField var lapDistanceM: Float = 0f
    @JvmField var sector1TimeMs: Int = 0
    @JvmField var sector2TimeMs: Int = 0
    @JvmField var deltaFrontS: Float = 0f
    @JvmField var deltaLeaderS: Float = 0f
    @JvmField var deltaBehindS: Float = 0f
    @JvmField var sector: Int = 0
    @JvmField var penaltiesS: Int = 0
    @JvmField var warningsCount: Int = 0
    @JvmField var gridPosition: Int = 0
    @JvmField var sessionTimeS: Float = 0f
    @JvmField var wingDamageFLPct: Int = 0
    @JvmField var wingDamageFRPct: Int = 0
    @JvmField var rearWingDamagePct: Int = 0
    @JvmField var gearboxDamagePct: Int = 0
    @JvmField var engineDamagePct: Int = 0
    @JvmField var engineMguhWear: Int = 0
    @JvmField var engineEsWear: Int = 0
    @JvmField var engineCeWear: Int = 0
    @JvmField var engineIceWear: Int = 0
    @JvmField var engineMgukWear: Int = 0
    @JvmField var engineTcWear: Int = 0
    @JvmField var engineBlown: Int = 0
    @JvmField var engineSeized: Int = 0
    @JvmField var fittedTyreSetIdx: Int = -1
    @JvmField var fittedTyreSetLifeSpan: Int = 0

    fun clear() {
        raceOn = 0; timestampMs = 0
        accX = 0f; accY = 0f; accZ = 0f
        vx = 0f; vy = 0f; vz = 0f; angVelY = 0f; speed = 0f
        slipFL = 0f; slipFR = 0f; slipRL = 0f; slipRR = 0f
        carOrdinal = 0; accel = 0; brake = 0; clutch = 0; handBrake = 0; gear = 0; steer = 0
        rpm = 0f; rpmMax = 0f; rpmIdle = 0f; yaw = 0f; pitch = 0f; roll = 0f
        ratioFL = 0f; ratioFR = 0f; ratioRL = 0f; ratioRR = 0f
        wheelSpeedFL = 0f; wheelSpeedFR = 0f; wheelSpeedRL = 0f; wheelSpeedRR = 0f
        combinedFL = 0f; combinedFR = 0f; combinedRL = 0f; combinedRR = 0f
        power = 0f; torque = 0f; tempFL = 0f; tempFR = 0f; tempRL = 0f; tempRR = 0f
        fuel = 0f; distance = 0f; bestLapS = 0f; lastLapS = 0f; curLapS = 0f; raceTimeS = 0f
        lapNumber = 0; racePosition = 0; wearFL = 0f; wearFR = 0f; wearRL = 0f; wearRR = 0f
        trackOrdinal = 0; game = GameKind.UNKNOWN
        packetLength = 0; layoutGap = 0; rxNs = 0L; seq = 0L
        pitStatus = 0; pitStops = 0; lapInvalid = 0
        gameFuelLapsLeft = 0f; tyreCompound = 0; tyreAgeLaps = 0
        netGameFlag = -1; f1SessionUid = 0L; frameId = 0; f1ParseIssueMask = 0
        rewindCount = 0; f1LastSessionTimeMs = -1; f1RewindAckLap = 0

        weather = 0; trackTempC = 0; airTempC = 0; totalLaps = 0; trackLengthM = 0
        sessionType = 0; formula = 0; sessionTimeLeftS = 0; sessionDurationS = 0
        pitSpeedLimitKmh = 0; gamePaused = 0; safetyCarStatus = 0
        sessionLengthRaw = 0; gameMode = 0; ruleSet = 0
        pitWindowIdealLap = 0; pitWindowLatestLap = 0
        sector2StartM = 0f; sector3StartM = 0f
        fuelMix = 0; fuelCapacityKg = 0f; maxGears = 8; visualTyreCompound = 0
        enginePowerIceW = 0f; enginePowerMgukW = 0f; ersStoreJ = 0f; ersDeployMode = 0
        ersHarvestedMgukJ = 0f; ersHarvestedMguhJ = 0f; ersDeployedLapJ = 0f
        drsAllowed = 0; drsActive = 0; revLightsPct = 0; engineTempC = 0
        brakeTempFL = 0; brakeTempFR = 0; brakeTempRL = 0; brakeTempRR = 0
        tyreInnerTempFL = 0; tyreInnerTempFR = 0; tyreInnerTempRL = 0; tyreInnerTempRR = 0
        tyrePressureFL = 0f; tyrePressureFR = 0f; tyrePressureRL = 0f; tyrePressureRR = 0f
        lapDistanceM = 0f; sector1TimeMs = 0; sector2TimeMs = 0
        deltaFrontS = 0f; deltaLeaderS = 0f; deltaBehindS = 0f
        sector = 0; penaltiesS = 0; warningsCount = 0; gridPosition = 0
        sessionTimeS = 0f
        wingDamageFLPct = 0; wingDamageFRPct = 0; rearWingDamagePct = 0
        gearboxDamagePct = 0; engineDamagePct = 0
        engineMguhWear = 0; engineEsWear = 0; engineCeWear = 0
        engineIceWear = 0; engineMgukWear = 0; engineTcWear = 0
        engineBlown = 0; engineSeized = 0
        fittedTyreSetIdx = -1; fittedTyreSetLifeSpan = 0
    }

    fun copyFrom(o: ForzaTelemetry) {
        raceOn = o.raceOn; timestampMs = o.timestampMs
        accX = o.accX; accY = o.accY; accZ = o.accZ
        vx = o.vx; vy = o.vy; vz = o.vz; angVelY = o.angVelY; speed = o.speed
        slipFL = o.slipFL; slipFR = o.slipFR; slipRL = o.slipRL; slipRR = o.slipRR
        carOrdinal = o.carOrdinal; accel = o.accel; brake = o.brake; clutch = o.clutch
        handBrake = o.handBrake; gear = o.gear; steer = o.steer
        rpm = o.rpm; rpmMax = o.rpmMax; rpmIdle = o.rpmIdle
        yaw = o.yaw; pitch = o.pitch; roll = o.roll
        ratioFL = o.ratioFL; ratioFR = o.ratioFR; ratioRL = o.ratioRL; ratioRR = o.ratioRR
        wheelSpeedFL = o.wheelSpeedFL; wheelSpeedFR = o.wheelSpeedFR
        wheelSpeedRL = o.wheelSpeedRL; wheelSpeedRR = o.wheelSpeedRR
        combinedFL = o.combinedFL; combinedFR = o.combinedFR
        combinedRL = o.combinedRL; combinedRR = o.combinedRR
        power = o.power; torque = o.torque
        tempFL = o.tempFL; tempFR = o.tempFR; tempRL = o.tempRL; tempRR = o.tempRR
        fuel = o.fuel; distance = o.distance
        bestLapS = o.bestLapS; lastLapS = o.lastLapS; curLapS = o.curLapS; raceTimeS = o.raceTimeS
        lapNumber = o.lapNumber; racePosition = o.racePosition
        wearFL = o.wearFL; wearFR = o.wearFR; wearRL = o.wearRL; wearRR = o.wearRR
        trackOrdinal = o.trackOrdinal; game = o.game
        packetLength = o.packetLength; layoutGap = o.layoutGap; rxNs = o.rxNs; seq = o.seq
        pitStatus = o.pitStatus; pitStops = o.pitStops; lapInvalid = o.lapInvalid
        gameFuelLapsLeft = o.gameFuelLapsLeft; tyreCompound = o.tyreCompound; tyreAgeLaps = o.tyreAgeLaps
        netGameFlag = o.netGameFlag; f1SessionUid = o.f1SessionUid; frameId = o.frameId
        f1ParseIssueMask = o.f1ParseIssueMask
        rewindCount = o.rewindCount; f1LastSessionTimeMs = o.f1LastSessionTimeMs; f1RewindAckLap = o.f1RewindAckLap

        weather = o.weather; trackTempC = o.trackTempC; airTempC = o.airTempC
        totalLaps = o.totalLaps; trackLengthM = o.trackLengthM
        sessionType = o.sessionType; formula = o.formula
        sessionTimeLeftS = o.sessionTimeLeftS; sessionDurationS = o.sessionDurationS
        pitSpeedLimitKmh = o.pitSpeedLimitKmh; gamePaused = o.gamePaused; safetyCarStatus = o.safetyCarStatus
        sessionLengthRaw = o.sessionLengthRaw; gameMode = o.gameMode; ruleSet = o.ruleSet
        pitWindowIdealLap = o.pitWindowIdealLap; pitWindowLatestLap = o.pitWindowLatestLap
        sector2StartM = o.sector2StartM; sector3StartM = o.sector3StartM
        fuelMix = o.fuelMix; fuelCapacityKg = o.fuelCapacityKg; maxGears = o.maxGears
        visualTyreCompound = o.visualTyreCompound
        enginePowerIceW = o.enginePowerIceW; enginePowerMgukW = o.enginePowerMgukW
        ersStoreJ = o.ersStoreJ; ersDeployMode = o.ersDeployMode
        ersHarvestedMgukJ = o.ersHarvestedMgukJ; ersHarvestedMguhJ = o.ersHarvestedMguhJ
        ersDeployedLapJ = o.ersDeployedLapJ; drsAllowed = o.drsAllowed
        drsActive = o.drsActive; revLightsPct = o.revLightsPct; engineTempC = o.engineTempC
        brakeTempFL = o.brakeTempFL; brakeTempFR = o.brakeTempFR; brakeTempRL = o.brakeTempRL; brakeTempRR = o.brakeTempRR
        tyreInnerTempFL = o.tyreInnerTempFL; tyreInnerTempFR = o.tyreInnerTempFR
        tyreInnerTempRL = o.tyreInnerTempRL; tyreInnerTempRR = o.tyreInnerTempRR
        tyrePressureFL = o.tyrePressureFL; tyrePressureFR = o.tyrePressureFR
        tyrePressureRL = o.tyrePressureRL; tyrePressureRR = o.tyrePressureRR
        lapDistanceM = o.lapDistanceM; sector1TimeMs = o.sector1TimeMs; sector2TimeMs = o.sector2TimeMs
        deltaFrontS = o.deltaFrontS; deltaLeaderS = o.deltaLeaderS; deltaBehindS = o.deltaBehindS
        sector = o.sector; penaltiesS = o.penaltiesS; warningsCount = o.warningsCount; gridPosition = o.gridPosition
        sessionTimeS = o.sessionTimeS
        wingDamageFLPct = o.wingDamageFLPct; wingDamageFRPct = o.wingDamageFRPct; rearWingDamagePct = o.rearWingDamagePct
        gearboxDamagePct = o.gearboxDamagePct; engineDamagePct = o.engineDamagePct
        engineMguhWear = o.engineMguhWear; engineEsWear = o.engineEsWear; engineCeWear = o.engineCeWear
        engineIceWear = o.engineIceWear; engineMgukWear = o.engineMgukWear; engineTcWear = o.engineTcWear
        engineBlown = o.engineBlown; engineSeized = o.engineSeized
        fittedTyreSetIdx = o.fittedTyreSetIdx; fittedTyreSetLifeSpan = o.fittedTyreSetLifeSpan
    }
}

object GameKind {
    const val UNKNOWN = 0
    const val FORZA_HORIZON = 1
    const val FORZA_MOTORSPORT = 2
    const val F1 = 3
    const val DIRT = 4
}

object ForzaPacket {
    const val OK = 0
    const val BAD_LENGTH = 1
    const val NOT_FINITE = 2
    const val PARTIAL = 3

    private const val F1_PACKET_MOTION = 0
    private const val F1_PACKET_SESSION = 1
    private const val F1_PACKET_LAP_DATA = 2
    private const val F1_PACKET_EVENT = 3
    private const val F1_PACKET_CAR_TELEMETRY = 6
    private const val F1_PACKET_CAR_STATUS = 7
    private const val F1_PACKET_CAR_DAMAGE = 10
    private const val F1_PACKET_SESSION_HISTORY = 11
    private const val F1_PACKET_TYRE_SETS = 12
    private const val F1_PACKET_MOTION_EX = 13
    private const val F1_PACKET_LAP_POSITIONS = 15

    private const val F1_25_SESSION_LEN = 753
    private const val F1_25_LAP_DATA_LEN = 1285
    private const val F1_25_LAP_DATA_STRIDE = 57
    private const val F1_25_CAR_TELEMETRY_LEN = 1352
    private const val F1_25_CAR_STATUS_LEN = 1239
    private const val F1_25_CAR_STATUS_STRIDE = 55
    private const val F1_25_CAR_DAMAGE_LEN = 1041
    private const val F1_25_CAR_DAMAGE_STRIDE = 46
    private const val F1_25_TYRE_SETS_LEN = 231
    private const val F1_MAX_CARS = 22
    private const val F1_MOTION_CAR_BYTES = 60
    private const val DIRT_PACKET_LENGTH = 264

    fun isF1Packet(buf: ByteArray, length: Int): Boolean {
        val len = if (length > buf.size) buf.size else length
        return len >= 2 && u16(buf, 0, len) in 2019..2030
    }

    fun f1PacketId(buf: ByteArray, length: Int): Int {
        val len = if (length > buf.size) buf.size else length
        if (len < 7) return -1
        val fmt = u16(buf, 0, len)
        return u8(buf, if (fmt >= 2023) 6 else 5, len)
    }

    fun isUsable(code: Int): Boolean = code == OK || code == PARTIAL

    fun reasonText(code: Int): String = when (code) {
        OK -> "ok"
        BAD_LENGTH -> "too short to hold any telemetry"
        NOT_FINITE -> "NaN/Infinity"
        PARTIAL -> "short packet, some fields missing"
        else -> "unknown"
    }

    fun parse(buf: ByteArray, length: Int, out: ForzaTelemetry): Int {
        val len = if (length > buf.size) buf.size else length
        if (len < ForzaOffsets.MIN_CORE_BYTES) return BAD_LENGTH

        val maybeF1Format = u16(buf, 0, len)
        if (maybeF1Format in 2019..2030) {
            return parseF1(buf, len, maybeF1Format, out)
        }

        if (len == DIRT_PACKET_LENGTH && isDirtPacket(buf, len)) {
            return parseDirt(buf, len, out)
        }

        out.packetLength = len
        out.raceOn = s32(buf, ForzaOffsets.IS_RACE_ON, len)
        out.timestampMs = s32(buf, ForzaOffsets.TIMESTAMP_MS, len)
        out.accX = f32(buf, ForzaOffsets.ACCELERATION_X, len)
        out.accY = f32(buf, ForzaOffsets.ACCELERATION_Y, len)
        out.accZ = f32(buf, ForzaOffsets.ACCELERATION_Z, len)
        out.vx = f32(buf, ForzaOffsets.VELOCITY_X, len)
        out.vy = f32(buf, ForzaOffsets.VELOCITY_Y, len)
        out.vz = f32(buf, ForzaOffsets.VELOCITY_Z, len)
        out.angVelY = f32(buf, ForzaOffsets.ANGULAR_VELOCITY_Y, len)
        out.slipFL = f32(buf, ForzaOffsets.TIRE_SLIP_ANGLE_FL, len)
        out.slipFR = f32(buf, ForzaOffsets.TIRE_SLIP_ANGLE_FR, len)
        out.slipRL = f32(buf, ForzaOffsets.TIRE_SLIP_ANGLE_RL, len)
        out.slipRR = f32(buf, ForzaOffsets.TIRE_SLIP_ANGLE_RR, len)
        out.carOrdinal = s32(buf, ForzaOffsets.CAR_ORDINAL, len)

        val gap = chooseGap(buf, len, out.vx, out.vz)
        out.layoutGap = gap
        val speedOff = ForzaOffsets.SPEED_MOTORSPORT + gap
        val speedPresent = speedOff + 4 <= len
        out.speed = if (speedPresent) f32(buf, speedOff, len) else hypot(out.vx, out.vz)
        out.accel = u8(buf, ForzaOffsets.ACCEL_MOTORSPORT + gap, len)
        out.brake = u8(buf, ForzaOffsets.BRAKE_MOTORSPORT + gap, len)
        out.clutch = u8(buf, ForzaOffsets.CLUTCH_MOTORSPORT + gap, len)
        out.handBrake = u8(buf, ForzaOffsets.HANDBRAKE_MOTORSPORT + gap, len)
        out.gear = u8(buf, ForzaOffsets.GEAR_MOTORSPORT + gap, len)
        out.steer = s8(buf, ForzaOffsets.STEER_MOTORSPORT + gap, len)

        out.game = if (gap == ForzaOffsets.HORIZON_GAP) GameKind.FORZA_HORIZON else GameKind.FORZA_MOTORSPORT
        out.rpmMax = f32(buf, ForzaOffsets.ENGINE_MAX_RPM, len)
        out.rpmIdle = f32(buf, ForzaOffsets.ENGINE_IDLE_RPM, len)
        out.rpm = f32(buf, ForzaOffsets.CURRENT_RPM, len)
        out.yaw = f32(buf, ForzaOffsets.YAW, len)
        out.pitch = f32(buf, ForzaOffsets.PITCH, len)
        out.roll = f32(buf, ForzaOffsets.ROLL, len)
        out.ratioFL = f32(buf, ForzaOffsets.TIRE_SLIP_RATIO_FL, len)
        out.ratioFR = f32(buf, ForzaOffsets.TIRE_SLIP_RATIO_FL + 4, len)
        out.ratioRL = f32(buf, ForzaOffsets.TIRE_SLIP_RATIO_FL + 8, len)
        out.ratioRR = f32(buf, ForzaOffsets.TIRE_SLIP_RATIO_FL + 12, len)
        out.wheelSpeedFL = f32(buf, ForzaOffsets.WHEEL_SPEED_FL, len)
        out.wheelSpeedFR = f32(buf, ForzaOffsets.WHEEL_SPEED_FL + 4, len)
        out.wheelSpeedRL = f32(buf, ForzaOffsets.WHEEL_SPEED_FL + 8, len)
        out.wheelSpeedRR = f32(buf, ForzaOffsets.WHEEL_SPEED_FL + 12, len)
        out.combinedFL = f32(buf, ForzaOffsets.TIRE_COMBINED_SLIP_FL, len)
        out.combinedFR = f32(buf, ForzaOffsets.TIRE_COMBINED_SLIP_FL + 4, len)
        out.combinedRL = f32(buf, ForzaOffsets.TIRE_COMBINED_SLIP_FL + 8, len)
        out.combinedRR = f32(buf, ForzaOffsets.TIRE_COMBINED_SLIP_FL + 12, len)
        out.power = f32(buf, ForzaOffsets.POWER_MS + gap, len)
        out.torque = f32(buf, ForzaOffsets.TORQUE_MS + gap, len)
        out.tempFL = f32(buf, ForzaOffsets.TIRE_TEMP_FL_MS + gap, len)
        out.tempFR = f32(buf, ForzaOffsets.TIRE_TEMP_FL_MS + gap + 4, len)
        out.tempRL = f32(buf, ForzaOffsets.TIRE_TEMP_FL_MS + gap + 8, len)
        out.tempRR = f32(buf, ForzaOffsets.TIRE_TEMP_FL_MS + gap + 12, len)
        out.fuel = f32(buf, ForzaOffsets.FUEL_MS + gap, len)
        out.distance = f32(buf, ForzaOffsets.DISTANCE_MS + gap, len)
        out.bestLapS = f32(buf, ForzaOffsets.BEST_LAP_MS + gap, len)
        out.lastLapS = f32(buf, ForzaOffsets.LAST_LAP_MS + gap, len)
        out.curLapS = f32(buf, ForzaOffsets.CUR_LAP_MS + gap, len)
        out.raceTimeS = f32(buf, ForzaOffsets.RACE_TIME_MS + gap, len)
        out.lapNumber = u16(buf, ForzaOffsets.LAP_NUMBER_MS + gap, len)
        out.racePosition = u8(buf, ForzaOffsets.RACE_POSITION_MS + gap, len)
        if (gap == 0 && len >= ForzaOffsets.FM2023_LENGTH) {
            out.wearFL = f32(buf, ForzaOffsets.TIRE_WEAR_FL_FM, len)
            out.wearFR = f32(buf, ForzaOffsets.TIRE_WEAR_FL_FM + 4, len)
            out.wearRL = f32(buf, ForzaOffsets.TIRE_WEAR_FL_FM + 8, len)
            out.wearRR = f32(buf, ForzaOffsets.TIRE_WEAR_FL_FM + 12, len)
            out.trackOrdinal = s32(buf, ForzaOffsets.TRACK_ORDINAL_FM, len)
        } else {
            out.wearFL = 0f; out.wearFR = 0f; out.wearRL = 0f; out.wearRR = 0f; out.trackOrdinal = 0
        }

        return if (ForzaOffsets.STEER_MOTORSPORT + gap + 1 <= len) OK else PARTIAL
    }

    private fun parseF1(buf: ByteArray, len: Int, format: Int, out: ForzaTelemetry): Int {
        if (out.game != GameKind.F1) out.clear()
        out.game = GameKind.F1
        out.packetLength = len
        out.raceOn = 1

        val headerBytes = when {
            format >= 2023 -> 29
            format >= 2020 -> 24
            else -> 23
        }
        val packetId = u8(buf, if (format >= 2023) 6 else 5, len)
        val sessionUid = if (format >= 2023) u64(buf, 7, len) else 0L
        val sessionTime = f32(buf, if (format >= 2023) 15 else 14, len)
        out.sessionTimeS = sessionTime
        out.timestampMs = (sessionTime * 1000f).toInt()
        if (format >= 2023) {
            out.frameId = s32(buf, 19, len)
        }
        val playerIdx = u8(buf, if (format >= 2023) 27 else 22, len).coerceIn(0, F1_MAX_CARS - 1)

        if (format >= 2023) {
            if (sessionUid != out.f1SessionUid) {
                out.f1SessionUid = sessionUid
                out.f1LastSessionTimeMs = out.timestampMs
                out.rewindCount = 0
                out.f1RewindAckLap = 0
                out.lapNumber = 0
                out.bestLapS = 0f
                out.lastLapS = 0f
            } else if (out.f1LastSessionTimeMs >= 0 && out.timestampMs < out.f1LastSessionTimeMs - 1000) {
                out.rewindCount++
                out.f1LastSessionTimeMs = out.timestampMs
            } else if (out.timestampMs > out.f1LastSessionTimeMs) {
                out.f1LastSessionTimeMs = out.timestampMs
            }
        } else {
            if (out.f1LastSessionTimeMs >= 0 && out.timestampMs < out.f1LastSessionTimeMs - 1000) {
                out.rewindCount++
                out.f1LastSessionTimeMs = out.timestampMs
            } else if (out.timestampMs > out.f1LastSessionTimeMs) {
                out.f1LastSessionTimeMs = out.timestampMs
            }
        }

        if (packetId == F1_PACKET_MOTION) {
            val base = headerBytes + playerIdx * F1_MOTION_CAR_BYTES
            if (base + F1_MOTION_CAR_BYTES <= len) {
                val wvx = f32(buf, base + 12, len)
                val wvy = f32(buf, base + 16, len)
                val wvz = f32(buf, base + 20, len)
                val fx = s16(buf, base + 24, len) / 32767f
                val fy = s16(buf, base + 26, len) / 32767f
                val fz = s16(buf, base + 28, len) / 32767f
                val rx = s16(buf, base + 30, len) / 32767f
                val ry = s16(buf, base + 32, len) / 32767f
                val rz = s16(buf, base + 34, len) / 32767f
                out.vx = wvx * rx + wvy * ry + wvz * rz
                out.vy = wvy
                out.vz = wvx * fx + wvy * fy + wvz * fz
                out.speed = hypot(out.vx, out.vz)
                out.accX = f32(buf, base + 36, len) * 9.81f
                out.accZ = f32(buf, base + 40, len) * 9.81f
                out.yaw = f32(buf, base + 48, len)
                out.pitch = f32(buf, base + 52, len)
                out.roll = f32(buf, base + 56, len)

                if (format <= 2022) {
                    val cars = if (format == 2019) 20 else F1_MAX_CARS
                    val trailer = headerBytes + cars * F1_MOTION_CAR_BYTES
                    if (trailer + 100 <= len) {
                        out.wheelSpeedRL = f32(buf, trailer + 48, len)
                        out.wheelSpeedRR = f32(buf, trailer + 52, len)
                        out.wheelSpeedFL = f32(buf, trailer + 56, len)
                        out.wheelSpeedFR = f32(buf, trailer + 60, len)
                        val rRL = f32(buf, trailer + 64, len)
                        val rRR = f32(buf, trailer + 68, len)
                        val rFL = f32(buf, trailer + 72, len)
                        val rFR = f32(buf, trailer + 76, len)
                        if (rRL != 0f || rRR != 0f || rFL != 0f || rFR != 0f) {
                            out.ratioRL = rRL; out.ratioRR = rRR; out.ratioFL = rFL; out.ratioFR = rFR
                        } else {
                            fillRatiosFromWheelSpeed(out)
                        }
                        out.angVelY = f32(buf, trailer + 96, len)
                    }
                }
                return OK
            }
            return PARTIAL
        }

        if (packetId == F1_PACKET_CAR_TELEMETRY) {
            val stride = if (format >= 2021) 60 else 58
            val base = headerBytes + playerIdx * stride
            if (base + 16 <= len) {
                val kmh = u16(buf, base, len)
                val mps = kmh / 3.6f
                out.speed = mps
                if (out.vx == 0f && out.vz == 0f) out.vz = mps
                out.accel = (f32(buf, base + 2, len).coerceIn(0f, 1f) * 255f).roundToInt()
                out.steer = (f32(buf, base + 6, len).coerceIn(-1f, 1f) * 127f).roundToInt()
                out.brake = (f32(buf, base + 10, len).coerceIn(0f, 1f) * 255f).roundToInt()
                out.clutch = ((u8(buf, base + 14, len).coerceIn(0, 100) * 255) / 100)
                out.gear = s8(buf, base + 15, len)
                if (base + 18 <= len) out.rpm = u16(buf, base + 16, len).toFloat()
                if (format == 2025 && len == F1_25_CAR_TELEMETRY_LEN && base + 56 <= len) {
                    out.drsActive = u8(buf, base + 18, len)
                    out.revLightsPct = u8(buf, base + 19, len)
                    out.brakeTempRL = u16(buf, base + 22, len)
                    out.brakeTempRR = u16(buf, base + 24, len)
                    out.brakeTempFL = u16(buf, base + 26, len)
                    out.brakeTempFR = u16(buf, base + 28, len)
                    out.tempRL = u8(buf, base + 30, len).toFloat()
                    out.tempRR = u8(buf, base + 31, len).toFloat()
                    out.tempFL = u8(buf, base + 32, len).toFloat()
                    out.tempFR = u8(buf, base + 33, len).toFloat()
                    out.tyreInnerTempRL = u8(buf, base + 34, len)
                    out.tyreInnerTempRR = u8(buf, base + 35, len)
                    out.tyreInnerTempFL = u8(buf, base + 36, len)
                    out.tyreInnerTempFR = u8(buf, base + 37, len)
                    out.engineTempC = u16(buf, base + 38, len)
                    out.tyrePressureRL = f32(buf, base + 40, len)
                    out.tyrePressureRR = f32(buf, base + 44, len)
                    out.tyrePressureFL = f32(buf, base + 48, len)
                    out.tyrePressureFR = f32(buf, base + 52, len)
                }
                return OK
            }
            return PARTIAL
        }

        if (packetId == F1_PACKET_MOTION_EX && format >= 2023) {
            val trailer = headerBytes
            if (trailer + 152 <= len) {
                out.wheelSpeedRL = f32(buf, trailer + 48, len)
                out.wheelSpeedRR = f32(buf, trailer + 52, len)
                out.wheelSpeedFL = f32(buf, trailer + 56, len)
                out.wheelSpeedFR = f32(buf, trailer + 60, len)
                val rRL = f32(buf, trailer + 64, len)
                val rRR = f32(buf, trailer + 68, len)
                val rFL = f32(buf, trailer + 72, len)
                val rFR = f32(buf, trailer + 76, len)
                if (rRL != 0f || rRR != 0f || rFL != 0f || rFR != 0f) {
                    out.ratioRL = rRL; out.ratioRR = rRR; out.ratioFL = rFL; out.ratioFR = rFR
                } else {
                    fillRatiosFromWheelSpeed(out)
                }
                out.slipRL = f32(buf, trailer + 80, len)
                out.slipRR = f32(buf, trailer + 84, len)
                out.slipFL = f32(buf, trailer + 88, len)
                out.slipFR = f32(buf, trailer + 92, len)
                out.angVelY = f32(buf, trailer + 148, len)
                return OK
            }
            return PARTIAL
        }

        if (packetId == F1_PACKET_SESSION && format == 2025) {
            if (len == F1_25_SESSION_LEN) {
                out.weather = u8(buf, 29, len)
                out.trackTempC = s8(buf, 30, len)
                out.airTempC = s8(buf, 31, len)
                out.totalLaps = u8(buf, 32, len)
                out.trackLengthM = u16(buf, 33, len)
                out.sessionType = u8(buf, 35, len)
                out.trackOrdinal = s8(buf, 36, len)
                out.formula = u8(buf, 37, len)
                out.sessionTimeLeftS = u16(buf, 38, len)
                out.sessionDurationS = u16(buf, 40, len)
                out.pitSpeedLimitKmh = u8(buf, 42, len)
                out.gamePaused = u8(buf, 43, len)
                out.safetyCarStatus = u8(buf, 153, len)
                val net = u8(buf, 154, len)
                if (net == 0 || net == 1) {
                    out.netGameFlag = net
                }
                out.pitWindowIdealLap = u8(buf, 680, len)
                out.pitWindowLatestLap = u8(buf, 681, len)
                out.gameMode = u8(buf, 694, len)
                out.ruleSet = u8(buf, 695, len)
                out.sessionLengthRaw = u8(buf, 700, len) // raw only, never mapped to a name
                out.sector2StartM = f32(buf, 745, len)
                out.sector3StartM = f32(buf, 749, len)
                return OK
            }
            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_SESSION)
            return PARTIAL
        }

        if (packetId == F1_PACKET_LAP_DATA && format == 2025) {
            if (len == F1_25_LAP_DATA_LEN) {
                val base = headerBytes + playerIdx * F1_25_LAP_DATA_STRIDE
                if (base + F1_25_LAP_DATA_STRIDE <= len) {
                    val lastLap = u32(buf, base + 0, len) / 1000f
                    out.lastLapS = lastLap
                    if (lastLap > 1f && (out.bestLapS <= 0f || lastLap < out.bestLapS)) {
                        out.bestLapS = lastLap
                    }
                    out.curLapS = u32(buf, base + 4, len) / 1000f
                    out.sector1TimeMs = u16(buf, base + 8, len) + u8(buf, base + 10, len) * 60_000
                    out.sector2TimeMs = u16(buf, base + 11, len) + u8(buf, base + 13, len) * 60_000
                    out.deltaFrontS = (u16(buf, base + 14, len) + u8(buf, base + 16, len) * 60_000) / 1000f
                    out.deltaLeaderS = (u16(buf, base + 17, len) + u8(buf, base + 19, len) * 60_000) / 1000f
                    out.lapDistanceM = f32(buf, base + 20, len)
                    out.distance = f32(buf, base + 24, len)
                    val pos = u8(buf, base + 32, len)
                    if (pos in 1..22) {
                        out.racePosition = pos
                        // Find car directly behind (position == pos + 1) for deltaBehindS
                        var behindGap = 0f
                        for (c in 0 until F1_MAX_CARS) {
                            val cb = headerBytes + c * F1_25_LAP_DATA_STRIDE
                            if (cb + 33 <= len && u8(buf, cb + 32, len) == pos + 1) {
                                behindGap = (u16(buf, cb + 14, len) + u8(buf, cb + 16, len) * 60_000) / 1000f
                                break
                            }
                        }
                        out.deltaBehindS = behindGap
                    } else {
                        out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_LAP_DATA)
                    }
                    val lap = u8(buf, base + 33, len)
                    val rewoundSinceLastLap = out.rewindCount != out.f1RewindAckLap
                    out.f1RewindAckLap = out.rewindCount
                    if (lap >= out.lapNumber || rewoundSinceLastLap) {
                        out.lapNumber = lap
                    } else {
                        out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_LAP_DATA)
                    }
                    out.pitStatus = u8(buf, base + 34, len)
                    out.pitStops = u8(buf, base + 35, len)
                    out.sector = u8(buf, base + 36, len)
                    out.lapInvalid = u8(buf, base + 37, len)
                    out.penaltiesS = u8(buf, base + 38, len)
                    out.warningsCount = u8(buf, base + 39, len)
                    out.gridPosition = u8(buf, base + 44, len)
                    return OK
                }
            }
            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_LAP_DATA)
            return PARTIAL
        }

        if (packetId == F1_PACKET_CAR_STATUS && format == 2025) {
            if (len == F1_25_CAR_STATUS_LEN) {
                val base = headerBytes + playerIdx * F1_25_CAR_STATUS_STRIDE
                if (base + F1_25_CAR_STATUS_STRIDE <= len) {
                    out.fuelMix = u8(buf, base + 2, len)
                    val fuelInTank = f32(buf, base + 5, len)
                    val fuelCapacity = f32(buf, base + 9, len)
                    out.fuelCapacityKg = fuelCapacity
                    if (fuelCapacity > 1f) {
                        val frac = fuelInTank / fuelCapacity
                        if (frac in 0f..1f) {
                            out.fuel = frac
                        } else {
                            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_CAR_STATUS)
                        }
                    }
                    out.gameFuelLapsLeft = f32(buf, base + 13, len)
                    out.rpmMax = u16(buf, base + 17, len).toFloat()
                    out.rpmIdle = u16(buf, base + 19, len).toFloat()
                    out.maxGears = u8(buf, base + 21, len).coerceIn(1, 10)
                    out.drsAllowed = u8(buf, base + 22, len)
                    out.tyreCompound = u8(buf, base + 25, len)
                    out.visualTyreCompound = u8(buf, base + 26, len)
                    out.tyreAgeLaps = u8(buf, base + 27, len)
                    out.enginePowerIceW = f32(buf, base + 29, len)
                    out.enginePowerMgukW = f32(buf, base + 33, len)
                    out.power = out.enginePowerIceW + out.enginePowerMgukW
                    out.ersStoreJ = f32(buf, base + 37, len)
                    out.ersDeployMode = u8(buf, base + 41, len)
                    out.ersHarvestedMgukJ = f32(buf, base + 42, len)
                    out.ersHarvestedMguhJ = f32(buf, base + 46, len)
                    out.ersDeployedLapJ = f32(buf, base + 50, len)
                    return OK
                }
            }
            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_CAR_STATUS)
            return PARTIAL
        }

        if (packetId == F1_PACKET_CAR_DAMAGE && format == 2025) {
            if (len == F1_25_CAR_DAMAGE_LEN) {
                val base = headerBytes + playerIdx * F1_25_CAR_DAMAGE_STRIDE
                if (base + F1_25_CAR_DAMAGE_STRIDE <= len) {
                    val wRL = f32(buf, base + 0, len)
                    val wRR = f32(buf, base + 4, len)
                    val wFL = f32(buf, base + 8, len)
                    val wFR = f32(buf, base + 12, len)
                    if (wRL in 0f..100f && wRR in 0f..100f && wFL in 0f..100f && wFR in 0f..100f) {
                        out.wearRL = wRL
                        out.wearRR = wRR
                        out.wearFL = wFL
                        out.wearFR = wFR
                    } else {
                        out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_CAR_DAMAGE)
                    }
                    out.wingDamageFLPct = u8(buf, base + 28, len).coerceIn(0, 100)
                    out.wingDamageFRPct = u8(buf, base + 29, len).coerceIn(0, 100)
                    out.rearWingDamagePct = u8(buf, base + 30, len).coerceIn(0, 100)
                    out.gearboxDamagePct = u8(buf, base + 36, len).coerceIn(0, 100)
                    out.engineDamagePct = u8(buf, base + 37, len).coerceIn(0, 100)
                    out.engineMguhWear = u8(buf, base + 38, len).coerceIn(0, 100)
                    out.engineEsWear = u8(buf, base + 39, len).coerceIn(0, 100)
                    out.engineCeWear = u8(buf, base + 40, len).coerceIn(0, 100)
                    out.engineIceWear = u8(buf, base + 41, len).coerceIn(0, 100)
                    out.engineMgukWear = u8(buf, base + 42, len).coerceIn(0, 100)
                    out.engineTcWear = u8(buf, base + 43, len).coerceIn(0, 100)
                    out.engineBlown = u8(buf, base + 44, len)
                    out.engineSeized = u8(buf, base + 45, len)
                    return OK
                }
            }
            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_CAR_DAMAGE)
            return PARTIAL
        }

        if (packetId == F1_PACKET_TYRE_SETS && format == 2025) {
            if (len == F1_25_TYRE_SETS_LEN) {
                val carIdx = u8(buf, 29, len)
                if (carIdx == playerIdx) {
                    val fittedIdx = u8(buf, 230, len)
                    if (fittedIdx in 0..19) {
                        out.fittedTyreSetIdx = fittedIdx
                        val sb = 30 + fittedIdx * 10
                        out.fittedTyreSetLifeSpan = u8(buf, sb + 5, len)
                    }
                }
                return OK
            }
            out.f1ParseIssueMask = out.f1ParseIssueMask or (1 shl F1_PACKET_TYRE_SETS)
            return PARTIAL
        }

        if (packetId == F1_PACKET_EVENT || packetId == F1_PACKET_SESSION_HISTORY || packetId == F1_PACKET_LAP_POSITIONS) {
            return OK
        }

        return PARTIAL
    }

    private fun fillRatiosFromWheelSpeed(out: ForzaTelemetry) {
        val carSpd = max(abs(out.vz), out.speed)
        val hasWheels = out.wheelSpeedFL != 0f || out.wheelSpeedFR != 0f ||
            out.wheelSpeedRL != 0f || out.wheelSpeedRR != 0f
        if (carSpd > 2f && hasWheels) {
            out.ratioFL = ((out.wheelSpeedFL - carSpd) / carSpd).coerceIn(-1.5f, 2f)
            out.ratioFR = ((out.wheelSpeedFR - carSpd) / carSpd).coerceIn(-1.5f, 2f)
            out.ratioRL = ((out.wheelSpeedRL - carSpd) / carSpd).coerceIn(-1.5f, 2f)
            out.ratioRR = ((out.wheelSpeedRR - carSpd) / carSpd).coerceIn(-1.5f, 2f)
        }
    }

    private fun isDirtPacket(buf: ByteArray, len: Int): Boolean {
        val rawFirst = s32(buf, 0, len)
        if (rawFirst == 0 || rawFirst == 1) return false
        val totalTime = f32(buf, 0, len)
        val speed = f32(buf, 28, len)
        return totalTime > 0f && totalTime < 1_000_000f && speed in 0f..200f
    }

    private fun parseDirt(buf: ByteArray, len: Int, out: ForzaTelemetry): Int {
        out.clear()
        out.game = GameKind.DIRT
        out.packetLength = len
        out.raceOn = 1
        out.timestampMs = (f32(buf, 0, len) * 1000f).toInt()
        out.distance = f32(buf, 12, len)
        out.speed = f32(buf, 28, len)
        val wvx = f32(buf, 32, len)
        val wvy = f32(buf, 36, len)
        val wvz = f32(buf, 40, len)
        val rx = f32(buf, 44, len)
        val ry = f32(buf, 48, len)
        val rz = f32(buf, 52, len)
        val fx = f32(buf, 56, len)
        val fy = f32(buf, 60, len)
        val fz = f32(buf, 64, len)
        out.vx = wvx * rx + wvy * ry + wvz * rz
        out.vy = wvy
        out.vz = wvx * fx + wvy * fy + wvz * fz
        out.wheelSpeedRL = f32(buf, 100, len)
        out.wheelSpeedRR = f32(buf, 104, len)
        out.wheelSpeedFL = f32(buf, 108, len)
        out.wheelSpeedFR = f32(buf, 112, len)
        fillRatiosFromWheelSpeed(out)
        out.accel = (f32(buf, 116, len).coerceIn(0f, 1f) * 255f).roundToInt()
        out.steer = (f32(buf, 120, len).coerceIn(-1f, 1f) * 127f).roundToInt()
        out.brake = (f32(buf, 124, len).coerceIn(0f, 1f) * 255f).roundToInt()
        out.clutch = (f32(buf, 128, len).coerceIn(0f, 1f) * 255f).roundToInt()
        out.gear = f32(buf, 132, len).roundToInt()
        out.accX = f32(buf, 136, len) * 9.81f
        out.accZ = f32(buf, 140, len) * 9.81f
        out.lapNumber = f32(buf, 144, len).roundToInt()
        out.rpm = f32(buf, 148, len) * 10f
        return OK
    }

    fun speedMatchesVelocity(speed: Float, vx: Float, vz: Float): Boolean {
        val h = hypot(vx, vz)
        val tol = max(0.5f, 0.05f * max(speed, h))
        return abs(speed - h) <= tol
    }

    private fun chooseGap(buf: ByteArray, len: Int, vx: Float, vz: Float): Int {
        val byLength = if (len == 311 || len == 331) 0 else if (len > 311) ForzaOffsets.HORIZON_GAP else 0
        val horizonSpeedEnd = ForzaOffsets.SPEED + 4
        if (len < horizonSpeedEnd) return 0
        val okHorizon = speedMatchesVelocity(f32(buf, ForzaOffsets.SPEED, len), vx, vz)
        val okMotorsport = speedMatchesVelocity(f32(buf, ForzaOffsets.SPEED_MOTORSPORT, len), vx, vz)
        return when {
            okHorizon && !okMotorsport -> ForzaOffsets.HORIZON_GAP
            okMotorsport && !okHorizon -> 0
            else -> byLength
        }
    }

    private fun u8(b: ByteArray, o: Int, len: Int): Int = if (o < len) b[o].toInt() and 0xFF else 0
    private fun s8(b: ByteArray, o: Int, len: Int): Int = if (o < len) b[o].toInt() else 0
    private fun u16(b: ByteArray, o: Int, len: Int): Int =
        if (o + 2 > len) 0 else (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun s16(b: ByteArray, o: Int, len: Int): Int {
        val v = u16(b, o, len)
        return if ((v and 0x8000) != 0) v or -0x10000 else v
    }
    private fun u32(b: ByteArray, o: Int, len: Int): Long =
        s32(b, o, len).toLong() and 0xFFFF_FFFFL
    private fun u64(b: ByteArray, o: Int, len: Int): Long =
        if (o + 8 > len) 0L else {
            var v = 0L
            for (i in 0 until 8) v = v or ((b[o + i].toLong() and 0xFFL) shl (i * 8))
            v
        }
    private fun s32(b: ByteArray, o: Int, len: Int): Int =
        if (o + 4 > len) 0 else
            (b[o].toInt() and 0xFF) or
                ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or
                ((b[o + 3].toInt() and 0xFF) shl 24)
    private fun f32(b: ByteArray, o: Int, len: Int): Float {
        val v = Float.fromBits(s32(b, o, len))
        return if (v.isFinite()) v else 0f
    }
}
