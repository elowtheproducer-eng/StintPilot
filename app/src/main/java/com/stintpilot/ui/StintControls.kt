package com.stintpilot.ui

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.stintpilot.strategy.StintHub
import com.stintpilot.voice.*
import kotlinx.coroutines.*

/** Reset button, voice builder dialog and live callouts. */
@Composable
fun StintControls(hub: StintHub, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("voice", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)) }
    var provider by remember { mutableStateOf(TtsProvider.valueOf(prefs.getString("provider", "SPEECHIFY")!!)) }
    var key by remember { mutableStateOf(prefs.getString("key_${provider.name}", "")!!) }
    var voice by remember { mutableStateOf(prefs.getString("voice_${provider.name}", provider.defaultVoice)!!) }
    var files by remember { mutableStateOf(emptyMap<String, Uri>()) }
    var status by remember { mutableStateOf("Choose a voice bank folder.") }
    var busy by remember { mutableStateOf(false) }

    fun bank() = VoiceBank(context, Uri.parse(folder))
    fun play(id: String) {
        val uri = files[id] ?: return
        runCatching {
            MediaPlayer.create(context, uri)?.apply { setOnCompletionListener { it.release() }; start() }
        }
    }

    // Scan on load and on folder change; open the dialog if lines are missing.
    LaunchedEffect(folder) {
        if (folder == null) return@LaunchedEffect
        runCatching { withContext(Dispatchers.IO) { bank().scan() } }.onSuccess {
            files = it
            val missing = VoiceLines.all.size - it.size
            status = if (missing == 0) "Voice bank complete." else "$missing line(s) missing."
            if (missing > 0) open = true
        }.onFailure { status = "Cannot read folder, choose it again." }
    }

    // Each callout fires once, and re-arms when its condition clears.
    val latest by rememberUpdatedState(files)
    LaunchedEffect(Unit) {
        val active = HashSet<String>()
        while (true) {
            val f = hub.forecast
            val now = mapOf(
                "tire_falloff_window" to (f.tireCliffLapsLeft <= 1f),
                "fuel_low" to (f.fuelLapsLeft <= 2f),
                "box_this_lap" to (f.pitByLap > 0 && f.lap >= f.pitByLap)
            )
            for ((id, on) in now) {
                if (!on) active.remove(id)
                else if (id in latest && active.add(id)) { play(id); delay(2500) }
            }
            delay(500)
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.edit().putString("folder", uri.toString()).apply()
            files = emptyMap()
            folder = uri.toString()
        }
    }

    fun build(all: Boolean) {
        if (folder == null || key.isBlank()) { status = "Folder and API key are required."; return }
        prefs.edit().putString("provider", provider.name).putString("key_${provider.name}", key.trim())
            .putString("voice_${provider.name}", voice.trim()).apply()
        busy = true
        scope.launch {
            runCatching {
                val have = withContext(Dispatchers.IO) { bank().scan() }
                val todo = VoiceLines.all.filterKeys { all || it !in have }
                var n = 0
                for ((id, text) in todo) {
                    status = "Generating ${++n}/${todo.size}"
                    withContext(Dispatchers.IO) {
                        bank().save(id, provider.synthesize(key.trim(), voice.trim(), text), have[id])
                    }
                }
                files = withContext(Dispatchers.IO) { bank().scan() }
                status = "Done: ${files.size}/${VoiceLines.all.size} lines."
            }.onFailure { status = "Failed: ${it.message}" }
            busy = false
        }
    }

    Row(modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { hub.resetRequested = true; play("stint_reset") }) { Text("RESET STINT") }
        OutlinedButton(onClick = { open = true }) { Text("Voice") }
    }

    if (open) AlertDialog(
        onDismissRequest = { open = false },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        title = { Text("Voice Builder") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row {
                    TtsProvider.values().forEach { p ->
                        TextButton(enabled = !busy, onClick = {
                            provider = p
                            key = prefs.getString("key_${p.name}", "")!!
                            voice = prefs.getString("voice_${p.name}", p.defaultVoice)!!
                        }) { Text(if (p == provider) "● ${p.label}" else p.label) }
                    }
                }
                OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(voice, { voice = it }, label = { Text("Voice ID") }, singleLine = true)
                TextButton(enabled = !busy, onClick = { picker.launch(null) }) { Text("Choose bank folder") }
                Text(status)
                Button(enabled = !busy, onClick = { build(false) }) { Text("Build Voice Bank (missing only)") }
                OutlinedButton(enabled = !busy, onClick = { build(true) }) { Text("Rebuild Voice Bank (all)") }
            }
        }
    )
}
