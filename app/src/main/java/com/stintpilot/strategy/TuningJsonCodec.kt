package com.stintpilot.strategy

import org.json.JSONArray
import org.json.JSONObject

data class TuningValidationIssue(
    val key: String,
    val rawValue: String,
    val reason: String
)

data class TuningDiffEntry(
    val key: String,
    val label: String,
    val oldValue: String,
    val newValue: String
)

data class TuningParseResult(
    val validValues: Map<String, Any>,
    val diffs: List<TuningDiffEntry>,
    val rejected: List<TuningValidationIssue>,
    val unknownKeys: List<String>
)

data class CarSetup(
    val id: String,
    val name: String,
    val trackId: Int? = null,
    val values: Map<String, Any> = emptyMap(),
    val updatedAtMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        if (trackId != null) put("trackId", trackId)
        put("updatedAtMs", updatedAtMs)
        val vObj = JSONObject()
        for ((k, v) in values) {
            vObj.put(k, if (v is Float) v.toDouble() else v)
        }
        put("values", vObj)
    }

    companion object {
        fun fromJson(obj: JSONObject): CarSetup? {
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", id).trim()
            if (id.isEmpty()) return null
            val trackId = if (obj.has("trackId") && !obj.isNull("trackId")) obj.optInt("trackId") else null
            val updatedAtMs = obj.optLong("updatedAtMs", 0L)
            val vals = LinkedHashMap<String, Any>()
            obj.optJSONObject("values")?.let { vObj ->
                val it = vObj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val def = TunablesRegistry.get(k) ?: continue
                    val raw = vObj.opt(k) ?: continue
                    vals[k] = def.clamp(raw)
                }
            }
            return CarSetup(id, name, trackId, vals, updatedAtMs)
        }
    }
}

class SetupManager {
    private val setups = LinkedHashMap<String, CarSetup>()

    fun all(): List<CarSetup> = setups.values.toList()
    fun get(id: String): CarSetup? = setups[id]
    fun findForTrack(trackId: Int): List<CarSetup> = setups.values.filter { it.trackId == trackId }

    fun saveFromStore(name: String, store: TunablesStore, trackId: Int? = null, nowMs: Long = 0L): CarSetup {
        val clean = name.trim().ifEmpty { "Setup" }
        val id = clean.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "setup" }
        val map = LinkedHashMap<String, Any>()
        for (def in TunablesRegistry.all) {
            val v = store.getValue(def.key) ?: def.defaultValue
            if (v != def.defaultValue) map[def.key] = v
        }
        val setup = CarSetup(id = id, name = clean, trackId = trackId, values = map, updatedAtMs = nowMs)
        setups[id] = setup
        return setup
    }

    fun applyToStore(id: String, store: TunablesStore, nowMs: Long = 0L): Int {
        val setup = setups[id] ?: return 0
        var count = 0
        for (def in TunablesRegistry.all) {
            val target = setup.values[def.key] ?: def.defaultValue
            if (store.setValue(def.key, target, source = "setup:${setup.name}", timestampMs = nowMs) != null) {
                count++
            }
        }
        return count
    }

    fun delete(id: String): Boolean = setups.remove(id) != null
    fun clear() = setups.clear()

    fun toJsonArray(): JSONArray = JSONArray().apply {
        for (s in setups.values) put(s.toJson())
    }

    fun loadFromJsonArray(arr: JSONArray, mergeOnly: Boolean = false) {
        if (!mergeOnly) setups.clear()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val setup = CarSetup.fromJson(obj) ?: continue
            setups[setup.id] = setup
        }
    }
}

/**
 * Pure-Kotlin codec for `tuning.json` and `tuning_reference.txt` (10H).
 */
object TuningJsonCodec {
    fun encodeTuningJson(store: TunablesStore, modifiedAtMs: Long = 0L): String {
        val root = JSONObject()
        root.put("format", "stintpilot-tuning")
        root.put("modifiedAtMs", modifiedAtMs)
        val tunablesObj = JSONObject()
        for (def in TunablesRegistry.all) {
            val v = store.getValue(def.key) ?: def.defaultValue
            tunablesObj.put(def.key, if (v is Float) v.toDouble() else v)
        }
        root.put("tunables", tunablesObj)
        return root.toString(2)
    }

    fun parseAndValidate(rawJson: String, currentStore: TunablesStore): Result<TuningParseResult> {
        val root = runCatching { JSONObject(rawJson) }.getOrElse {
            return Result.failure(IllegalArgumentException("Invalid JSON: ${it.message}"))
        }
        val tunablesObj = root.optJSONObject("tunables") ?: root
        val valid = LinkedHashMap<String, Any>()
        val diffs = ArrayList<TuningDiffEntry>()
        val rejected = ArrayList<TuningValidationIssue>()
        val unknown = ArrayList<String>()

        val keys = tunablesObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key == "format" || key == "modifiedAtMs") continue
            val def = TunablesRegistry.get(key)
            if (def == null) {
                unknown += key
                continue
            }
            val raw = tunablesObj.opt(key)
            if (raw == null || raw == JSONObject.NULL) {
                rejected += TuningValidationIssue(key, "null", "Value cannot be null")
                continue
            }
            val validated = validateValue(def, raw)
            if (validated.second != null) {
                rejected += TuningValidationIssue(key, raw.toString(), validated.second!!)
                continue
            }
            val newVal = validated.first!!
            valid[key] = newVal
            val curVal = currentStore.getValue(key) ?: def.defaultValue
            if (curVal.toString() != newVal.toString()) {
                diffs += TuningDiffEntry(key, def.label, curVal.toString(), newVal.toString())
            }
        }
        return Result.success(TuningParseResult(valid, diffs, rejected, unknown))
    }

    fun applyParsed(parsed: TuningParseResult, store: TunablesStore, timestampMs: Long = 0L): List<TunableChange> {
        val changes = ArrayList<TunableChange>()
        for ((key, value) in parsed.validValues) {
            store.setValue(key, value, source = "file", timestampMs = timestampMs)?.let { changes += it }
        }
        return changes
    }

    private fun validateValue(def: TunableDef, raw: Any): Pair<Any?, String?> {
        return when (def.type) {
            TunableType.BOOL -> when (raw) {
                is Boolean -> raw to null
                is String -> when {
                    raw.equals("true", true) || raw == "1" -> true to null
                    raw.equals("false", true) || raw == "0" -> false to null
                    else -> null to "Expected boolean (true/false)"
                }
                else -> null to "Expected boolean"
            }
            TunableType.INT -> {
                val n = (raw as? Number)?.toDouble() ?: raw.toString().toDoubleOrNull()
                if (n == null || !n.isFinite()) return null to "Expected integer"
                if (n < def.min || n > def.max) return null to "Out of range [${def.min.toInt()}..${def.max.toInt()}]"
                n.toInt() to null
            }
            TunableType.FLOAT -> {
                val n = (raw as? Number)?.toDouble() ?: raw.toString().toDoubleOrNull()
                if (n == null || !n.isFinite()) return null to "Expected number"
                if (n < def.min || n > def.max) return null to "Out of range [${def.min}..${def.max}]"
                n.toFloat() to null
            }
            TunableType.STRING -> raw.toString() to null
            TunableType.ENUM -> {
                val s = raw.toString()
                if (def.enumOptions.isNotEmpty() && s !in def.enumOptions) {
                    null to "Must be one of ${def.enumOptions.joinToString(", ")}"
                } else s to null
            }
        }
    }

    /** Generates `tuning_reference.txt` (10H): one line per key. */
    fun generateReferenceText(): String = buildString {
        appendLine("# StintPilot Tunables Reference")
        appendLine("# Format: key | group | unit | range | default (source) | applies | description")
        for (def in TunablesRegistry.all) {
            val range = when (def.type) {
                TunableType.BOOL -> "true/false"
                TunableType.INT -> "${def.min.toInt()}..${def.max.toInt()} (step ${def.step.toInt()})"
                TunableType.FLOAT -> "${def.min}..${def.max} (step ${def.step})"
                TunableType.ENUM -> def.enumOptions.joinToString("/")
                TunableType.STRING -> "text"
            }
            val unit = def.unit.ifEmpty { "-" }
            appendLine("${def.key} | ${def.group.label} | $unit | $range | ${def.formatDefault()} | ${def.applies.label} | ${def.description}")
        }
    }
}
