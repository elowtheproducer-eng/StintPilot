package com.stintpilot.strategy

import com.stintpilot.input.BindStore
import org.json.JSONArray
import org.json.JSONObject

enum class RestoreMode { REPLACE, MERGE }

data class BackupDiffEntry(
    val section: String,
    val key: String,
    val currentValue: String,
    val backupValue: String
)

data class BackupPreview(
    val schema: Int,
    val appVersion: String,
    val createdAt: String,
    val games: List<String>,
    val sections: List<String>,
    val root: JSONObject,
    val diffs: List<BackupDiffEntry> = emptyList()
)

data class RestoreSelection(
    val assistLimits: RestoreMode? = RestoreMode.REPLACE,
    val profileOverrides: RestoreMode? = RestoreMode.REPLACE,
    val strategyLearning: RestoreMode? = RestoreMode.REPLACE,
    val controllerSettings: RestoreMode? = RestoreMode.REPLACE,
    val tunables: RestoreMode? = RestoreMode.REPLACE,
    val bindings: RestoreMode? = RestoreMode.REPLACE,
    val modeLevels: RestoreMode? = RestoreMode.REPLACE,
    val setups: RestoreMode? = RestoreMode.REPLACE,
    val favourites: RestoreMode? = RestoreMode.REPLACE,
    val trackNames: RestoreMode? = RestoreMode.REPLACE,
    val learned: RestoreMode? = RestoreMode.REPLACE,
    val racePlans: RestoreMode? = RestoreMode.REPLACE
)

sealed class ParseBackupResult {
    data class Ok(val preview: BackupPreview) : ParseBackupResult()
    data class Error(val message: String) : ParseBackupResult()
}

/**
 * Pure Kotlin backup envelope serialization, schema 1 -> 2 migration, unknown-key preservation,
 * diff preview, and Replace/Merge restore (Sections 8E, 10H).
 */
object ProfileBackup {
    const val FORMAT = "stintpilot-backup"
    const val SCHEMA_VERSION = 2

    const val SEC_ASSIST_LIMITS = "assistLimits"
    const val SEC_PROFILE_OVERRIDES = "profileOverrides"
    const val SEC_STRATEGY_LEARNING = "strategyLearning"
    const val SEC_CONTROLLER_SETTINGS = "controllerSettings"
    const val SEC_TUNABLES = "tunables"
    const val SEC_BINDINGS = "bindings"
    const val SEC_MODE_LEVELS = "modeLevels"
    const val SEC_SETUPS = "setups"
    const val SEC_FAVOURITES = "favourites"
    const val SEC_TRACK_NAMES = "trackNames"
    const val SEC_LEARNED = "learned"
    const val SEC_RACE_PLANS = "racePlans"

    private val KNOWN_ROOT_KEYS = setOf("format", "schema", "appVersion", "createdAt", "sections")
    private val KNOWN_SECTIONS = setOf(
        SEC_ASSIST_LIMITS, SEC_PROFILE_OVERRIDES, SEC_STRATEGY_LEARNING, SEC_CONTROLLER_SETTINGS,
        SEC_TUNABLES, SEC_BINDINGS, SEC_MODE_LEVELS, SEC_SETUPS,
        SEC_FAVOURITES, SEC_TRACK_NAMES, SEC_LEARNED, SEC_RACE_PLANS
    )

    fun exportJson(
        store: GameProfileStore,
        controllerSettings: JSONObject? = null,
        tunablesStore: TunablesStore? = null,
        bindStore: BindStore? = null,
        modeLevels: Map<StrategyMode, ModeLevel>? = null,
        setupManager: SetupManager? = null,
        trackNames: TrackNameTable? = null,
        learnedJson: JSONObject? = null,
        racePlansJson: JSONObject? = null,
        preservedUnknownRoot: JSONObject? = null,
        preservedUnknownSections: JSONObject? = null,
        appVersion: String = "1.0",
        createdAt: String = ""
    ): String {
        val storeObj = store.toJsonObject()
        val sections = JSONObject().apply {
            put(SEC_ASSIST_LIMITS, storeObj.optJSONObject("assistLimits") ?: JSONObject())
            put(SEC_PROFILE_OVERRIDES, storeObj.optJSONObject("overrides") ?: JSONObject())
            put(SEC_STRATEGY_LEARNING, storeObj.optJSONObject("learned") ?: JSONObject())
            if (controllerSettings != null) put(SEC_CONTROLLER_SETTINGS, controllerSettings)
            if (tunablesStore != null) {
                put(SEC_TUNABLES, tunablesStore.toJsonObject())
                put(SEC_FAVOURITES, JSONArray(tunablesStore.getFavourites()))
            }
            if (bindStore != null) put(SEC_BINDINGS, bindStore.toJson())
            if (modeLevels != null) {
                val ml = JSONObject()
                for ((m, lvl) in modeLevels) ml.put(m.name, lvl.name)
                put(SEC_MODE_LEVELS, ml)
            }
            if (setupManager != null) put(SEC_SETUPS, setupManager.toJsonArray())
            if (trackNames != null) put(SEC_TRACK_NAMES, trackNames.toJson())
            if (learnedJson != null) put(SEC_LEARNED, learnedJson)
            if (racePlansJson != null) put(SEC_RACE_PLANS, racePlansJson)
            if (preservedUnknownSections != null) {
                val it = preservedUnknownSections.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    if (k !in KNOWN_SECTIONS) put(k, preservedUnknownSections.opt(k))
                }
            }
        }
        val envelope = JSONObject().apply {
            put("format", FORMAT)
            put("schema", SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("createdAt", createdAt)
            put("sections", sections)
            if (preservedUnknownRoot != null) {
                val it = preservedUnknownRoot.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    if (k !in KNOWN_ROOT_KEYS) put(k, preservedUnknownRoot.opt(k))
                }
            }
        }
        return envelope.toString(2)
    }

    fun parseAndPreview(
        rawJson: String,
        currentTunables: TunablesStore? = null
    ): ParseBackupResult {
        if (rawJson.isBlank()) return ParseBackupResult.Error("Backup file is empty")
        val root = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return ParseBackupResult.Error("Corrupted JSON in backup file")

        val fmt = root.optString("format", "")
        if (fmt != FORMAT) {
            return ParseBackupResult.Error("Unrecognized backup format: ${fmt.ifBlank { "missing" }}")
        }
        val schema = root.optInt("schema", -1)
        if (schema <= 0) {
            return ParseBackupResult.Error("Invalid backup schema version")
        }
        if (schema > SCHEMA_VERSION) {
            return ParseBackupResult.Error(
                "Backup schema v$schema is newer than supported v$SCHEMA_VERSION; please update StintPilot"
            )
        }
        val sectionsObj = root.optJSONObject("sections")
            ?: return ParseBackupResult.Error("Backup file has no sections")

        val migratedRoot = if (schema == 1) migrateSchema1To2(root) else root
        val migSections = migratedRoot.optJSONObject("sections") ?: sectionsObj

        val presentSections = mutableListOf<String>()
        val games = linkedSetOf<String>()

        fun collectGames(obj: JSONObject?) {
            if (obj == null) return
            val it = obj.keys()
            while (it.hasNext()) games += it.next()
        }

        for (sec in KNOWN_SECTIONS) {
            if (migSections.has(sec)) {
                presentSections += sec
                if (sec == SEC_ASSIST_LIMITS || sec == SEC_PROFILE_OVERRIDES || sec == SEC_STRATEGY_LEARNING || sec == SEC_BINDINGS) {
                    collectGames(migSections.optJSONObject(sec))
                }
            }
        }

        val diffs = computeDiff(migSections, currentTunables)

        return ParseBackupResult.Ok(
            BackupPreview(
                schema = schema,
                appVersion = root.optString("appVersion", "unknown"),
                createdAt = root.optString("createdAt", ""),
                games = games.toList(),
                sections = presentSections,
                root = migratedRoot,
                diffs = diffs
            )
        )
    }

    private fun computeDiff(sections: JSONObject, currentTunables: TunablesStore?): List<BackupDiffEntry> {
        if (currentTunables == null) return emptyList()
        val diffs = ArrayList<BackupDiffEntry>()
        val tObj = sections.optJSONObject(SEC_TUNABLES)?.optJSONObject("values")
        if (tObj != null) {
            for (def in TunablesRegistry.all) {
                val cur = currentTunables.getValue(def.key)?.toString() ?: def.defaultValue.toString()
                val next = if (tObj.has(def.key)) def.clamp(tObj.opt(def.key)!!).toString() else def.defaultValue.toString()
                if (cur != next) {
                    diffs += BackupDiffEntry(SEC_TUNABLES, def.key, cur, next)
                }
            }
        }
        return diffs
    }

    /** Migrates schema 1 JSON envelope in-memory to schema 2 structure (preserving unknown keys). */
    fun migrateSchema1To2(v1Root: JSONObject): JSONObject {
        val copy = JSONObject(v1Root.toString())
        copy.put("schema", SCHEMA_VERSION)
        val sec = copy.optJSONObject("sections") ?: JSONObject().also { copy.put("sections", it) }
        // Migrate legacy controllerSettings.tuning.assist shaping into tunables if not already present
        if (!sec.has(SEC_TUNABLES)) {
            val ctrl = sec.optJSONObject(SEC_CONTROLLER_SETTINGS)
            val assist = ctrl?.optJSONObject("tuning")?.optJSONObject("assist")
            if (assist != null) {
                val vals = JSONObject()
                if (assist.has("tireSaveBrakePeak")) vals.put("mode.tire_save.base.brake_peak", assist.optDouble("tireSaveBrakePeak"))
                if (assist.has("tireSaveThrottlePeak")) vals.put("mode.tire_save.base.throttle_peak", assist.optDouble("tireSaveThrottlePeak"))
                if (assist.has("tireSaveThrottleRamp")) vals.put("mode.tire_save.base.throttle_ramp", assist.optDouble("tireSaveThrottleRamp"))
                if (assist.has("pedalAssistEnabled")) vals.put("safety.pedal_assist_enabled", assist.optBoolean("pedalAssistEnabled"))
                if (assist.has("pedalStrength")) vals.put("safety.strength", assist.optDouble("pedalStrength"))
                if (vals.length() > 0) {
                    sec.put(SEC_TUNABLES, JSONObject().put("values", vals))
                }
            }
        }
        return copy
    }

    fun extractUnknownRootKeys(root: JSONObject): JSONObject {
        val out = JSONObject()
        val it = root.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k !in KNOWN_ROOT_KEYS) out.put(k, root.opt(k))
        }
        return out
    }

    fun extractUnknownSections(root: JSONObject): JSONObject {
        val out = JSONObject()
        val sec = root.optJSONObject("sections") ?: return out
        val it = sec.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (k !in KNOWN_SECTIONS) out.put(k, sec.opt(k))
        }
        return out
    }

    fun applyRestore(
        preview: BackupPreview,
        store: GameProfileStore,
        selection: RestoreSelection,
        tunablesStore: TunablesStore? = null,
        bindStore: BindStore? = null,
        setupManager: SetupManager? = null,
        trackNames: TrackNameTable? = null,
        onModeLevels: ((Map<StrategyMode, ModeLevel>, RestoreMode) -> Unit)? = null,
        onLearnedData: ((JSONObject, RestoreMode) -> Unit)? = null,
        onRacePlans: ((JSONObject, RestoreMode) -> Unit)? = null,
        onControllerSettings: ((JSONObject, RestoreMode) -> Unit)? = null
    ) {
        require(preview.schema in 1..SCHEMA_VERSION) {
            "Unsupported backup schema v${preview.schema}"
        }
        val sections = preview.root.optJSONObject("sections") ?: return

        selection.assistLimits?.let { mode ->
            sections.optJSONObject(SEC_ASSIST_LIMITS)?.let { limObj ->
                store.loadAssistLimitsFromJson(limObj, mergeOnly = (mode == RestoreMode.MERGE))
            }
        }

        selection.profileOverrides?.let { mode ->
            sections.optJSONObject(SEC_PROFILE_OVERRIDES)?.let { ovObj ->
                if (mode == RestoreMode.REPLACE) {
                    for (gp in GameProfiles.all) store.clearOverride(gp.id)
                }
                val keys = ovObj.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    val base = GameProfiles.all.firstOrNull { it.id == id } ?: continue
                    val o = ovObj.optJSONObject(id) ?: continue
                    store.setOverride(
                        id = id,
                        cliffWear = o.optDouble("tireCliffWear", base.tireCliffWear.toDouble()).toFloat(),
                        deadWear = o.optDouble("tireDeadWear", base.tireDeadWear.toDouble()).toFloat(),
                        curvePrior = o.optDouble("tireCurvePrior", base.tireCurvePrior.toDouble()).toFloat(),
                        fuelReserve = o.optDouble("fuelReserve", base.fuelReserve.toDouble()).toFloat()
                    )
                }
            }
        }

        selection.strategyLearning?.let { mode ->
            sections.optJSONObject(SEC_STRATEGY_LEARNING)?.let { lrObj ->
                if (mode == RestoreMode.REPLACE) {
                    for (gp in GameProfiles.all) store.learner.clearGame(gp.id)
                }
                val keys = lrObj.keys()
                while (keys.hasNext()) {
                    val gameId = keys.next()
                    if (GameProfiles.all.none { it.id == gameId }) continue
                    val single = JSONObject().put(gameId, lrObj.optJSONObject(gameId) ?: continue)
                    store.learner.loadFromJson(single, mergeOnly = true)
                }
            }
        }

        selection.controllerSettings?.let { mode ->
            sections.optJSONObject(SEC_CONTROLLER_SETTINGS)?.let { ctrlObj ->
                onControllerSettings?.invoke(ctrlObj, mode)
            }
        }

        selection.tunables?.let { mode ->
            sections.optJSONObject(SEC_TUNABLES)?.let { tObj ->
                tunablesStore?.loadFromJsonObject(tObj, mergeOnly = (mode == RestoreMode.MERGE))
            }
        }

        selection.favourites?.let { mode ->
            sections.optJSONArray(SEC_FAVOURITES)?.let { arr ->
                if (tunablesStore != null) {
                    val list = if (mode == RestoreMode.MERGE) tunablesStore.getFavourites().toMutableList() else mutableListOf()
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i, "")
                        if (k.isNotBlank() && k !in list) list += k
                    }
                    tunablesStore.setFavourites(list)
                }
            }
        }

        selection.bindings?.let { mode ->
            sections.optJSONObject(SEC_BINDINGS)?.let { bObj ->
                bindStore?.loadFromJson(bObj, mergeOnly = (mode == RestoreMode.MERGE))
            }
        }

        selection.modeLevels?.let { mode ->
            sections.optJSONObject(SEC_MODE_LEVELS)?.let { mlObj ->
                val map = LinkedHashMap<StrategyMode, ModeLevel>()
                for (m in StrategyMode.entries) {
                    if (mlObj.has(m.name)) {
                        val lvl = runCatching { ModeLevel.valueOf(mlObj.optString(m.name, "BASE")) }.getOrDefault(ModeLevel.BASE)
                        map[m] = m.clampLevel(lvl)
                    }
                }
                onModeLevels?.invoke(map, mode)
            }
        }

        selection.setups?.let { mode ->
            sections.optJSONArray(SEC_SETUPS)?.let { sArr ->
                setupManager?.loadFromJsonArray(sArr, mergeOnly = (mode == RestoreMode.MERGE))
            }
        }

        selection.trackNames?.let { mode ->
            sections.optJSONObject(SEC_TRACK_NAMES)?.let { tnObj ->
                trackNames?.loadFromJson(tnObj, mergeOnly = (mode == RestoreMode.MERGE))
            }
        }

        selection.learned?.let { mode ->
            sections.optJSONObject(SEC_LEARNED)?.let { lObj ->
                onLearnedData?.invoke(lObj, mode)
            }
        }

        selection.racePlans?.let { mode ->
            sections.optJSONObject(SEC_RACE_PLANS)?.let { rpObj ->
                onRacePlans?.invoke(rpObj, mode)
            }
        }
    }
}
