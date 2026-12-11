package com.stintpilot.voice

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Manifest of spoken lines. File name = id + ".mp3". Change the id if you change the wording. */
object VoiceLines {
    val all = linkedMapOf(
        "tire_falloff_window" to "Tire falloff window.",
        "fuel_low" to "Fuel is low. Two laps or less.",
        "box_this_lap" to "Box this lap.",
        "stint_reset" to "Stint reset.",
        "telemetry_late" to "Telemetry is late. Assists paused."
    )
}

enum class TtsProvider(val label: String, val defaultVoice: String) {
    SPEECHIFY("Speechify", "george"),
    ELEVENLABS("ElevenLabs", "21m00Tcm4TlvDq8ikWAM"),
    OPENAI("OpenAI", "alloy");

    /** Blocking. Returns MP3 bytes. */
    fun synthesize(key: String, voice: String, text: String): ByteArray {
        val body = JSONObject()
        val url = when (this) {
            SPEECHIFY -> "https://api.speechify.ai/v1/audio/speech".also {
                body.put("input", text).put("voice_id", voice).put("audio_format", "mp3")
            }
            ELEVENLABS -> "https://api.elevenlabs.io/v1/text-to-speech/${Uri.encode(voice)}".also {
                body.put("text", text).put("model_id", "eleven_multilingual_v2")
            }
            OPENAI -> "https://api.openai.com/v1/audio/speech".also {
                body.put("model", "tts-1").put("input", text).put("voice", voice)
            }
        }
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000; c.readTimeout = 30000; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            if (this == ELEVENLABS) c.setRequestProperty("xi-api-key", key)
            else c.setRequestProperty("Authorization", "Bearer $key")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            check(c.responseCode in 200..299) { "$label HTTP ${c.responseCode}" }
            val bytes = c.inputStream.use { it.readBytes() }
            return if (this == SPEECHIFY)
                Base64.decode(JSONObject(String(bytes)).getString("audio_data"), Base64.DEFAULT)
            else bytes
        } finally { c.disconnect() }
    }
}

/** A bank is a plain folder of MP3s picked through the system folder picker. */
class VoiceBank(private val context: Context, private val tree: Uri) {
    private val root = Docs.buildDocumentUriUsingTree(tree, Docs.getTreeDocumentId(tree))

    /** id -> file uri for every non-empty manifest line present. */
    fun scan(): Map<String, Uri> {
        val found = HashMap<String, Uri>()
        val kids = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getTreeDocumentId(tree))
        val cols = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID, Docs.Document.COLUMN_DISPLAY_NAME, Docs.Document.COLUMN_SIZE)
        context.contentResolver.query(kids, cols, null, null, null)?.use {
            while (it.moveToNext()) {
                val id = it.getString(1).removeSuffix(".mp3")
                if (id in VoiceLines.all && it.getLong(2) > 0)
                    found[id] = Docs.buildDocumentUriUsingTree(tree, it.getString(0))
            }
        }
        return found
    }

    /** Overwrites an existing line only after the new audio has been received. */
    fun save(id: String, audio: ByteArray, existing: Uri?) {
        val uri = existing ?: Docs.createDocument(context.contentResolver, root, "audio/mpeg", "$id.mp3")
            ?: error("cannot create $id.mp3")
        context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(audio) }
    }
}
