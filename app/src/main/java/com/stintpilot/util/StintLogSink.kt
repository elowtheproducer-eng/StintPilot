package com.stintpilot.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.stintpilot.strategy.RawCapturePolicy
import com.stintpilot.strategy.StintSessionLog
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPOutputStream

/**
 * Opens session log files in `Downloads/StintPilot/runs/<runId>/` using [StorageHome]'s
 * 3-tier fallback (SAF tree -> MediaStore -> app files dir), with compressed multi-part CSV
 * and lazy raw/hex capture (never creates empty 0-byte capture files).
 */
object StintLogSink {
    const val FOLDER = "StintPilot"

    fun open(
        context: Context,
        headerExtra: String,
        trackSlug: String = "unknown",
        modeSlug: String = "push",
        rawPolicy: RawCapturePolicy = RawCapturePolicy.AUTO,
        rawCapMb: Int = 150,
        csvPartMinutes: Int = 30,
        csvGzip: Boolean = true,
        rawWindowS: Int = 30,
        buildVersion: String = "1.0.0",
        existingRunId: String? = null
    ): Pair<StintSessionLog, String>? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val runId = existingRunId?.takeIf { it.isNotBlank() } ?: "${stamp}_${trackSlug}_${modeSlug}"
        val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val csvExt = if (csvGzip) "csv.gz" else "csv"
        val packetsName = "stintpilot_packets_${stamp}_part1.$csvExt"
        val eventsName = "stintpilot_events_$stamp.log"
        val hexName = "stintpilot_hex_$stamp.txt"
        val rawName = "stintpilot_raw_$stamp.bin.gz"

        val header = buildString {
            append("started=").append(stamp).append('\n')
            append("run_id=").append(runId).append('\n')
            append("device=").append(deviceLabel).append(" android=").append(Build.VERSION.RELEASE).append('\n')
            append("build_version=").append(buildVersion).append('\n')
            append("log_version=").append(StintSessionLog.LOG_VERSION).append('\n')
            append(headerExtra)
        }

        val runSubpath = listOf(StorageHome.DIR_RUNS, runId)
        val hasSaf = StorageHome.persistedTreeUri(context) != null

        if (hasSaf) {
            val safResult = runCatching {
                val pRaw = StorageHome.safOpenOutputStream(context, runSubpath, packetsName, if (csvGzip) "application/gzip" else "text/csv")
                    ?: return@runCatching null
                val p = if (csvGzip) GZIPOutputStream(pRaw) else pRaw
                val e = StorageHome.safOpenOutputStream(context, runSubpath, eventsName, "text/plain")
                if (e == null) { p.close(); return@runCatching null }
                val hexFactory: () -> OutputStream? = {
                    StorageHome.safOpenOutputStream(context, runSubpath, hexName, "text/plain")
                }
                val rawFactory: () -> OutputStream? = {
                    StorageHome.safOpenOutputStream(context, runSubpath, rawName, "application/gzip")
                        ?.let { GZIPOutputStream(it) }
                }
                val partFactory: (Int) -> OutputStream? = { part ->
                    val name = "stintpilot_packets_${stamp}_part$part.$csvExt"
                    StorageHome.safOpenOutputStream(context, runSubpath, name, if (csvGzip) "application/gzip" else "text/csv")
                        ?.let { if (csvGzip) GZIPOutputStream(it) else it }
                }
                StintSessionLog(
                    packetsOut = p,
                    eventsOut = e,
                    header = header,
                    hexOut = null,
                    runId = runId,
                    buildVersion = buildVersion,
                    deviceId = deviceLabel.replace(' ', '_'),
                    rawOutFactory = rawFactory,
                    hexOutFactory = hexFactory,
                    csvPartFactory = partFactory,
                    csvPartIntervalMs = csvPartMinutes * 60_000L,
                    rawPolicy = rawPolicy,
                    rawCapBytes = rawCapMb * 1024L * 1024L,
                    rawEventWindowMs = rawWindowS * 1000L
                ) to "Downloads/$FOLDER/runs/$runId/$packetsName"
            }.getOrNull()
            if (safResult != null) return safResult
        }

        val viaStore = runCatching {
            val pRaw = mediaStoreStream(context, packetsName, if (csvGzip) "application/gzip" else "text/csv")
                ?: return@runCatching null
            val p = if (csvGzip) GZIPOutputStream(pRaw) else pRaw
            val e = mediaStoreStream(context, eventsName, "text/plain")
            if (e == null) { p.close(); return@runCatching null }
            val hexFactory: () -> OutputStream? = {
                mediaStoreStream(context, hexName, "text/plain")
            }
            val rawFactory: () -> OutputStream? = {
                mediaStoreStream(context, rawName, "application/gzip")?.let { GZIPOutputStream(it) }
            }
            val partFactory: (Int) -> OutputStream? = { part ->
                val name = "stintpilot_packets_${stamp}_part$part.$csvExt"
                mediaStoreStream(context, name, if (csvGzip) "application/gzip" else "text/csv")
                    ?.let { if (csvGzip) GZIPOutputStream(it) else it }
            }
            StintSessionLog(
                packetsOut = p,
                eventsOut = e,
                header = header,
                hexOut = null,
                runId = runId,
                buildVersion = buildVersion,
                deviceId = deviceLabel.replace(' ', '_'),
                rawOutFactory = rawFactory,
                hexOutFactory = hexFactory,
                csvPartFactory = partFactory,
                csvPartIntervalMs = csvPartMinutes * 60_000L,
                rawPolicy = rawPolicy,
                rawCapBytes = rawCapMb * 1024L * 1024L,
                rawEventWindowMs = rawWindowS * 1000L
            ) to "Downloads/$FOLDER/$packetsName"
        }.getOrNull()
        if (viaStore != null) return viaStore

        return runCatching {
            val dir = StorageHome.ensureSubdir(context, StorageHome.DIR_RUNS, runId)
            val pRaw = FileOutputStream(File(dir, packetsName))
            val p = if (csvGzip) GZIPOutputStream(pRaw) else pRaw
            val e = FileOutputStream(File(dir, eventsName))
            StintSessionLog(
                packetsOut = p,
                eventsOut = e,
                header = header + "note=Downloads was not writable, using app files dir\n",
                hexOut = null,
                runId = runId,
                buildVersion = buildVersion,
                deviceId = deviceLabel.replace(' ', '_'),
                rawOutFactory = { GZIPOutputStream(FileOutputStream(File(dir, rawName))) },
                hexOutFactory = { FileOutputStream(File(dir, hexName)) },
                csvPartFactory = { part ->
                    val name = "stintpilot_packets_${stamp}_part$part.$csvExt"
                    val s = FileOutputStream(File(dir, name))
                    if (csvGzip) GZIPOutputStream(s) else s
                },
                csvPartIntervalMs = csvPartMinutes * 60_000L,
                rawPolicy = rawPolicy,
                rawCapBytes = rawCapMb * 1024L * 1024L,
                rawEventWindowMs = rawWindowS * 1000L
            ) to File(dir, packetsName).absolutePath
        }.getOrNull()
    }

    private fun mediaStoreStream(context: Context, name: String, mime: String): OutputStream? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        return context.contentResolver.openOutputStream(uri, "w")
    }
}
