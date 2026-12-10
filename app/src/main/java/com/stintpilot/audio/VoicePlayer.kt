package com.stintpilot.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Process
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking, low-priority background voice callout player.
 *
 * All SAF Uri opening, MP3 decoding, and MediaPlayer preparation/playback happen on a dedicated
 * background-priority thread (`stint-voice-audio`), so voice callouts never stall the Main/UI
 * thread (where physical controller MotionEvents arrive) or contend with the `drift-input` thread.
 */
class VoicePlayer(context: Context) {
    private val appContext = context.applicationContext
    private val queue = ArrayBlockingQueue<Uri>(8)
    private val released = AtomicBoolean(false)
    @Volatile private var activePlayer: MediaPlayer? = null
    @Volatile private var activeLatch: CountDownLatch? = null

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val worker = Thread({
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runLoop()
    }, "stint-voice-audio").apply {
        isDaemon = true
        start()
    }

    /** Enqueues a voice clip without blocking. Drops if the queue is full or player is released. */
    fun play(uri: Uri) {
        if (released.get()) return
        queue.offer(uri)
    }

    private fun runLoop() {
        while (!released.get()) {
            val uri = try {
                queue.take()
            } catch (_: InterruptedException) {
                if (released.get()) break else continue
            }
            if (released.get()) break
            playBlocking(uri)
        }
        releaseActivePlayer()
    }

    private fun playBlocking(uri: Uri) {
        releaseActivePlayer()
        val done = CountDownLatch(1)
        activeLatch = done
        val mp = MediaPlayer()
        activePlayer = mp
        try {
            mp.setAudioAttributes(attrs)
            mp.setDataSource(appContext, uri)
            mp.setOnCompletionListener { done.countDown() }
            mp.setOnErrorListener { _, _, _ ->
                done.countDown()
                true
            }
            mp.prepare()
            if (!released.get()) {
                mp.start()
                done.await(10L, TimeUnit.SECONDS)
            }
        } catch (_: Exception) {
            // Swallow playback errors; voice callouts must never crash or stall driving.
        } finally {
            activeLatch = null
            if (activePlayer === mp) activePlayer = null
            runCatching { mp.release() }
        }
    }

    private fun releaseActivePlayer() {
        activeLatch?.countDown()
        val mp = activePlayer
        activePlayer = null
        if (mp != null) {
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        queue.clear()
        activeLatch?.countDown()
        worker.interrupt()
        releaseActivePlayer()
    }
}
