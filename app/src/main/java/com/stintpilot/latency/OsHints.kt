package com.stintpilot.latency

import android.app.Activity
import android.app.GameManager
import android.app.GameState
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import com.stintpilot.settings.DriftSettings
import com.stintpilot.util.Diag

/**
 * Platform low-latency hints: GameManager uninterruptible mode, minimal post-processing,
 * touch boost suppression, and WIFI_MODE_FULL_LOW_LATENCY lock.
 */
class OsHints(private val activity: Activity) {

    private var wifiLock: WifiManager.WifiLock? = null

    fun applyAll(): Boolean {
        val useHints = DriftSettings.osHintsEnabled
        if (useHints && Build.VERSION.SDK_INT >= 33) {
            runCatching {
                val gm = activity.getSystemService(GameManager::class.java)
                gm?.setGameState(GameState(false, GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE))
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                activity.window.setPreferMinimalPostProcessing(useHints)
            }
        }
        if (useHints && Build.VERSION.SDK_INT >= 34) {
            runCatching {
                val m = activity.window.javaClass.getMethod("setFrameRateBoostOnTouchEnabled", Boolean::class.javaPrimitiveType)
                m.invoke(activity.window, false)
            }
        }
        return applyWifiLock()
    }

    /** Ensures Wi-Fi low-latency lock is held when enabled and on Wi-Fi; returns current `isHeld` state. */
    fun applyWifiLock(): Boolean {
        val cm = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = cm?.getNetworkCapabilities(net)
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

        if (DriftSettings.wifiLowLatencyLock && onWifi) {
            if (wifiLock == null) {
                val wm = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm?.createWifiLock(mode, "StintPilot:LowLatency")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                runCatching { wifiLock?.acquire() }
                Diag.log("WifiLock acquired (FULL_LOW_LATENCY)")
            }
        } else {
            releaseWifiLock()
        }
        val held = wifiLock?.isHeld == true
        Diag.log("wifi_lock held=$held")
        return held
    }

    fun isWifiLockHeld(): Boolean = wifiLock?.isHeld == true

    fun releaseWifiLock() {
        if (wifiLock?.isHeld == true) {
            runCatching { wifiLock?.release() }
        }
    }

    fun release() {
        releaseWifiLock()
    }
}
