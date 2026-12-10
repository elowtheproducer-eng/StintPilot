package com.stintpilot.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Low-latency, zero-allocation soft mechanical click using a static PCM AudioTrack.
 * Fires on centre crossing and snap completion. No haptics.
 *
 * [play] is strictly non-blocking and lock-free: it sets an atomic flag and unparks a dedicated
 * `stint-click-audio` thread so Binder IPC to AudioFlinger can never stall the `drift-input`
 * thread or delay throttle/brake packets.
 */
class CenterClickAudio {
    @Volatile private var track: AudioTrack? = null
    private var lastVolume: Float = -1f

    @Volatile private var pendingVolume: Float = 0f
    private val playPending = AtomicBoolean(false)
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    fun init() {
        if (track != null) return
        runCatching {
            val sampleRate = 44100
            val durationSamples = (sampleRate * 0.014f).toInt() // 14 ms soft click
            val pcm = ShortArray(durationSamples)
            for (i in 0 until durationSamples) {
                val t = i.toFloat() / sampleRate
                val env = exp(-t * 320.0).toFloat()
                val tone = sin(2.0 * PI * 1450.0 * t).toFloat() * 0.6f +
                    sin(2.0 * PI * 720.0 * t).toFloat() * 0.4f
                pcm[i] = (tone * env * 14000f).toInt().coerceIn(-32767, 32767).toShort()
            }
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val fmt = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val t = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            t.write(pcm, 0, pcm.size)
            track = t

            if (running.compareAndSet(false, true)) {
                val w = Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    runAudioLoop()
                }, "stint-click-audio").apply {
                    isDaemon = true
                    start()
                }
                worker = w
            }
        }
    }

    /** Non-blocking, zero-IPC trigger safe to call from the 250 Hz input thread. */
    fun play(volume: Float) {
        if (track == null || !running.get()) return
        val v = volume.coerceIn(0f, 1f)
        if (v <= 0.01f) return
        pendingVolume = v
        playPending.set(true)
        LockSupport.unpark(worker)
    }

    private fun runAudioLoop() {
        while (running.get()) {
            if (!playPending.getAndSet(false)) {
                LockSupport.park()
                continue
            }
            val t = track ?: continue
            val v = pendingVolume
            runCatching {
                if (v != lastVolume) {
                    t.setVolume(v)
                    lastVolume = v
                }
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    t.pause()
                }
                t.reloadStaticData()
                t.play()
            }
        }
    }

    fun release() {
        running.set(false)
        playPending.set(false)
        val w = worker
        worker = null
        if (w != null) {
            LockSupport.unpark(w)
            runCatching { w.join(200L) }
        }
        runCatching {
            track?.stop()
            track?.release()
        }
        track = null
    }
}
