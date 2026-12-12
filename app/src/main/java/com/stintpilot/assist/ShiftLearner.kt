package com.stintpilot.assist

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Learns per-car gear ratios (rpm/speed) and power curves binned by RPM per (fuelMix, ersDeploying)
 * from clean full-throttle telemetry (Section 11A, 11B, 11G).
 *
 * Pure Kotlin, zero Android imports, zero heap allocation on `drift-input` hot path.
 */
class ShiftLearner {
    companion object {
        const val MAX_GEARS = 8
        const val RPM_BIN_WIDTH = 250
        const val MAX_RPM_BINS = 80 // 0 .. 20,000 RPM
        const val MIN_RATIO_SAMPLES = 15
        const val MIN_POWER_BIN_SAMPLES = 3
        private const val DELAY_RING_SIZE = 16
    }

    class PowerCurve {
        val sumPowerW = FloatArray(MAX_RPM_BINS)
        val count = IntArray(MAX_RPM_BINS)
        var totalSamples: Int = 0

        fun addSample(rpm: Float, powerW: Float) {
            if (rpm <= 500f || powerW <= 100f) return
            val bin = (rpm.toInt() / RPM_BIN_WIDTH).coerceIn(0, MAX_RPM_BINS - 1)
            sumPowerW[bin] += powerW
            count[bin]++
            totalSamples++
        }

        fun powerAt(rpm: Float): Float {
            if (rpm <= 0f) return Float.NaN
            val exactBin = rpm / RPM_BIN_WIDTH.toFloat()
            val b0 = exactBin.toInt().coerceIn(0, MAX_RPM_BINS - 1)
            val b1 = (b0 + 1).coerceIn(0, MAX_RPM_BINS - 1)
            val frac = (exactBin - b0).coerceIn(0f, 1f)
            val p0 = meanBin(b0)
            val p1 = meanBin(b1)
            return when {
                p0.isFinite() && p1.isFinite() -> p0 + frac * (p1 - p0)
                p0.isFinite() -> p0
                p1.isFinite() -> p1
                else -> Float.NaN
            }
        }

        private fun meanBin(bin: Int): Float {
            val c = count[bin]
            return if (c >= MIN_POWER_BIN_SAMPLES) sumPowerW[bin] / c else Float.NaN
        }

        fun bandMean(minRpm: Int, maxRpm: Int): Float {
            val bStart = (minRpm / RPM_BIN_WIDTH).coerceIn(0, MAX_RPM_BINS - 1)
            val bEnd = (maxRpm / RPM_BIN_WIDTH).coerceIn(bStart, MAX_RPM_BINS - 1)
            var s = 0f
            var n = 0
            for (b in bStart..bEnd) {
                if (count[b] >= 1) {
                    s += sumPowerW[b]
                    n += count[b]
                }
            }
            return if (n >= MIN_POWER_BIN_SAMPLES) s / n else Float.NaN
        }
    }

    class CarShiftData(val carId: String) {
        val ratioRpmPerMps = FloatArray(MAX_GEARS + 1)
        val ratioSamples = IntArray(MAX_GEARS + 1)
        var maxObservedGear: Int = 0
        var observedMaxRpm: Int = 0
        var forzaAutoFallbackRpm: Int = 0

        // Keyed by "(fuelMix * 2 + ersDeploying)" -> PowerCurve (max 8 slots, preallocated)
        val curves = Array(8) { PowerCurve() }

        // Running median of press-to-gear-change delay (ms)
        val delayRingMs = IntArray(DELAY_RING_SIZE)
        var delayCount = 0
        var delayHead = 0
        private val delayScratch = IntArray(DELAY_RING_SIZE)

        fun recordDelayMs(ms: Int) {
            if (ms !in 15..500) return
            delayRingMs[delayHead] = ms
            delayHead = (delayHead + 1) % DELAY_RING_SIZE
            if (delayCount < DELAY_RING_SIZE) delayCount++
        }

        fun medianDelayMs(defaultMs: Int = 65): Int {
            if (delayCount == 0) return defaultMs
            for (i in 0 until delayCount) delayScratch[i] = delayRingMs[i]
            // Insertion sort on <= 16 ints (zero-alloc)
            for (i in 1 until delayCount) {
                val key = delayScratch[i]
                var j = i - 1
                while (j >= 0 && delayScratch[j] > key) {
                    delayScratch[j + 1] = delayScratch[j]
                    j--
                }
                delayScratch[j + 1] = key
            }
            return delayScratch[delayCount / 2]
        }

        fun curveFor(fuelMix: Int, ersDeploying: Boolean): PowerCurve {
            val idx = ((fuelMix.coerceIn(0, 3) shl 1) or (if (ersDeploying) 1 else 0)) and 7
            return curves[idx]
        }

        fun hasRatio(gear: Int): Boolean =
            gear in 1..MAX_GEARS && ratioSamples[gear] >= MIN_RATIO_SAMPLES && ratioRpmPerMps[gear] > 1f
    }

    private val cars = HashMap<String, CarShiftData>(8)

    fun carData(carId: String): CarShiftData =
        cars.getOrPut(carId) { CarShiftData(carId) }

    fun onTelemetrySample(
        carId: String,
        gear: Int,
        rpm: Float,
        maxRpm: Float,
        speedMps: Float,
        throttle: Float,
        brake: Float,
        clutchNorm: Float,
        powerW: Float,
        fuelMix: Int,
        ersDeploying: Boolean,
        wheelspinTrimActive: Boolean,
        lockTrimActive: Boolean
    ) {
        val c = carData(carId)
        if (maxRpm > 3000f) {
            c.observedMaxRpm = max(c.observedMaxRpm, maxRpm.toInt())
            if (c.forzaAutoFallbackRpm == 0) {
                c.forzaAutoFallbackRpm = (maxRpm * 0.93f).toInt()
            }
        }
        if (gear in 1..MAX_GEARS) {
            c.maxObservedGear = max(c.maxObservedGear, gear)
        }
        if (gear in 1..MAX_GEARS && speedMps > 6f && rpm > 1200f && clutchNorm < 0.08f) {
            val ratio = rpm / speedMps
            if (ratio in 20f..2500f) {
                val n = c.ratioSamples[gear] + 1
                c.ratioSamples[gear] = n
                val alpha = 1f / min(n, 40).toFloat()
                c.ratioRpmPerMps[gear] = if (n == 1) ratio else c.ratioRpmPerMps[gear] + alpha * (ratio - c.ratioRpmPerMps[gear])
            }
        }
        if (gear in 1..MAX_GEARS && throttle >= 0.96f && brake < 0.05f &&
            !wheelspinTrimActive && !lockTrimActive && speedMps > 8f && powerW > 500f
        ) {
            c.curveFor(fuelMix, ersDeploying).addSample(rpm, powerW)
        }
    }

    /**
     * Computes crossover upshift RPM for [gear] -> [gear + 1] where post-shift power >= current power.
     * Returns -1 if gear ratios or power curve are not yet learned.
     */
    fun crossoverRpm(
        carId: String,
        gear: Int,
        fuelMix: Int,
        ersDeploying: Boolean,
        maxRpm: Float
    ): Int {
        val c = cars[carId] ?: return -1
        if (gear !in 1 until MAX_GEARS) return -1
        if (!c.hasRatio(gear) || !c.hasRatio(gear + 1)) return -1
        val stepRatio = c.ratioRpmPerMps[gear + 1] / c.ratioRpmPerMps[gear]
        if (stepRatio !in 0.45f..0.95f) return -1

        val curve = c.curveFor(fuelMix, ersDeploying)
        if (curve.totalSamples < 20) return -1

        val limit = if (maxRpm > 3000f) maxRpm.toInt() else if (c.observedMaxRpm > 3000) c.observedMaxRpm else 13500
        val startRpm = (limit * 0.65f).toInt()
        var bestRpm = -1
        var rpm = startRpm
        while (rpm <= limit) {
            val pCurr = curve.powerAt(rpm.toFloat())
            val pNext = curve.powerAt(rpm * stepRatio)
            if (pCurr.isFinite() && pNext.isFinite() && pNext >= pCurr) {
                bestRpm = rpm
                break
            }
            rpm += 100
        }
        return bestRpm
    }

    fun fallbackRpmForGear(carId: String, gear: Int, isF1: Boolean, tunableFallback: Int): Int {
        if (isF1) return tunableFallback
        val c = cars[carId]
        return if (c != null && c.forzaAutoFallbackRpm > 3000) c.forzaAutoFallbackRpm else tunableFallback
    }

    fun toJson(): JSONObject = JSONObject().apply {
        for ((id, c) in cars) {
            put(id, JSONObject().apply {
                put("observedMaxRpm", c.observedMaxRpm)
                put("forzaAutoFallbackRpm", c.forzaAutoFallbackRpm)
                put("maxObservedGear", c.maxObservedGear)
                put("ratioRpmPerMps", JSONArray().apply {
                    for (g in 0..MAX_GEARS) put(c.ratioRpmPerMps[g].toDouble())
                })
                put("ratioSamples", JSONArray().apply {
                    for (g in 0..MAX_GEARS) put(c.ratioSamples[g])
                })
            })
        }
    }

    fun loadFromJson(root: JSONObject?) {
        if (root == null) return
        val keys = root.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val o = root.optJSONObject(id) ?: continue
            val c = carData(id)
            c.observedMaxRpm = o.optInt("observedMaxRpm", 0)
            c.forzaAutoFallbackRpm = o.optInt("forzaAutoFallbackRpm", 0)
            c.maxObservedGear = o.optInt("maxObservedGear", 0)
            o.optJSONArray("ratioRpmPerMps")?.let { arr ->
                for (g in 0..min(MAX_GEARS, arr.length() - 1)) {
                    c.ratioRpmPerMps[g] = arr.optDouble(g, 0.0).toFloat()
                }
            }
            o.optJSONArray("ratioSamples")?.let { arr ->
                for (g in 0..min(MAX_GEARS, arr.length() - 1)) {
                    c.ratioSamples[g] = arr.optInt(g, 0)
                }
            }
        }
    }
}
