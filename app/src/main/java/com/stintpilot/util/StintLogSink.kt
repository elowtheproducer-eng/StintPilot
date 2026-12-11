package com.stintpilot.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.stintpilot.strategy.StintSessionLog
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Opens the always-on session log files in Downloads/StintPilot (falls back to the app's own files dir). */
object StintLogSink {
    const val FOLDER = "StintPilot"

    /** Returns the log (not yet started) and the human readable location, or null if nothing could be opened. */
    fun open(context: Context, headerExtra: String): Pair<StintSessionLog, String>? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val packetsName = "stintpilot_packets_$stamp.csv"
        val eventsName = "stintpilot_events_$stamp.log"
        val hexName = "stintpilot_hex_$stamp.txt"
        val header = buildString {
            append("started=").append(stamp).append('\n')
            append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" android=").append(Build.VERSION.RELEASE).append('\n')
            append("log_version=2\n")
            append(headerExtra)
        }
        val viaStore = runCatching {
            val p = mediaStoreStream(context, packetsName, "text/csv") ?: return@runCatching null
            val e = mediaStoreStream(context, eventsName, "text/plain")
            if (e == null) { p.close(); return@runCatching null }
            val h = runCatching { mediaStoreStream(context, hexName, "text/plain") }.getOrNull()
            StintSessionLog(p, e, header, h) to "Downloads/$FOLDER/$packetsName"
        }.getOrNull()
        if (viaStore != null) return viaStore
        return runCatching {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER).apply { mkdirs() }
            StintSessionLog(
                FileOutputStream(File(dir, packetsName)),
                FileOutputStream(File(dir, eventsName)),
                header + "note=Downloads was not writable, using app files dir\n",
                runCatching { FileOutputStream(File(dir, hexName)) }.getOrNull()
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
