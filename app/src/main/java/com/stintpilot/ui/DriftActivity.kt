package com.stintpilot.ui

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import com.stintpilot.auth.XboxAuth
import com.stintpilot.input.DriftInputLoop
import com.stintpilot.input.InputChannel
import com.stintpilot.input.PhysicalPad
import com.stintpilot.input.RumbleOutput
import com.stintpilot.input.VibrationParser
import com.stintpilot.input.VibrationReport
import com.stintpilot.input.WebRtcInputTransportSink
import com.stintpilot.latency.OsHints
import com.stintpilot.settings.DriftSettings
import com.stintpilot.settings.ProfilePrefs
import com.stintpilot.settings.ResolutionTier
import com.stintpilot.stream.HomeConsoleSource
import com.stintpilot.stream.PeerManager
import com.stintpilot.stream.StreamSession
import com.stintpilot.telemetry.NetInfo
import com.stintpilot.telemetry.TelemetryReceiver
import com.stintpilot.util.Diag
import java.util.concurrent.Executors

class DriftActivity : ComponentActivity() {
    companion object {
        const val EXTRA_CONSOLE_ID = "console_id"
        const val EXTRA_CONSOLE_NAME = "console_name"
        const val EXTRA_SESSION_HOST = "session_host"
        const val EXTRA_SESSION_PATH = "session_path"
        const val EXTRA_ACTIVE_TIER = "active_tier"
        const val EXTRA_PRACTICE_MODE = "practice_mode"
    }

    private lateinit var osHints: OsHints
    private lateinit var physicalPad: PhysicalPad
    private lateinit var inputLoop: DriftInputLoop
    private val telemetryReceiver = TelemetryReceiver()
    private val stintHub = com.stintpilot.strategy.StintHub()
    private var stintLog: com.stintpilot.strategy.StintSessionLog? = null
    private var stintLogPath by mutableStateOf("")
    private var logRecording by mutableStateOf(false)
    private lateinit var rumble: RumbleOutput

    @Volatile private var inputChannel: InputChannel? = null
    private var peerManager: PeerManager? = null

    private val telemetryExec = Executors.newSingleThreadExecutor { r -> Thread(r, "udp-ctrl").apply { isDaemon = true } }
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var netWatchRunning = false
    private var netWatchThread: Thread? = null

    private var lastBackMs = 0L
    private var linkStatus by mutableStateOf("Connecting...")
    private var rttMs by mutableFloatStateOf(0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DriftSettings.init(this)
        ProfilePrefs.init(this)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = lp

        osHints = OsHints(this)
        val initialWifiLockHeld = osHints.applyAll()

        rumble = RumbleOutput(this)
        physicalPad = PhysicalPad()
        // Always-on session log (Downloads/StintPilot). Opened before the loop so the first packet is captured.
        com.stintpilot.util.StintLogSink.open(this, "single_player_guard=" + stintHub.guardText() + "\n")?.let { (log, path) ->
            stintLog = log
            stintLogPath = path
            logRecording = true
            log.start()
            log.event("session start log=$path")
            log.event("wifi_lock held=$initialWifiLockHeld")
        }
        inputLoop = DriftInputLoop(
            physicalPad = physicalPad,
            inputChannelProvider = { inputChannel },
            telemetryReceiver = telemetryReceiver,
            stintHub = stintHub,
            stintLog = stintLog,
            profileStore = ProfilePrefs.store,
            onProfileStoreUpdated = { ProfilePrefs.saveAsync() }
        )

        telemetryReceiver.stintHub = stintHub
        telemetryReceiver.stintLog = stintLog
        val initPort = DriftSettings.tuning.assist.telemetryPort
        val initIp = DriftSettings.tuning.assist.telemetryBindIp
        telemetryExec.execute { telemetryReceiver.configure(initPort, initIp) }
        startNetWatch()
        checkWifiInfoOnce()

        val practiceMode = intent.getBooleanExtra(EXTRA_PRACTICE_MODE, false)
        if (practiceMode) {
            linkStatus = "PRACTICE"
        } else {
            startXboxWebRtcSession()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackMs < 2000L) {
                    leaveDriftMode()
                } else {
                    lastBackMs = now
                    Toast.makeText(this@DriftActivity, "Swipe back again to exit", Toast.LENGTH_SHORT).show()
                }
            }
        })

        setContent {
            val colorScheme = darkColorScheme(
                primary = Color(0xFF35D099),
                background = Color(0xFF07090D),
                surface = Color(0xFF131820),
                surfaceVariant = Color(0xFF1C232E)
            )
            MaterialTheme(colorScheme = colorScheme) {
                Box(Modifier.fillMaxSize()) {
                    RaceHud(stintHub, onRetryMediaOn = {
                        val nextLevel = (stintHub.activeMediaLevel + 1).coerceIn(1, 2)
                        Thread {
                            peerManager?.restartWithMediaLevel(nextLevel)
                        }.start()
                    })
                    StintControls(
                        hub = stintHub,
                        linkStatus = linkStatus,
                        rttMs = rttMs,
                        telemetryReceiver = telemetryReceiver,
                        logRecording = logRecording,
                        logPath = stintLogPath,
                        onStartLog = { startSessionLog() },
                        onStopLog = { stopSessionLog() },
                        onTelemetryPortChanged = { port, ip ->
                            telemetryExec.execute { telemetryReceiver.configure(port, ip) }
                        },
                        onSelfTest = {
                            val ips = NetInfo.candidates().map { it.ip }
                            Thread { telemetryReceiver.selfTest(ips) }.start()
                        },
                        onLeave = { leaveDriftMode() },
                        rumbleOutput = rumble,
                        modifier = Modifier.align(Alignment.TopCenter)
                    )
                }
            }
        }

        hideSystemBars()
        inputLoop.start()
    }

    private fun startXboxWebRtcSession() {
        val consoleId = intent.getStringExtra(EXTRA_CONSOLE_ID).orEmpty()
        val consoleName = intent.getStringExtra(EXTRA_CONSOLE_NAME) ?: "Xbox"
        val host = intent.getStringExtra(EXTRA_SESSION_HOST).orEmpty()
        val path = intent.getStringExtra(EXTRA_SESSION_PATH).orEmpty()
        val tierName = intent.getStringExtra(EXTRA_ACTIVE_TIER) ?: ResolutionTier.P720.name
        val tier = runCatching { ResolutionTier.valueOf(tierName) }.getOrDefault(ResolutionTier.P720)

        val auth = XboxAuth(this)
        val session = StreamSession(auth).apply {
            if (host.isNotBlank() && path.isNotBlank()) {
                restoreExistingSession(host, path, tier)
            }
        }
        val source = HomeConsoleSource(consoleId, consoleName, session, wakeBeforePlay = false)

        val pm = PeerManager(
            context = this,
            consoleId = consoleId,
            onInputChannelReady = { dc ->
                inputChannel = InputChannel(WebRtcInputTransportSink(dc))
            },
            onStatusChanged = { msg ->
                runOnUiThread { linkStatus = msg }
            },
            onError = { err ->
                Diag.log("PeerManager error: $err")
                runOnUiThread { linkStatus = err }
            },
            onHandshakeCompleted = {
                runOnUiThread { linkStatus = "Xbox Live" }
            },
            onRttUpdated = { rtt ->
                runOnUiThread { rttMs = rtt }
            },
            onInputMessage = { bytes ->
                val report = VibrationReport()
                if (VibrationParser.parse(bytes, bytes.size, report)) rumble.onReport(report)
            },
            onMediaLevelChanged = { level ->
                stintHub.activeMediaLevel = level
            },
            onVideoKbpsUpdated = { kbps ->
                stintHub.videoKbps = kbps
            },
            onInputOpen = {
                startPedalEchoWatch()
            },
            isDrivingProvider = {
                physicalPad.lt > 0.1f || physicalPad.rt > 0.1f || kotlin.math.abs(physicalPad.lx) > 0.15f
            }
        )
        peerManager = pm
        Thread {
            runCatching { pm.start(source, session.keepAlivePulseSeconds) }
                .onFailure {
                    Diag.log("PeerManager start failed: ${it.message}")
                    runOnUiThread { linkStatus = "Start failed: ${it.message}" }
                }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (::osHints.isInitialized) {
            val held = osHints.applyWifiLock()
            stintLog?.event("wifi_lock held=$held")
        }
    }

    private fun checkWifiInfoOnce() {
        Thread {
            runCatching {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val info = wm?.connectionInfo ?: return@Thread
                stintHub.wifiWarning = com.stintpilot.strategy.HudModel.wifiSetupWarning(
                    freqMhz = info.frequency,
                    rssiDbm = info.rssi,
                    linkSpeedMbps = info.linkSpeed
                )
            }
        }.start()
    }

    private fun startPedalEchoWatch() {
        if (stintHub.activeMediaLevel != 0) return
        Thread({
            var firstPressMs = 0L
            while (!isFinishing && !isDestroyed && stintHub.activeMediaLevel == 0) {
                val pressed = stintHub.liveRawLt > 0.25f || stintHub.liveRawRt > 0.25f
                val echoSeen = inputLoop.latencyEstimator.latencyMs >= 0 ||
                    stintHub.liveGameLt > 0.05f || stintHub.liveGameRt > 0.05f
                if (echoSeen) return@Thread
                val now = SystemClock.elapsedRealtime()
                if (pressed && firstPressMs == 0L) {
                    firstPressMs = now
                }
                if (firstPressMs > 0L && now - firstPressMs >= 3_000L) {
                    stintHub.mediaOffNoEchoPrompt = true
                    return@Thread
                }
                try {
                    Thread.sleep(100L)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "pedal-echo-watch").apply { isDaemon = true }.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        window.insetsController?.let { ctrl ->
            ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (physicalPad.onKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (physicalPad.onGenericMotionEvent(ev)) {
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    private fun startNetWatch() {
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wm?.createMulticastLock("StintPilot:Udp")
            lock?.setReferenceCounted(false)
            lock?.acquire()
            multicastLock = lock
        }
        if (netWatchRunning) return
        netWatchRunning = true
        val t = Thread({
            var lastSig = NetInfo.signature()
            while (netWatchRunning) {
                try {
                    Thread.sleep(2000L)
                } catch (_: InterruptedException) {
                    break
                }
                if (!netWatchRunning) break
                val sig = NetInfo.signature()
                if (sig != lastSig) {
                    lastSig = sig
                    telemetryExec.execute { telemetryReceiver.restart() }
                }
            }
        }, "net-watch")
        t.isDaemon = true
        netWatchThread = t
        t.start()
    }

    private fun stopNetWatch() {
        netWatchRunning = false
        netWatchThread?.interrupt()
        netWatchThread = null
        runCatching {
            val lock = multicastLock
            if (lock != null && lock.isHeld) lock.release()
        }
        multicastLock = null
    }

    private fun startSessionLog() {
        stopSessionLog()
        com.stintpilot.util.StintLogSink.open(this, "single_player_guard=" + stintHub.guardText() + "\n")?.let { (log, path) ->
            stintLog = log
            stintLogPath = path
            logRecording = true
            log.start()
            log.event("session start log=$path (manual)")
            inputLoop.stintLog = log
            telemetryReceiver.stintLog = log
        }
    }

    private fun stopSessionLog() {
        inputLoop.stintLog = null
        telemetryReceiver.stintLog = null
        stintLog?.stop()
        stintLog = null
        logRecording = false
    }

    private fun leaveDriftMode() {
        stopNetWatch()
        inputLoop.stop()
        stopSessionLog()
        telemetryExec.shutdownNow()
        telemetryReceiver.stop()
        rumble.stop()
        peerManager?.releaseFactory()
        peerManager = null
        osHints.release()
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopNetWatch()
        inputLoop.stop()
        stopSessionLog()
        telemetryExec.shutdownNow()
        telemetryReceiver.stop()
        rumble.stop()
        peerManager?.releaseFactory()
        peerManager = null
        osHints.release()
    }
}
