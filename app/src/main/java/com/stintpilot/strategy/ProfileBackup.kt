package com.stintpilot.strategy

import org.json.JSONObject

enum class RestoreMode { REPLACE, MERGE }

data class BackupPreview(
    val schema: Int,
    val appVersion: String,
    val createdAt: String,
    val games: List<String>,
    val sections: List<String>,
    val root: JSONObject
)

data class RestoreSelection(
    val assistLimits: RestoreMode? = RestoreMode.REPLACE,
    val profileOverrides: RestoreMode? = RestoreMode.REPLACE,
    val strategyLearning: RestoreMode? = RestoreMode.REPLACE,
    val controllerSettings: RestoreMode? = RestoreMode.REPLACE
)

sealed class ParseBackupResult {
    data class Ok(val preview: BackupPreview) : ParseBackupResult()
    data class Error(val message: String) : ParseBackupResult()
}

/**
 * Pure Kotlin backup envelope serialization, schema validation, preview, and Replace/Merge restore
 * for Section 8E.
 */
object ProfileBackup {
    const val FORMAT = "stintpilot-backup"
    const val SCHEMA_VERSION = 1

    const val SEC_ASSIST_LIMITS = "assistLimits"
    const val SEC_PROFILE_OVERRIDES = "profileOverrides"
    const val SEC_STRATEGY_LEARNING = "strategyLearning"
    const val SEC_CONTROLLER_SETTINGS = "controllerSettings"

    fun exportJson(
        store: GameProfileStore,
        controllerSettings: JSONObject? = null,
        appVersion: String = "1.0",
        createdAt: String = ""
    ): String {
        val storeObj = store.toJsonObject()
        val sections = JSONObject().apply {
            put(SEC_ASSIST_LIMITS, storeObj.optJSONObject("assistLimits") ?: JSONObject())
            put(SEC_PROFILE_OVERRIDES, storeObj.optJSONObject("overrides") ?: JSONObject())
            put(SEC_STRATEGY_LEARNING, storeObj.optJSONObject("learned") ?: JSONObject())
            if (controllerSettings != null) {
                put(SEC_CONTROLLER_SETTINGS, controllerSettings)
            }
        }
        val envelope = JSONObject().apply {
            put("format", FORMAT)
            put("schema", SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("createdAt", createdAt)
            put("sections", sections)
        }
        return envelope.toString(2)
    }

    fun parseAndPreview(rawJson: String): ParseBackupResult {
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

        val presentSections = mutableListOf<String>()
        val games = linkedSetOf<String>()

        sectionsObj.optJSONObject(SEC_ASSIST_LIMITS)?.let { lim ->
            presentSections += SEC_ASSIST_LIMITS
            val it = lim.keys()
            while (it.hasNext()) games += it.next()
        }
        sectionsObj.optJSONObject(SEC_PROFILE_OVERRIDES)?.let { ov ->
            presentSections += SEC_PROFILE_OVERRIDES
            val it = ov.keys()
            while (it.hasNext()) games += it.next()
        }
        sectionsObj.optJSONObject(SEC_STRATEGY_LEARNING)?.let { lr ->
            presentSections += SEC_STRATEGY_LEARNING
            val it = lr.keys()
            while (it.hasNext()) games += it.next()
        }
        sectionsObj.optJSONObject(SEC_CONTROLLER_SETTINGS)?.let {
            presentSections += SEC_CONTROLLER_SETTINGS
        }

        return ParseBackupResult.Ok(
            BackupPreview(
                schema = schema,
                appVersion = root.optString("appVersion", "unknown"),
                createdAt = root.optString("createdAt", ""),
                games = games.toList(),
                sections = presentSections,
                root = root
            )
        )
    }

    fun applyRestore(
        preview: BackupPreview,
        store: GameProfileStore,
        selection: RestoreSelection,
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
                // Merge per game ID so unrelated games are preserved on MERGE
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
    }
}
