package com.stintpilot.util

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.stintpilot.strategy.RawCapturePolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class StorageRoute(val label: String) {
    SAF_TREE("Downloads/StintPilot (Folder Grant)"),
    MEDIA_STORE("MediaStore (App-created only)"),
    APP_FILES("App Private Folder (Fallback)")
}

data class FolderCheckRouteResult(
    val route: StorageRoute,
    val available: Boolean,
    val writeOk: Boolean,
    val readOk: Boolean,
    val renameOk: Boolean,
    val listOk: Boolean,
    val detail: String
)

data class RunFolderInfo(
    val name: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val route: StorageRoute,
    val pathOrUri: String
)

/**
 * Manages `Downloads/StintPilot/` folder access with 3-tier fallback:
 * 1. Persisted SAF `OpenDocumentTree` grant (`DocumentsContract`, zero external deps)
 * 2. `MediaStore.Downloads`
 * 3. App files directory
 *
 * All operations run off `drift-input`. Writes use temp-then-rename when on File/SAF.
 */
object StorageHome {
    const val PREFS_NAME = "stintpilot_storage"
    const val KEY_TREE_URI = "tree_uri"
    const val KEY_LAST_TUNING_INAPP_MS = "last_tuning_inapp_ms"
    const val FOLDER_ROOT = "StintPilot"

    const val DIR_RUNS = "runs"
    const val DIR_BACKUPS = "backups"
    const val DIR_TUNING = "tuning"
    const val DIR_SETUPS = "setups"
    const val DIR_LEARNED = "learned"
    const val DIR_STATE = "state"
    const val DIR_EXPORTS = "exports"

    fun persistedTreeUri(context: Context): Uri? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val hasPerm = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (hasPerm) uri else null
    }

    fun saveTreeUri(context: Context, uri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TREE_URI, uri.toString()).apply()
    }

    fun clearTreeUri(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_TREE_URI).apply()
    }

    fun activeRoute(context: Context): StorageRoute {
        if (persistedTreeUri(context) != null) return StorageRoute.SAF_TREE
        return StorageRoute.MEDIA_STORE
    }

    fun appRootDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER_ROOT).apply { mkdirs() }

    fun ensureSubdir(context: Context, vararg segments: String): File {
        var cur = appRootDir(context)
        for (s in segments) cur = File(cur, s)
        cur.mkdirs()
        return cur
    }

    /** Atomic write to app-local file (temp then rename). */
    fun atomicWriteFile(dst: File, bytes: ByteArray): Boolean = try {
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, "${dst.name}.tmp")
        FileOutputStream(tmp).use { it.write(bytes) }
        if (!tmp.renameTo(dst)) {
            FileOutputStream(dst).use { it.write(bytes) }
            tmp.delete()
        }
        true
    } catch (e: Exception) {
        Diag.log("StorageHome atomicWriteFile failed (${dst.name}): ${e.message}")
        false
    }

    fun atomicWriteText(dst: File, text: String): Boolean =
        atomicWriteFile(dst, text.toByteArray(Charsets.UTF_8))

    // ---- SAF DocumentsContract helpers ----

    fun safEnsureSubdir(resolver: ContentResolver, treeUri: Uri, segments: List<String>): Uri? {
        var parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        for (seg in segments) {
            val existing = safFindChild(resolver, treeUri, parentDocId, seg)
            if (existing != null) {
                parentDocUri = existing.first
                parentDocId = existing.second
            } else {
                val created = runCatching {
                    DocumentsContract.createDocument(
                        resolver,
                        parentDocUri,
                        DocumentsContract.Document.MIME_TYPE_DIR,
                        seg
                    )
                }.getOrNull() ?: return null
                parentDocUri = created
                parentDocId = DocumentsContract.getDocumentId(created)
            }
        }
        return parentDocUri
    }

    private fun safFindChild(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
        displayName: String
    ): Pair<Uri, String>? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME
        )
        runCatching {
            resolver.query(childrenUri, proj, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                while (c.moveToNext()) {
                    if (c.getString(nameIdx) == displayName) {
                        val docId = c.getString(idIdx)
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId) to docId
                    }
                }
            }
        }
        return null
    }

    fun safWriteTextAtomic(
        context: Context,
        subpath: List<String>,
        fileName: String,
        mime: String,
        text: String
    ): Boolean {
        val treeUri = persistedTreeUri(context) ?: return false
        val resolver = context.contentResolver
        val dirUri = safEnsureSubdir(resolver, treeUri, subpath) ?: return false
        val dirDocId = DocumentsContract.getDocumentId(dirUri)
        val tmpName = "$fileName.tmp"
        safFindChild(resolver, treeUri, dirDocId, tmpName)?.let {
            runCatching { DocumentsContract.deleteDocument(resolver, it.first) }
        }
        val tmpUri = runCatching {
            DocumentsContract.createDocument(resolver, dirUri, mime, tmpName)
        }.getOrNull() ?: return false
        val wrote = runCatching {
            resolver.openOutputStream(tmpUri, "wt")?.use {
                it.write(text.toByteArray(Charsets.UTF_8))
            }
            true
        }.getOrDefault(false)
        if (!wrote) {
            runCatching { DocumentsContract.deleteDocument(resolver, tmpUri) }
            return false
        }
        safFindChild(resolver, treeUri, dirDocId, fileName)?.let {
            runCatching { DocumentsContract.deleteDocument(resolver, it.first) }
        }
        val renamed = runCatching {
            DocumentsContract.renameDocument(resolver, tmpUri, fileName) != null
        }.getOrDefault(false)
        return renamed
    }

    fun safReadText(context: Context, subpath: List<String>, fileName: String): Pair<String, Long>? {
        val treeUri = persistedTreeUri(context) ?: return null
        val resolver = context.contentResolver
        val dirUri = safEnsureSubdir(resolver, treeUri, subpath) ?: return null
        val dirDocId = DocumentsContract.getDocumentId(dirUri)
        val child = safFindChild(resolver, treeUri, dirDocId, fileName) ?: return null
        var mtime = 0L
        runCatching {
            resolver.query(child.first, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
                if (c.moveToFirst()) mtime = c.getLong(0)
            }
        }
        val text = runCatching {
            resolver.openInputStream(child.first)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull() ?: return null
        return text to mtime
    }

    fun safListFiles(context: Context, subpath: List<String>): List<Triple<String, Long, Long>> {
        val treeUri = persistedTreeUri(context) ?: return emptyList()
        val resolver = context.contentResolver
        val dirUri = safEnsureSubdir(resolver, treeUri, subpath) ?: return emptyList()
        val dirDocId = DocumentsContract.getDocumentId(dirUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val out = ArrayList<Triple<String, Long, Long>>()
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        runCatching {
            resolver.query(childrenUri, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    out += Triple(c.getString(0) ?: "", c.getLong(1), c.getLong(2))
                }
            }
        }
        return out
    }

    fun safOpenOutputStream(
        context: Context,
        subpath: List<String>,
        fileName: String,
        mime: String
    ): OutputStream? {
        val treeUri = persistedTreeUri(context) ?: return null
        val resolver = context.contentResolver
        val dirUri = safEnsureSubdir(resolver, treeUri, subpath) ?: return null
        val docUri = runCatching {
            DocumentsContract.createDocument(resolver, dirUri, mime, fileName)
        }.getOrNull() ?: return null
        return runCatching { resolver.openOutputStream(docUri, "w") }.getOrNull()
    }

    /** Writes text through the fallback chain: SAF tree -> App files dir. */
    fun writeText(context: Context, subpath: List<String>, fileName: String, mime: String, text: String): StorageRoute {
        if (safWriteTextAtomic(context, subpath, fileName, mime, text)) return StorageRoute.SAF_TREE
        val dir = ensureSubdir(context, *subpath.toTypedArray())
        atomicWriteText(File(dir, fileName), text)
        return StorageRoute.APP_FILES
    }

    /** Reads text through the fallback chain: SAF tree -> App files dir. Returns (text, lastModifiedMs). */
    fun readText(context: Context, subpath: List<String>, fileName: String): Pair<String, Long>? {
        safReadText(context, subpath, fileName)?.let { return it }
        val f = File(ensureSubdir(context, *subpath.toTypedArray()), fileName)
        if (!f.exists()) return null
        return runCatching { f.readText(Charsets.UTF_8) to f.lastModified() }.getOrNull()
    }

    /** Folder self-test (10H): tests write, read, rename, list across all 3 routes. */
    fun runFolderCheck(context: Context): List<FolderCheckRouteResult> {
        val results = ArrayList<FolderCheckRouteResult>(3)
        val probeToken = "stintpilot_check_${System.currentTimeMillis()}"

        // 1. SAF Tree
        val treeUri = persistedTreeUri(context)
        if (treeUri == null) {
            results += FolderCheckRouteResult(StorageRoute.SAF_TREE, false, false, false, false, false, "No folder grant saved")
        } else {
            val res = runCatching {
                val resolver = context.contentResolver
                val dirUri = safEnsureSubdir(resolver, treeUri, listOf(DIR_STATE)) ?: error("mkdir failed")
                val docUri = DocumentsContract.createDocument(resolver, dirUri, "text/plain", "check.tmp") ?: error("create failed")
                resolver.openOutputStream(docUri, "wt")?.use { it.write(probeToken.toByteArray()) } ?: error("write failed")
                val renamed = DocumentsContract.renameDocument(resolver, docUri, "check_ok.txt") ?: error("rename failed")
                val readBack = resolver.openInputStream(renamed)?.bufferedReader()?.use { it.readText() }
                val readOk = readBack == probeToken
                val listed = safListFiles(context, listOf(DIR_STATE)).any { it.first == "check_ok.txt" }
                DocumentsContract.deleteDocument(resolver, renamed)
                FolderCheckRouteResult(StorageRoute.SAF_TREE, true, true, readOk, true, listed, "All operations passed")
            }.getOrElse { e ->
                FolderCheckRouteResult(StorageRoute.SAF_TREE, true, false, false, false, false, "Error: ${e.message}")
            }
            results += res
        }

        // 2. MediaStore
        val msRes = runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "stintpilot_check.txt")
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER_ROOT/$DIR_STATE")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("insert null")
            context.contentResolver.openOutputStream(uri, "w")?.use { it.write(probeToken.toByteArray()) } ?: error("openOut null")
            val readBack = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            context.contentResolver.delete(uri, null, null)
            FolderCheckRouteResult(StorageRoute.MEDIA_STORE, true, true, readBack == probeToken, false, false, "Write & read-back passed")
        }.getOrElse { e ->
            FolderCheckRouteResult(StorageRoute.MEDIA_STORE, false, false, false, false, false, "Error: ${e.message}")
        }
        results += msRes

        // 3. App Files
        val appRes = runCatching {
            val dir = ensureSubdir(context, DIR_STATE)
            val tmp = File(dir, "check.tmp")
            val dst = File(dir, "check_ok.txt")
            tmp.writeText(probeToken)
            val renameOk = tmp.renameTo(dst)
            val readOk = dst.readText() == probeToken
            val listOk = dir.listFiles()?.any { it.name == "check_ok.txt" } == true
            dst.delete()
            FolderCheckRouteResult(StorageRoute.APP_FILES, true, true, readOk, renameOk, listOk, "All operations passed")
        }.getOrElse { e ->
            FolderCheckRouteResult(StorageRoute.APP_FILES, false, false, false, false, false, "Error: ${e.message}")
        }
        results += appRes

        return results
    }

    fun freeSpaceBytes(context: Context): Long = runCatching {
        val stat = StatFs(appRootDir(context).absolutePath)
        stat.availableBytes
    }.getOrDefault(0L)

    /** Estimates compressed log + raw capture size for a planned race duration (2.5 rule 7). */
    fun projectedRaceBytes(durationMinutes: Int, policy: RawCapturePolicy, fullLimitMin: Int, rawCapMb: Int): Long {
        val csvPerMinBytes = 220_000L // gzip-compressed ~45 rows/s estimate
        val csvTotal = csvPerMinBytes * durationMinutes.coerceAtLeast(1)
        val effectiveFull = policy == RawCapturePolicy.FULL || (policy == RawCapturePolicy.AUTO && durationMinutes <= fullLimitMin)
        val rawTotal = when {
            policy == RawCapturePolicy.PARSED_ONLY -> 0L
            effectiveFull -> (3_500_000L * durationMinutes).coerceAtMost(rawCapMb * 1024L * 1024L)
            else -> (1_500_000L * durationMinutes.coerceAtMost(20)).coerceAtMost(rawCapMb * 1024L * 1024L)
        }
        return csvTotal + rawTotal
    }

    fun listRunFolders(context: Context): List<RunFolderInfo> {
        val out = ArrayList<RunFolderInfo>()
        val localRuns = ensureSubdir(context, DIR_RUNS)
        localRuns.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            out += RunFolderInfo(dir.name, size, dir.lastModified(), StorageRoute.APP_FILES, dir.absolutePath)
        }
        return out.sortedByDescending { it.sizeBytes }
    }

    fun deleteRunFolder(info: RunFolderInfo): Boolean {
        if (info.route == StorageRoute.APP_FILES) {
            return runCatching { File(info.pathOrUri).deleteRecursively() }.getOrDefault(false)
        }
        return false
    }

    /** Packages all files in a run folder into a single export zip (10C, 10F). */
    fun exportRunToZip(context: Context, runFolderName: String): File? {
        val runDir = File(ensureSubdir(context, DIR_RUNS), runFolderName)
        if (!runDir.exists()) return null
        val exportDir = ensureSubdir(context, DIR_EXPORTS)
        val zipFile = File(exportDir, "$runFolderName.zip")
        return runCatching {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                runDir.listFiles()?.filter { it.isFile }?.forEach { file ->
                    zos.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            zipFile
        }.getOrNull()
    }

    fun stampNow(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
