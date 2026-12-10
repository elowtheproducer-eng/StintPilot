package com.stintpilot

import android.app.Application
import com.stintpilot.latency.NativeCore
import com.stintpilot.settings.DriftSettings

class StintPilotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DriftSettings.init(this)
        NativeCore.initCore()
    }
}
