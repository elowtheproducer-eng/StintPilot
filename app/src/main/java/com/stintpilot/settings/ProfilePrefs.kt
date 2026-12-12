package com.stintpilot.settings

import android.content.Context
import android.content.SharedPreferences
import com.stintpilot.input.BindStore
import com.stintpilot.strategy.BackupPreview
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.ModeLevel
import com.stintpilot.strategy.ProfileBackup
import com.stintpilot.strategy.RaceCheckpoint
import com.stintpilot.strategy.RestoreMode
import com.stintpilot.strategy.RestoreSelection
import com.stintpilot.strategy.SetupManager
import com.stintpilot.strategy.StrategyMode
import com.stintpilot.strategy.TrackNameTable
import com.stintpilot.strategy.TunablesStore
import com.stintpilot.strategy.TuningJsonCodec
import com.stintpilot.strategy.TuningParseResult
import com.stintpilot.util.Diag
import com.stintpilot.util.StorageHome
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Android persistence, `Downloads/StintPilot/` backups (schema 2), `tuning.json` I/O,
 * per-lap race checkpoints, and resets (Sections 4, 8A, 8E, 10G, 10H).
 * All I/O runs off `drift-input` using atomic temp-file-then-rename.
 */
object ProfilePrefs {
    private const val PREF_NAME = "stintpilot_profiles"
    private const val KEY_JSON = "store_json"
    private const val KEY_TUNABLES_JSON = "tunables_json"
    private const val KEY_BINDINGS_JSON = "bindings_json"
    private const val KEY_SETUPS_JSON = "setups_json"
    private const val KEY_TRACK_NAMES_JSON = "track_names_json"
    private const val KEY_MODE_LEVELS_JSON = "mode_levels_json"
    private const val KEY_LEGACY_BACKED_UP = "legacy_brake_ceilings_backed_up"
    private const val AUTO_BACKUP_MIN_INTERVAL_MS = 30_000L

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private var appFilesDir: File? = null
    private var appVersionName: String = "1.0"
    private var lastAutoBackupMs: Long = 0L
    private var lastInAppTuningChangeMs: Long = 0L

    val lock = Any()
    val store = GameProfileStore()
    val tunables = TunablesStore()
    val bindings = BindStore()
    val setups = SetupManager()
    val trackNames = TrackNameTable()
    val modeLevels = LinkedHashMap<StrategyMode, ModeLevel>().apply {
        for (m in StrategyMode.entries) put(m, ModeLevel.BASE)
    }

    @Volatile var lastPreRestoreBackupJson: String? = null
        private set

    private val saveExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "stint-profile-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        var legacyRawToBackup: String? = null
        synchronized(lock) {
            appContext = appCtx
            if (prefs == null) {
                prefs = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            }
            if (appFilesDir == null) {
                appFilesDir = appCtx.filesDir
            }
            appVersionName = runCatching {
                appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName ?: "1.0"
            }.getOrDefault("1.0")

            val fileRaw = runCatching {
                val f = File(appFilesDir, "profile_store.json")
                if (f.exists()) f.readText(Charsets.UTF_8) else ""
            }.getOrDefault("")
            val raw = fileRaw.ifBlank { prefs?.getString(KEY_JSON, "").orEmpty() }
            if (raw.isNotEmpty()) {
                val alreadyBackedUp = prefs?.getBoolean(KEY_LEGACY_BACKED_UP, false) == true
                if (!alreadyBackedUp && raw.contains("\"brakeCeilings\"")) {
                    legacyRawToBackup = raw
                }
                store.loadFromJsonString(raw)
            }

            prefs?.getString(KEY_TUNABLES_JSON, null)?.let { tJson ->
                runCatching { tunables.loadFromJsonObject(JSONObject(tJson)) }
            }
            prefs?.getString(KEY_BINDINGS_JSON, null)?.let { bJson ->
                runCatching { bindings.loadFromJson(JSONObject(bJson)) }
            }
            prefs?.getString(KEY_SETUPS_JSON, null)?.let { sJson ->
                runCatching { setups.loadFromJsonArray(JSONArray(sJson)) }
            }
            prefs?.getString(KEY_TRACK_NAMES_JSON, null)?.let { tnJson ->
                runCatching { trackNames.loadFromJson(JSONObject(tnJson)) }
            }
            prefs?.getString(KEY_MODE_LEVELS_JSON, null)?.let { mlJson ->
                runCatching {
                    val obj = JSONObject(mlJson)
                    for (m in StrategyMode.entries) {
                        if (obj.has(m.name)) {
                            val lvl = runCatching { ModeLevel.valueOf(obj.optString(m.name, "BASE")) }.getOrDefault(ModeLevel.BASE)
                            modeLevels[m] = m.clampLevel(lvl)
                        }
                    }
                }
            }
        }
        val toBackup = legacyRawToBackup
        if (toBackup != null) {
            saveExec.execute { writeLegacyBackup(toBackup) }
        }
        // Write tuning_reference.txt and initial tuning.json off-thread
        saveExec.execute {
            appContext?.let { ctx ->
                StorageHome.writeText(
                    ctx,
                    listOf(StorageHome.DIR_TUNING),
                    "tuning_reference.txt",
                    "text/plain",
                    TuningJsonCodec.generateReferenceText()
                )
            }
        }
    }

    private fun writeLegacyBackup(raw: String) {
        val dir = appFilesDir ?: return
        runCatching {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            StorageHome.atomicWriteText(File(dir, "legacy_store_backup_$stamp.json"), raw)
            synchronized(lock) {
                prefs?.edit()?.putBoolean(KEY_LEGACY_BACKED_UP, true)?.apply()
            }
        }
    }

    fun save(): Boolean {
        synchronized(lock) {
            val json = store.toJsonString()
            val tJson = tunables.toJsonObject().toString()
            val bJson = bindings.toJson().toString()
            val sJson = setups.toJsonArray().toString()
            val tnJson = trackNames.toJson().toString()
            val mlObj = JSONObject().apply {
                for ((m, lvl) in modeLevels) put(m.name, lvl.name)
            }
            val dir = appFilesDir
            val fileOk = if (dir != null) StorageHome.atomicWriteText(File(dir, "profile_store.json"), json) else true
            val prefOk = prefs?.edit()
                ?.putString(KEY_JSON, json)
                ?.putString(KEY_TUNABLES_JSON, tJson)
                ?.putString(KEY_BINDINGS_JSON, bJson)
                ?.putString(KEY_SETUPS_JSON, sJson)
                ?.putString(KEY_TRACK_NAMES_JSON, tnJson)
                ?.putString(KEY_MODE_LEVELS_JSON, mlObj.toString())
                ?.commit() ?: true
            return fileOk && prefOk
        }
    }

    fun saveAsync(writeTuningFile: Boolean = false) {
        if (writeTuningFile) lastInAppTuningChangeMs = System.currentTimeMillis()
        saveExec.execute {
            save()
            if (writeTuningFile) {
                appContext?.let { ctx ->
                    val encoded = synchronized(lock) {
                        TuningJsonCodec.encodeTuningJson(tunables, lastInAppTuningChangeMs)
                    }
                    StorageHome.writeText(ctx, listOf(StorageHome.DIR_TUNING), "tuning.json", "application/json", encoded)
                }
            }
        }
    }

    /** Reloads `tuning.json` from `Downloads/StintPilot/tuning/`. Checks if file is newer than last in-app edit. */
    fun inspectTuningFileAsync(onResult: (Result<Pair<TuningParseResult, Boolean>>) -> Unit) {
        saveExec.execute {
            val ctx = appContext ?: run {
                onResult(Result.failure(IllegalStateException("Context not initialized")))
                return@execute
            }
            val read = StorageHome.readText(ctx, listOf(StorageHome.DIR_TUNING), "tuning.json")
            if (read == null) {
                onResult(Result.failure(IllegalStateException("tuning.json not found")))
                return@execute
            }
            val (text, mtime) = read
            val fileIsNewer = mtime > lastInAppTuningChangeMs && lastInAppTuningChangeMs > 0L
            val parsed = synchronized(lock) {
                TuningJsonCodec.parseAndValidate(text, tunables)
            }
            onResult(parsed.map { it to fileIsNewer })
        }
    }

    fun applyParsedTuningAsync(parsed: TuningParseResult, onComplete: (Int) -> Unit) {
        saveExec.execute {
            val changes = synchronized(lock) {
                TuningJsonCodec.applyParsed(parsed, tunables, System.currentTimeMillis())
            }
            save()
            onComplete(changes.size)
        }
    }

    fun suggestedBackupFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "stintpilot_backup_$stamp.json"
    }

    fun exportBackupJson(): String {
        synchronized(lock) {
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
            return ProfileBackup.exportJson(
                store = store,
                controllerSettings = DriftSettings.exportControllerJson(),
                tunablesStore = tunables,
                bindStore = bindings,
                modeLevels = modeLevels,
                setupManager = setups,
                trackNames = trackNames,
                appVersion = appVersionName,
                createdAt = stamp
            )
        }
    }

    fun takeAutoBackupAsync(reason: String = "auto", throttle: Boolean = true) {
        val now = System.currentTimeMillis()
        if (throttle && now - lastAutoBackupMs < AUTO_BACKUP_MIN_INTERVAL_MS) return
        lastAutoBackupMs = now
        saveExec.execute { takeAutoBackup(reason) }
    }

    fun takeAutoBackup(reason: String = "auto"): Boolean {
        val dir = appFilesDir ?: return false
        val backupDir = File(dir, "auto_backups")
        val json = exportBackupJson()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val safeReason = reason.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val fileName = "stintpilot_backup_${stamp}_${safeReason}.json"
        val ok = StorageHome.atomicWriteText(File(backupDir, fileName), json)
        appContext?.let { ctx ->
            StorageHome.safWriteTextAtomic(ctx, listOf(StorageHome.DIR_BACKUPS), fileName, "application/json", json)
        }
        if (ok) {
            pruneBackups(backupDir)
        }
        return ok
    }

    private fun pruneBackups(backupDir: File) {
        val snap = tunables.snapshot
        val keepCount = snap.getInt("backup.auto_keep_count", 10).coerceAtLeast(3)
        val dailyDays = snap.getInt("backup.auto_daily_days", 14).coerceAtLeast(1)
        val files = backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        val cutoffMs = System.currentTimeMillis() - dailyDays * 86_400_000L
        val keptDailyDays = HashSet<String>()
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        for ((idx, f) in files.withIndex()) {
            if (idx < keepCount) continue
            val dayKey = fmt.format(Date(f.lastModified()))
            if (f.lastModified() >= cutoffMs && keptDailyDays.add(dayKey)) continue
            runCatching { f.delete() }
        }
    }

    fun listBackups(): List<Pair<String, File>> {
        val dir = appFilesDir ?: return emptyList()
        val backupDir = File(dir, "auto_backups")
        return backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { it.name to it }
            ?: emptyList()
    }

    fun restoreFromPreviewAsync(
        preview: BackupPreview,
        selection: RestoreSelection,
        onComplete: (Boolean, String) -> Unit
    ) {
        saveExec.execute {
            val result = runCatching {
                lastPreRestoreBackupJson = exportBackupJson()
                takeAutoBackup("pre_restore")
                synchronized(lock) {
                    ProfileBackup.applyRestore(
                        preview = preview,
                        store = store,
                        selection = selection,
                        tunablesStore = tunables,
                        bindStore = bindings,
                        setupManager = setups,
                        trackNames = trackNames,
                        onModeLevels = { map, mode ->
                            if (mode == RestoreMode.REPLACE) {
                                for (m in StrategyMode.entries) modeLevels[m] = ModeLevel.BASE
                            }
                            for ((m, l) in map) modeLevels[m] = l
                        },
                        onControllerSettings = { ctrlObj, mode ->
                            DriftSettings.applyControllerJson(ctrlObj, replace = (mode == RestoreMode.REPLACE))
                        }
                    )
                }
                if (!save()) error("Failed to persist restored profile data")
            }
            if (result.isSuccess) {
                onComplete(true, "Backup restored (Undo available)")
            } else {
                onComplete(false, "Restore failed: ${result.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }
    }

    fun undoLastRestoreAsync(onComplete: (Boolean, String) -> Unit) {
        val raw = lastPreRestoreBackupJson
        if (raw.isNullOrBlank()) {
            onComplete(false, "No pre-restore backup available")
            return
        }
        val parsed = ProfileBackup.parseAndPreview(raw, tunables)
        if (parsed is ParseBackupResult.Ok) {
            restoreFromPreviewAsync(parsed.preview, RestoreSelection()) { ok, _ ->
                if (ok) lastPreRestoreBackupJson = null
                onComplete(ok, if (ok) "Restored to pre-restore state" else "Undo failed")
            }
        } else {
            onComplete(false, "Pre-restore backup unreadable")
        }
    }

    fun saveRaceCheckpointAsync(cp: RaceCheckpoint) {
        val ctx = appContext ?: return
        saveExec.execute {
            StorageHome.writeText(
                ctx,
                listOf(StorageHome.DIR_STATE),
                "race_checkpoint.json",
                "application/json",
                cp.toJsonString()
            )
        }
    }

    fun loadRaceCheckpoint(): RaceCheckpoint? {
        val ctx = appContext ?: return null
        val (text, _) = StorageHome.readText(ctx, listOf(StorageHome.DIR_STATE), "race_checkpoint.json") ?: return null
        return RaceCheckpoint.fromJsonString(text)
    }

    fun clearRaceCheckpointAsync() {
        val ctx = appContext ?: return
        saveExec.execute {
            runCatching {
                File(StorageHome.ensureSubdir(ctx, StorageHome.DIR_STATE), "race_checkpoint.json").delete()
            }
        }
    }

    fun resetGameLimitsAsync(gameKind: Int, onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_limits") { store.assistLimits.resetGame(gameKind) }
                ?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Game limits reset to defaults")
        }
    }

    fun resetGameAllAsync(gameKind: Int, onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_game") { store.resetGameAll(gameKind) }
                ?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Game profile reset")
        }
    }

    fun resetStrategyLearningAsync(onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_learning") {
                for (gp in GameProfiles.all) store.learner.clearGame(gp.id)
            }?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Strategy learning cleared")
        }
    }

    fun resetControllerSettingsAsync(onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_controller") { DriftSettings.resetControllerSettings() }
                ?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Controller settings reset")
        }
    }

    fun resetEverythingAsync(onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_all") {
                store.resetAll()
                tunables.resetAll("reset_all", System.currentTimeMillis())
                bindings.clearAll()
                DriftSettings.resetControllerSettings()
            }?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "All profiles and settings reset")
        }
    }

    private fun runReset(reason: String, block: () -> Unit): String? {
        return try {
            lastPreRestoreBackupJson = exportBackupJson()
            takeAutoBackup(reason)
            synchronized(lock) { block() }
            if (!save()) "Failed to save after reset" else null
        } catch (e: Exception) {
            "Reset failed: ${e.message ?: "unknown error"}"
        }
    }
}
