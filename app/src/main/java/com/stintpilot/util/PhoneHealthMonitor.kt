package com.stintpilot.util

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.stintpilot.strategy.TunableSnapshot

/**
 * Monitors phone battery level and battery/device temperature (Section 2.5 rule 9)
 * for HUD warnings and soak-run logging.
 */
data class PhoneHealthSample(
    val batteryPct: Int,
    val tempC: Float,
    val isCharging: Boolean,
    val warning: String?
)

object PhoneHealthMonitor {
    fun sample(context: Context, tunables: TunableSnapshot?): PhoneHealthSample {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        if (intent == null) {
            return PhoneHealthSample(-1, Float.NaN, false, null)
        }
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else -1
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val tempC = if (tempTenths != Int.MIN_VALUE) tempTenths / 10f else Float.NaN
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val warnPct = tunables?.getInt("phone.battery_warn_pct", 20) ?: 20
        val warnTemp = tunables?.getFloat("phone.temp_warn_c", 42.0f) ?: 42.0f

        val warnings = ArrayList<String>(2)
        if (pct in 0..warnPct && !charging) {
            warnings += "Battery low ($pct%)"
        }
        if (tempC.isFinite() && tempC >= warnTemp) {
            warnings += "Phone warm (%.1f°C)".format(tempC)
        }
        return PhoneHealthSample(
            batteryPct = pct,
            tempC = tempC,
            isCharging = charging,
            warning = if (warnings.isEmpty()) null else warnings.joinToString(" • ")
        )
    }
}
