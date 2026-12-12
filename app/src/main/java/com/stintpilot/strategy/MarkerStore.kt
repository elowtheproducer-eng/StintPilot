package com.stintpilot.strategy

import com.stintpilot.telemetry.ForzaTelemetry
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

/**
 * Stores 10C driver markers (with lookback), auto-detected event markers,
 * review-screen edits, and randomized condition scheduling.
 *
 * Pure Kotlin, zero Android imports.
 */
class MarkerStore {
    private val markers = ArrayList<DriverMarker>(64)
    private var nextId = 1L

    private var lastInvalidLap = -1
    private var lastRewindCount = 0
    private var lastDamageTotal = 0

    @Volatile var setupCard: SessionSetupCard = SessionSetupCard()

    @Synchronized
    fun reset() {
        markers.clear()
        nextId = 1L
        lastInvalidLap = -1
        lastRewindCount = 0
        lastDamageTotal = 0
    }

    @Synchronized
    fun allMarkers(): List<DriverMarker> = markers.toList()

    @Synchronized
    fun addMarker(
        kind: MarkerKind,
        wallMs: Long,
        sessionTimeS: Float,
        lookbackS: Int,
        lapNumber: Int,
        lapDistanceM: Float,
        note: String = "",
        autoDetected: Boolean = kind.autoDetectedDefault
    ): DriverMarker {
        val effTime = (sessionTimeS - lookbackS.toFloat()).coerceAtLeast(0f)
        val m = DriverMarker(
            id = nextId++,
            kind = kind,
            wallMs = wallMs,
            sessionTimeS = sessionTimeS,
            lookbackS = lookbackS,
            effectiveSessionTimeS = effTime,
            lapNumber = lapNumber,
            lapDistanceM = lapDistanceM,
            note = note,
            autoDetected = autoDetected,
            confirmed = !autoDetected
        )
        markers.add(m)
        return m
    }

    @Synchronized
    fun undoLast(): DriverMarker? {
        if (markers.isEmpty()) return null
        return markers.removeAt(markers.size - 1)
    }

    @Synchronized
    fun removeMarker(id: Long): Boolean = markers.removeAll { it.id == id }

    @Synchronized
    fun confirmMarker(id: Long) {
        val idx = markers.indexOfFirst { it.id == id }
        if (idx >= 0) markers[idx] = markers[idx].copy(confirmed = true)
    }

    @Synchronized
    fun updateMarker(id: Long, lookbackS: Int? = null, note: String? = null) {
        val idx = markers.indexOfFirst { it.id == id }
        if (idx < 0) return
        val cur = markers[idx]
        val lb = lookbackS ?: cur.lookbackS
        val eff = (cur.sessionTimeS - lb.toFloat()).coerceAtLeast(0f)
        markers[idx] = cur.copy(
            lookbackS = lb,
            effectiveSessionTimeS = eff,
            note = note ?: cur.note,
            confirmed = true
        )
    }

    @Synchronized
    fun isLapExcluded(lapNumber: Int): Boolean {
        for (i in 0 until markers.size) {
            val m = markers[i]
            if (m.confirmed && m.kind.excludesFromLearner && m.lapNumber == lapNumber) {
                return true
            }
        }
        return false
    }

    @Synchronized
    fun isSessionWindowExcluded(sessionTimeS: Float, halfWindowS: Float = 4.0f): Boolean {
        for (i in 0 until markers.size) {
            val m = markers[i]
            if (m.confirmed && m.kind.excludesFromLearner) {
                if (kotlin.math.abs(sessionTimeS - m.effectiveSessionTimeS) <= halfWindowS) {
                    return true
                }
            }
        }
        return false
    }

    /** Auto-detects damage jumps, invalid laps, and flashbacks from live telemetry (10C). */
    @Synchronized
    fun onTelemetry(
        t: ForzaTelemetry,
        wallMs: Long,
        displayLap: Int
    ): DriverMarker? {
        val effTimeS = if (t.sessionTimeS > 0f) t.sessionTimeS else t.raceTimeS
        var added: DriverMarker? = null
        if (t.lapInvalid != 0 && displayLap != lastInvalidLap) {
            lastInvalidLap = displayLap
            added = addMarker(
                kind = MarkerKind.AUTO_INVALID_LAP,
                wallMs = wallMs,
                sessionTimeS = effTimeS,
                lookbackS = 0,
                lapNumber = displayLap,
                lapDistanceM = t.lapDistanceM,
                autoDetected = true
            )
        }
        if (t.rewindCount != lastRewindCount) {
            lastRewindCount = t.rewindCount
            added = addMarker(
                kind = MarkerKind.AUTO_FLASHBACK,
                wallMs = wallMs,
                sessionTimeS = effTimeS,
                lookbackS = 0,
                lapNumber = displayLap,
                lapDistanceM = t.lapDistanceM,
                autoDetected = true
            )
        }
        val dmg = t.wingDamageFLPct + t.wingDamageFRPct + t.rearWingDamagePct + t.gearboxDamagePct + t.engineDamagePct
        if (dmg > lastDamageTotal + 2 && lastDamageTotal >= 0) {
            lastDamageTotal = dmg
            added = addMarker(
                kind = MarkerKind.AUTO_DAMAGE,
                wallMs = wallMs,
                sessionTimeS = effTimeS,
                lookbackS = 0,
                lapNumber = displayLap,
                lapDistanceM = t.lapDistanceM,
                note = "dmg=$dmg",
                autoDetected = true
            )
        } else if (dmg < lastDamageTotal) {
            lastDamageTotal = dmg
        }
        return added
    }

    @Synchronized
    fun onF1Event(ev: F1GameEvent, wallMs: Long, displayLap: Int, lapDistM: Float): DriverMarker? {
        if (ev.code == "COLL") {
            return addMarker(
                kind = MarkerKind.AUTO_COLLISION,
                wallMs = wallMs,
                sessionTimeS = ev.sessionTimeS,
                lookbackS = 0,
                lapNumber = displayLap,
                lapDistanceM = lapDistM,
                note = ev.summary,
                autoDetected = true
            )
        }
        if (ev.code == "FLBK") {
            return addMarker(
                kind = MarkerKind.AUTO_FLASHBACK,
                wallMs = wallMs,
                sessionTimeS = ev.sessionTimeS,
                lookbackS = 0,
                lapNumber = displayLap,
                lapDistanceM = lapDistM,
                note = ev.summary,
                autoDetected = true
            )
        }
        return null
    }

    @Synchronized
    fun toJsonString(): String = JSONObject().apply {
        put("setupCard", setupCard.toJson())
        put("markers", JSONArray().apply {
            for (m in markers) put(m.toJson())
        })
    }.toString(2)

    @Synchronized
    fun loadFromJsonString(raw: String) {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return
        setupCard = SessionSetupCard.fromJson(obj.optJSONObject("setupCard"))
        markers.clear()
        obj.optJSONArray("markers")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { mObj ->
                    DriverMarker.fromJson(mObj)?.let {
                        markers.add(it)
                        if (it.id >= nextId) nextId = it.id + 1
                    }
                }
            }
        }
    }
}

/**
 * Optional randomized condition schedule for 10C / 10F to remove lap-order confound.
 * Off by default.
 */
data class ScheduledCondition(
    val mode: StrategyMode,
    val level: ModeLevel,
    val assistEnabled: Boolean,
    val label: String
)

class ConditionSchedule {
    @Volatile var enabled: Boolean = false
    private val schedule = ArrayList<ScheduledCondition>()

    fun entries(): List<ScheduledCondition> = schedule.toList()

    fun generate(
        totalLaps: Int = 30,
        seed: Long = System.currentTimeMillis(),
        includeAssistOff: Boolean = true
    ) {
        val rng = Random(seed)
        val baseSet = ArrayList<ScheduledCondition>().apply {
            add(ScheduledCondition(StrategyMode.PUSH, ModeLevel.BASE, true, "Push"))
            add(ScheduledCondition(StrategyMode.TIRE_SAVE, ModeLevel.BASE, true, "Tire Save"))
            add(ScheduledCondition(StrategyMode.FUEL_SAVE, ModeLevel.BASE, true, "Fuel Save"))
            if (includeAssistOff) {
                add(ScheduledCondition(StrategyMode.PUSH, ModeLevel.BASE, false, "Assist OFF"))
            }
        }
        schedule.clear()
        val blocks = ((totalLaps.coerceAtLeast(8) + baseSet.size - 1) / baseSet.size)
        for (b in 0 until blocks) {
            val shuffled = baseSet.toMutableList()
            for (i in shuffled.size - 1 downTo 1) {
                val j = rng.nextInt(i + 1)
                val tmp = shuffled[i]
                shuffled[i] = shuffled[j]
                shuffled[j] = tmp
            }
            schedule.addAll(shuffled)
        }
    }

    fun conditionForLap(lap: Int): ScheduledCondition? {
        if (!enabled || schedule.isEmpty() || lap <= 1) return null
        val idx = (lap - 2) % schedule.size
        return schedule[idx]
    }
}
