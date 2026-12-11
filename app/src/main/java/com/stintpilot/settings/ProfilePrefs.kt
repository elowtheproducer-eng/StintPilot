package com.stintpilot.settings

import android.content.Context
import android.content.SharedPreferences
import com.stintpilot.strategy.BackupPreview
import com.stintpilot.strategy.GameProfileStore
import com.stintpilot.strategy.GameProfiles
import com.stintpilot.strategy.ProfileBackup
import com.stintpilot.strategy.RestoreMode
import com.stintpilot.strategy.RestoreSelection
import com.stintpilot.util.Diag
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Android persistence, automatic backups (last 5 kept), SAF backup export/restore, and
 * profile resets (Sections 4, 8A, 8E). All I/O runs off `drift-input` using temp-file-then-rename.
 */
object ProfilePrefs {
    private const val PREF_NAME = "stintpilot_profiles"
    private const val KEY_JSON = "store_json"
    private const val KEY_LEGACY_BACKED_UP = "legacy_brake_ceilings_backed_up"
    private const val MAX_AUTO_BACKUPS = 5

    private var prefs: SharedPreferences? = null
    private var appFilesDir: File? = null
    private var appVersionName: String = "1.0"
    val lock = Any()
    val store = GameProfileStore()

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
        }
        val toBackup = legacyRawToBackup
        if (toBackup != null) {
            saveExec.execute { writeLegacyBackup(toBackup) }
        }
    }

    private fun writeLegacyBackup(raw: String) {
        val dir = appFilesDir ?: return
        runCatching {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            atomicWriteText(File(dir, "legacy_store_backup_$stamp.json"), raw)
            synchronized(lock) {
                prefs?.edit()?.putBoolean(KEY_LEGACY_BACKED_UP, true)?.apply()
            }
        }
    }

    private fun atomicWriteText(dst: File, content: String): Boolean {
        return try {
            dst.parentFile?.mkdirs()
            val tmp = File(dst.parentFile, "${dst.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(dst)) {
                dst.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            Diag.log("ProfilePrefs write failed (${dst.name}): ${e.message}")
            false
        }
    }

    fun save(): Boolean {
        synchronized(lock) {
            val json = store.toJsonString()
            val dir = appFilesDir
            val fileOk = if (dir != null) atomicWriteText(File(dir, "profile_store.json"), json) else true
            val prefOk = prefs?.edit()?.putString(KEY_JSON, json)?.commit() ?: true
            return fileOk && prefOk
        }
    }

    /** Offloads lock acquisition, JSON serialization, and atomic write off the input thread. */
    fun saveAsync() {
        saveExec.execute { save() }
    }

    fun suggestedBackupFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "StintPilot_backup_$stamp.json"
    }

    fun exportBackupJson(): String {
        synchronized(lock) {
            val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
            return ProfileBackup.exportJson(
                store = store,
                controllerSettings = DriftSettings.exportControllerJson(),
                appVersion = appVersionName,
                createdAt = stamp
            )
        }
    }

    /** Takes an automatic backup in app storage, keeping the last 5 (oldest deleted). */
    fun takeAutoBackup(reason: String = "auto"): Boolean {
        val dir = appFilesDir ?: return false
        val backupDir = File(dir, "auto_backups")
        val json = exportBackupJson()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val safeReason = reason.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val ok = atomicWriteText(File(backupDir, "StintPilot_auto_${stamp}_${safeReason}.json"), json)
        if (ok) {
            val files = backupDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
                ?.sortedBy { it.name }
                ?: emptyList()
            if (files.size > MAX_AUTO_BACKUPS) {
                for (i in 0 until (files.size - MAX_AUTO_BACKUPS)) {
                    runCatching { files[i].delete() }
                }
            }
        }
        return ok
    }

    fun restoreFromPreviewAsync(
        preview: BackupPreview,
        selection: RestoreSelection,
        onComplete: (Boolean, String) -> Unit
    ) {
        saveExec.execute {
            val result = runCatching {
                takeAutoBackup("pre_restore")
                synchronized(lock) {
                    ProfileBackup.applyRestore(preview, store, selection) { ctrlObj, mode ->
                        DriftSettings.applyControllerJson(ctrlObj, replace = (mode == RestoreMode.REPLACE))
                    }
                }
                if (!save()) error("Failed to persist restored profile data")
            }
            if (result.isSuccess) {
                onComplete(true, "Backup restored")
            } else {
                onComplete(false, "Restore failed: ${result.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }
    }

    fun resetGameLimitsAsync(gameKind: Int, onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_limits") {
                store.assistLimits.resetGame(gameKind)
            }?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Game limits reset to defaults")
        }
    }

    fun resetGameAllAsync(gameKind: Int, onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_game") {
                store.resetGameAll(gameKind)
            }?.let { err -> onComplete(false, err); return@execute }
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
            runReset("reset_controller") {
                DriftSettings.resetControllerSettings()
            }?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "Controller settings reset")
        }
    }

    fun resetEverythingAsync(onComplete: (Boolean, String) -> Unit) {
        saveExec.execute {
            runReset("reset_all") {
                store.resetAll()
                DriftSettings.resetControllerSettings()
            }?.let { err -> onComplete(false, err); return@execute }
            onComplete(true, "All profiles and settings reset")
        }
    }

    private fun runReset(reason: String, block: () -> Unit): String? {
        return try {
            takeAutoBackup(reason)
            synchronized(lock) { block() }
            if (!save()) "Failed to save after reset" else null
        } catch (e: Exception) {
            "Reset failed: ${e.message ?: "unknown error"}"
        }
    }
}
