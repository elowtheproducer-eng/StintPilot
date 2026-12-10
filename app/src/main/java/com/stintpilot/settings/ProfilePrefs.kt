package com.stintpilot.settings

import android.content.Context
import android.content.SharedPreferences
import com.stintpilot.strategy.GameProfileStore
import java.util.concurrent.Executors

/**
 * Android SharedPreferences persistence for per-game profile overrides and learned mode multipliers
 * (Section 4). The underlying [GameProfileStore] is pure Kotlin and unit tested on the JVM.
 */
object ProfilePrefs {
    private const val PREF_NAME = "stintpilot_profiles"
    private const val KEY_JSON = "store_json"

    private var prefs: SharedPreferences? = null
    val lock = Any()
    val store = GameProfileStore()

    private val saveExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "stint-profile-io").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs == null) {
                prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            }
            val raw = prefs?.getString(KEY_JSON, "").orEmpty()
            if (raw.isNotEmpty()) {
                store.loadFromJsonString(raw)
            }
        }
    }

    fun save() {
        synchronized(lock) {
            prefs?.edit()?.putString(KEY_JSON, store.toJsonString())?.apply()
        }
    }

    /** Offloads lock acquisition, JSON serialization, and SharedPreferences write off the input thread. */
    fun saveAsync() {
        saveExec.execute { save() }
    }
}
