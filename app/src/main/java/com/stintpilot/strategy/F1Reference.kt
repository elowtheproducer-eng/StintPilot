package com.stintpilot.strategy

import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * F1 25 track list, compound tables, and Event packet (ID 3) decoder (Appendix A).
 * Pure Kotlin, zero Android imports.
 */
object F1TrackCatalog {
    val defaultTracks: Map<Int, String> = mapOf(
        0 to "Melbourne",
        2 to "Shanghai",
        3 to "Sakhir",
        4 to "Catalunya",
        5 to "Monaco",
        6 to "Montreal",
        7 to "Silverstone",
        9 to "Hungaroring",
        10 to "Spa",
        11 to "Monza",
        12 to "Singapore",
        13 to "Suzuka",
        14 to "Abu Dhabi",
        15 to "Texas (COTA)",
        16 to "Brazil",
        17 to "Austria (Red Bull Ring)",
        19 to "Mexico",
        20 to "Baku",
        26 to "Zandvoort",
        27 to "Imola",
        29 to "Jeddah",
        30 to "Miami",
        31 to "Las Vegas",
        32 to "Losail",
        39 to "Silverstone Reverse",
        40 to "Austria Reverse",
        41 to "Zandvoort Reverse"
    )

    fun nameFor(trackId: Int): String =
        defaultTracks[trackId] ?: "Track $trackId (unnamed)"
}

class TrackNameTable {
    private val custom = HashMap<Int, String>()

    fun nameFor(trackId: Int): String =
        custom[trackId] ?: F1TrackCatalog.defaultTracks[trackId] ?: "Track $trackId (unnamed)"

    fun slugFor(trackId: Int): String =
        nameFor(trackId).lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "track_$trackId" }

    fun setCustom(trackId: Int, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) custom.remove(trackId) else custom[trackId] = clean
    }

    fun clearCustom() = custom.clear()

    fun allKnown(): Map<Int, String> {
        val m = LinkedHashMap<Int, String>(F1TrackCatalog.defaultTracks)
        for ((k, v) in custom) m[k] = v
        return m
    }

    fun toJson(): JSONObject = JSONObject().apply {
        for ((id, name) in custom) put(id.toString(), name)
    }

    fun loadFromJson(obj: JSONObject?, mergeOnly: Boolean = false) {
        if (!mergeOnly) custom.clear()
        if (obj == null) return
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val id = k.toIntOrNull() ?: continue
            val v = obj.optString(k, "").trim()
            if (v.isNotEmpty()) custom[id] = v
        }
    }
}

enum class TyreCategory(val label: String) {
    SOFT("Soft"),
    MEDIUM("Medium"),
    HARD("Hard"),
    INTERMEDIATE("Intermediate"),
    WET("Wet"),
    UNKNOWN("Unknown");

    val isWet: Boolean get() = this == INTERMEDIATE || this == WET
}

object F1CompoundCatalog {
    /**
     * Actual compound codes (F1 modern, F2, Classic F1). Never decode actual with the visual table.
     * Formula enum from Session packet @37: 0/1 F1 Modern/Classic, 2 F2, etc.
     */
    fun actualName(code: Int, formula: Int = 0): String = when (formula) {
        2, 3, 6 -> when (code) { // F2
            11 -> "Super Soft (F2)"
            12 -> "Soft (F2)"
            13 -> "Medium (F2)"
            14 -> "Hard (F2)"
            15 -> "Wet (F2)"
            else -> "Actual #$code"
        }
        1 -> when (code) { // Classic F1
            9 -> "Dry (Classic)"
            10 -> "Wet (Classic)"
            else -> "Actual #$code"
        }
        else -> when (code) { // F1 Modern
            16 -> "C5"
            17 -> "C4"
            18 -> "C3"
            19 -> "C2"
            20 -> "C1"
            21 -> "C0"
            22 -> "C6"
            7 -> "Intermediate"
            8 -> "Wet"
            else -> "Actual #$code"
        }
    }

    fun visualName(code: Int, formula: Int = 0): String = when (formula) {
        2, 3, 6 -> when (code) {
            19 -> "Super Soft"
            20 -> "Soft"
            21 -> "Medium"
            22 -> "Hard"
            15 -> "Wet"
            else -> "Visual #$code"
        }
        1 -> when (code) {
            9 -> "Dry"
            10 -> "Wet"
            else -> "Visual #$code"
        }
        else -> when (code) {
            16 -> "Soft"
            17 -> "Medium"
            18 -> "Hard"
            7 -> "Intermediate"
            8 -> "Wet"
            else -> "Visual #$code"
        }
    }

    fun categoryFor(visualCode: Int, actualCode: Int, formula: Int = 0): TyreCategory {
        val v = visualName(visualCode, formula).lowercase()
        return when {
            v.contains("inter") -> TyreCategory.INTERMEDIATE
            v.contains("wet") -> TyreCategory.WET
            v.contains("soft") -> TyreCategory.SOFT
            v.contains("medium") -> TyreCategory.MEDIUM
            v.contains("hard") -> TyreCategory.HARD
            actualCode == 7 -> TyreCategory.INTERMEDIATE
            actualCode == 8 || actualCode == 10 || actualCode == 15 -> TyreCategory.WET
            else -> TyreCategory.UNKNOWN
        }
    }
}

sealed class F1GameEvent(val code: String) {
    open val sessionTimeS: Float get() = 0f
    open val summary: String get() = code
    data object SessionStarted : F1GameEvent("SSTA")
    data object SessionEnded : F1GameEvent("SEND")
    data class FastestLap(val vehicleIdx: Int, val lapTimeS: Float) : F1GameEvent("FTLP")
    data class Retirement(val vehicleIdx: Int, val reason: Int) : F1GameEvent("RTMT")
    data class DrsEnabled(val reason: Int) : F1GameEvent("DRSE")
    data class DrsDisabled(val reason: Int) : F1GameEvent("DRSD")
    data class TeammateInPits(val vehicleIdx: Int) : F1GameEvent("TMPT")
    data object ChequeredFlag : F1GameEvent("CHQF")
    data class RaceWinner(val vehicleIdx: Int) : F1GameEvent("RCWN")
    data class Penalty(
        val penaltyType: Int,
        val infringementType: Int,
        val vehicleIdx: Int,
        val otherVehicleIdx: Int,
        val timeS: Int,
        val lapNum: Int,
        val placesGained: Int
    ) : F1GameEvent("PENA")
    data class SpeedTrap(
        val vehicleIdx: Int,
        val speedKmh: Float,
        val isOverallFastest: Boolean,
        val isDriverFastest: Boolean
    ) : F1GameEvent("SPTP")
    data class StartLights(val numLights: Int) : F1GameEvent("STLG")
    data object LightsOut : F1GameEvent("LGOT")
    data class DriveThroughServed(val vehicleIdx: Int) : F1GameEvent("DTSV")
    data class StopGoServed(val vehicleIdx: Int) : F1GameEvent("SGSV")
    data class Flashback(val frameId: Int, override val sessionTimeS: Float) : F1GameEvent("FLBK") {
        override val summary: String get() = "flbk=$frameId"
    }
    data class ButtonStatus(val buttonFlags: Int) : F1GameEvent("BUTN")
    data object RedFlag : F1GameEvent("RDFL")
    data class Overtake(val overtakingIdx: Int, val beingOvertakenIdx: Int) : F1GameEvent("OVTK")
    data class SafetyCar(val safetyCarType: Int, val eventType: Int) : F1GameEvent("SCAR")
    data class Collision(val vehicle1Idx: Int, val vehicle2Idx: Int) : F1GameEvent("COLL") {
        override val summary: String get() = "coll=$vehicle1Idx,$vehicle2Idx"
    }
    data class Unknown(val rawCode: String) : F1GameEvent(rawCode)
}

/**
 * Decodes F1 25 Event packet (ID 3, 45 bytes, 4-char code at byte 29).
 * Each event code decodes its own payload layout per Appendix A.
 */
object F1EventDecoder {
    const val PACKET_BYTES = 45

    fun decode(bytes: ByteArray, length: Int = bytes.size): F1GameEvent? {
        if (length < 33 || bytes.size < 33) return null
        val code = buildString(4) {
            for (i in 29..32) append((bytes[i].toInt() and 0xFF).toChar())
        }
        val buf = ByteBuffer.wrap(bytes, 0, length.coerceAtMost(bytes.size)).order(ByteOrder.LITTLE_ENDIAN)
        fun u8(off: Int): Int = if (off < length) bytes[off].toInt() and 0xFF else 0
        fun f32(off: Int): Float = if (off + 4 <= length) buf.getFloat(off) else 0f
        fun i32(off: Int): Int = if (off + 4 <= length) buf.getInt(off) else 0

        return when (code) {
            "SSTA" -> F1GameEvent.SessionStarted
            "SEND" -> F1GameEvent.SessionEnded
            "FTLP" -> F1GameEvent.FastestLap(u8(33), f32(34))
            "RTMT" -> F1GameEvent.Retirement(u8(33), u8(34))
            "DRSE" -> F1GameEvent.DrsEnabled(u8(33))
            "DRSD" -> F1GameEvent.DrsDisabled(u8(33))
            "TMPT" -> F1GameEvent.TeammateInPits(u8(33))
            "CHQF" -> F1GameEvent.ChequeredFlag
            "RCWN" -> F1GameEvent.RaceWinner(u8(33))
            "PENA" -> F1GameEvent.Penalty(
                penaltyType = u8(33),
                infringementType = u8(34),
                vehicleIdx = u8(35),
                otherVehicleIdx = u8(36),
                timeS = u8(37),
                lapNum = u8(38),
                placesGained = u8(39)
            )
            "SPTP" -> F1GameEvent.SpeedTrap(
                vehicleIdx = u8(33),
                speedKmh = f32(34),
                isOverallFastest = u8(38) != 0,
                isDriverFastest = u8(39) != 0
            )
            "STLG" -> F1GameEvent.StartLights(u8(33))
            "LGOT" -> F1GameEvent.LightsOut
            "DTSV" -> F1GameEvent.DriveThroughServed(u8(33))
            "SGSV" -> F1GameEvent.StopGoServed(u8(33))
            "FLBK" -> F1GameEvent.Flashback(i32(33), f32(37))
            "BUTN" -> F1GameEvent.ButtonStatus(i32(33))
            "RDFL" -> F1GameEvent.RedFlag
            "OVTK" -> F1GameEvent.Overtake(u8(33), u8(34))
            "SCAR" -> F1GameEvent.SafetyCar(u8(33), u8(34))
            "COLL" -> F1GameEvent.Collision(u8(33), u8(34))
            else -> F1GameEvent.Unknown(code)
        }
    }
}
