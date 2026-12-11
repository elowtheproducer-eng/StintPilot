package com.stintpilot.assist

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Measures end-to-end telemetry latency and queue growth (Sections 7A, 8C).
 *
 * Pure Kotlin, zero Android imports, fixed-size arrays only (zero allocation on tick/packet).
 *
 * Two independent signals:
 * 1. Pedal echo history correlation: records sent LT/RT and echoed brake/accel into fixed 20 ms
 *    resolution rings (`[0..8000 ms]` candidate lag search), updating only when pedals moved,
 *    preserving the higher lag on ambiguous repeating patterns, and advancing the lag search
 *    incrementally (at most [MAX_LAGS_PER_CALL] candidate lags per [updateDataAge] tick, new
 *    sweeps rate-limited to [SWEEP_INTERVAL_NS]) so the input thread stays bounded.
 * 2. Clock drift / queue growth: tracks `(arrivalMs - gameMs)` against its minimum, resetting on
 *    packet breaks (>5 s), `raceOn == 0`, or stalled `gameTimeMs` (>250 ms), and absorbing slow
 *    clock drift (< 0.5 ms/s) without hiding real queue growth. Rewinds (game time jumping back
 *    > 1 s) are detected before the 5 s gap rule and re-anchored on the first post-rewind echo.
 */
class LatencyEstimator {
    companion object {
        const val BIN_MS = 20L
        const val BIN_NS = BIN_MS * 1_000_000L
        const val MAX_LAG_BINS = 400 // 8000 ms
        const val MAX_LAGS_PER_CALL = 40
        const val SWEEP_INTERVAL_NS = 100_000_000L // 100 ms between sweep starts
        const val SENT_BINS = 600 // 12 s history at 20 ms/bin
        const val ECHO_BINS = 200 // 4 s history at 20 ms/bin
        const val WINDOW_BINS = 35 // 700 ms correlation window

        const val PACKET_BREAK_NS = 5_000_000_000L // 5 s gap resets baseline
        const val GAME_PAUSE_HOLD_NS = 250_000_000L // 250 ms stalled gameTimeMs = paused/menu
        const val DRIFT_GROWTH_CAP_MS = 80L
        const val DRIFT_DIVISOR = 8L // max 125 ms/s upward baseline drift (covers ~52-60 fps sim-clock pacing)
        const val STEADY_ARRIVAL_MAX_NS = 120_000_000L
        const val STEADY_GAP_STEP_MAX_MS = 40L
        const val LATE_HIGH_MS = 150
        const val LATE_LOW_MS = 100
        const val RECOVERY_HOLD_NS = 2_000_000_000L // 2 s under LATE_LOW_MS to unpause
    }

    // 20 ms resolution sent history
    private val sentBinId = LongArray(SENT_BINS) { -1L }
    private val sentMinLt = FloatArray(SENT_BINS)
    private val sentMaxLt = FloatArray(SENT_BINS)
    private val sentMinRt = FloatArray(SENT_BINS)
    private val sentMaxRt = FloatArray(SENT_BINS)
    private var hasLastSentBin = false
    private var lastSentBin = 0L
    private var prevSentLt = 0f
    private var prevSentRt = 0f
    private var sentValidFromBin = Long.MIN_VALUE

    // 20 ms resolution echo history
    private val echoBinId = LongArray(ECHO_BINS) { -1L }
    private val echoMinLt = FloatArray(ECHO_BINS)
    private val echoMaxLt = FloatArray(ECHO_BINS)
    private val echoMinRt = FloatArray(ECHO_BINS)
    private val echoMaxRt = FloatArray(ECHO_BINS)
    private var hasLastEchoBin = false
    private var lastEchoBin = 0L
    private var prevEchoLt = 0f
    private var prevEchoRt = 0f
    private var lastEchoMoveBin = Long.MIN_VALUE

    // Incremental lag sweep state (zero allocation)
    private val meanErrBuf = FloatArray(MAX_LAG_BINS + 1)
    private var searchPending = false
    private var sweepActive = false
    private var lastSweepStartNs = 0L
    private var sweepEchoBin = 0L
    private var sweepELen = 0
    private var sweepNextK = 0
    private var sweepBestErr = Float.MAX_VALUE
    private var sweepBestK = -1
    private var lastLagBins = -1
    private var matchCount = 0

    // Game clock vs arrival clock
    private var hasMinClockGap = false
    private var minClockGapMs = 0L
    private var lastGameTimeMs = 0
    private var lastArrivalNs = 0L
    private var lastGameTimeAdvanceNs = 0L
    private var lastDriftAdjustNs = 0L
    private var driftAccumNs = 0L
    private var steadyStartNs = 0L
    private var steadyStartGapMs = 0L
    private var prevGapMs = 0L
    private var hasPrevGap = false
    private var prevClockArrivalNs = 0L
    private var clockTrusted = true

    // Hysteresis state for dataAgeOk
    private var paused = false
    private var recoveryStartNs = 0L

    @JvmField var latencyMs: Int = -1
    @JvmField var queueGrowthMs: Int = 0
    @JvmField var confident: Boolean = false
    @JvmField var dataAgeOk: Boolean = true
    @JvmField var lastSearchOps: Int = 0

    fun reset() {
        sentBinId.fill(-1L)
        hasLastSentBin = false
        lastSentBin = 0L
        prevSentLt = 0f
        prevSentRt = 0f
        sentValidFromBin = Long.MIN_VALUE

        clearEchoHistory()
        lastLagBins = -1
        matchCount = 0

        resetClockGap()
        clockTrusted = true
        lastArrivalNs = 0L

        paused = false
        recoveryStartNs = 0L
        latencyMs = -1
        confident = false
        dataAgeOk = true
        lastSearchOps = 0
    }

    private fun clearEchoHistory() {
        echoBinId.fill(-1L)
        hasLastEchoBin = false
        lastEchoBin = 0L
        prevEchoLt = 0f
        prevEchoRt = 0f
        lastEchoMoveBin = Long.MIN_VALUE
        searchPending = false
        sweepActive = false
        lastSweepStartNs = 0L
        sweepEchoBin = 0L
        sweepELen = 0
        sweepNextK = 0
        sweepBestErr = Float.MAX_VALUE
        sweepBestK = -1
    }

    private fun resetClockGap() {
        hasMinClockGap = false
        minClockGapMs = 0L
        queueGrowthMs = 0
        lastGameTimeMs = 0
        lastGameTimeAdvanceNs = 0L
        lastDriftAdjustNs = 0L
        driftAccumNs = 0L
        steadyStartNs = 0L
        steadyStartGapMs = 0L
        prevGapMs = 0L
        hasPrevGap = false
        prevClockArrivalNs = 0L
    }

    private fun sentSlot(bin: Long): Int {
        val m = (bin % SENT_BINS).toInt()
        return if (m < 0) m + SENT_BINS else m
    }

    private fun echoSlot(bin: Long): Int {
        val m = (bin % ECHO_BINS).toInt()
        return if (m < 0) m + ECHO_BINS else m
    }

    /** Records one sent pedal state on the input thread. Zero allocation. */
    fun recordSent(monoNs: Long, outLt: Float, outRt: Float) {
        val b = monoNs / BIN_NS
        if (!hasLastSentBin) {
            for (k in (b - 10) until b) {
                val s = sentSlot(k)
                sentBinId[s] = k
                sentMinLt[s] = 0f; sentMaxLt[s] = 0f
                sentMinRt[s] = 0f; sentMaxRt[s] = 0f
            }
            hasLastSentBin = true
            lastSentBin = b
        } else if (b > lastSentBin) {
            val gap = min(b - lastSentBin - 1L, SENT_BINS.toLong()).toInt()
            val start = b - gap
            for (k in start until b) {
                val s = sentSlot(k)
                sentBinId[s] = k
                sentMinLt[s] = prevSentLt; sentMaxLt[s] = prevSentLt
                sentMinRt[s] = prevSentRt; sentMaxRt[s] = prevSentRt
            }
            lastSentBin = b
        }

        val s = sentSlot(b)
        if (sentBinId[s] != b) {
            sentBinId[s] = b
            sentMinLt[s] = outLt; sentMaxLt[s] = outLt
            sentMinRt[s] = outRt; sentMaxRt[s] = outRt
        } else {
            if (outLt < sentMinLt[s]) sentMinLt[s] = outLt
            if (outLt > sentMaxLt[s]) sentMaxLt[s] = outLt
            if (outRt < sentMinRt[s]) sentMinRt[s] = outRt
            if (outRt > sentMaxRt[s]) sentMaxRt[s] = outRt
        }
        prevSentLt = outLt
        prevSentRt = outRt
    }

    /** Updates echo history & clock growth from a newly arrived telemetry packet. Zero allocation. */
    fun onPacket(
        arrivalNs: Long,
        gameTimeMs: Int,
        gameBrakeNorm: Float,
        gameAccelNorm: Float,
        raceOn: Int = 1
    ) {
        val b = arrivalNs / BIN_NS
        val isRewind = raceOn != 0 && gameTimeMs > 0 && lastGameTimeMs > 0 && gameTimeMs < lastGameTimeMs - 1000
        if (isRewind) {
            // Rewind handled before the 5 s gap rule: keep latencyMs and paused state,
            // clear echo history & lastLagBins, and mark clock untrusted until next echo.
            clearEchoHistory()
            lastLagBins = -1
            sentValidFromBin = b
            clockTrusted = false
            hasMinClockGap = false
            driftAccumNs = 0L
            steadyStartNs = 0L
            hasPrevGap = false
            prevClockArrivalNs = 0L
            lastGameTimeAdvanceNs = arrivalNs
            lastDriftAdjustNs = arrivalNs
            lastGameTimeMs = gameTimeMs
            prevEchoLt = gameBrakeNorm
            prevEchoRt = gameAccelNorm
        } else {
            val staleGap = lastArrivalNs != 0L && arrivalNs - lastArrivalNs > PACKET_BREAK_NS
            if (raceOn == 0 || staleGap) {
                clearEchoHistory()
                resetClockGap()
                clockTrusted = true
                sentValidFromBin = b
                prevEchoLt = gameBrakeNorm
                prevEchoRt = gameAccelNorm
            }
        }
        lastArrivalNs = arrivalNs

        if (raceOn == 0) {
            updateDataAge(arrivalNs)
            return
        }

        var moved = hasLastEchoBin && (abs(gameBrakeNorm - prevEchoLt) > 0.05f || abs(gameAccelNorm - prevEchoRt) > 0.05f)
        if (!hasLastEchoBin) {
            for (k in (b - 10) until b) {
                val s = echoSlot(k)
                echoBinId[s] = k
                echoMinLt[s] = 0f; echoMaxLt[s] = 0f
                echoMinRt[s] = 0f; echoMaxRt[s] = 0f
            }
            hasLastEchoBin = true
            lastEchoBin = b
            if (abs(gameBrakeNorm) > 0.05f || abs(gameAccelNorm) > 0.05f) moved = true
        } else if (b > lastEchoBin) {
            val gap = min(b - lastEchoBin - 1L, ECHO_BINS.toLong()).toInt()
            val start = b - gap
            for (k in start until b) {
                val s = echoSlot(k)
                echoBinId[s] = k
                echoMinLt[s] = prevEchoLt; echoMaxLt[s] = prevEchoLt
                echoMinRt[s] = prevEchoRt; echoMaxRt[s] = prevEchoRt
            }
            lastEchoBin = b
        }

        val es = echoSlot(b)
        if (echoBinId[es] != b) {
            echoBinId[es] = b
            echoMinLt[es] = gameBrakeNorm; echoMaxLt[es] = gameBrakeNorm
            echoMinRt[es] = gameAccelNorm; echoMaxRt[es] = gameAccelNorm
        } else {
            if (gameBrakeNorm < echoMinLt[es]) echoMinLt[es] = gameBrakeNorm
            if (gameBrakeNorm > echoMaxLt[es]) echoMaxLt[es] = gameBrakeNorm
            if (gameAccelNorm < echoMinRt[es]) echoMinRt[es] = gameAccelNorm
            if (gameAccelNorm > echoMaxRt[es]) echoMaxRt[es] = gameAccelNorm
        }
        prevEchoLt = gameBrakeNorm
        prevEchoRt = gameAccelNorm

        if (moved) lastEchoMoveBin = b
        if (moved || b - lastEchoMoveBin <= 2L) {
            searchPending = true
        }

        // Clock gap tracking (only when gameTimeMs is positive and clock is trusted)
        if (!isRewind && gameTimeMs > 0) {
            if (!clockTrusted) {
                if (gameTimeMs > lastGameTimeMs) {
                    lastGameTimeAdvanceNs = arrivalNs
                    lastGameTimeMs = gameTimeMs
                }
            } else if (hasMinClockGap && gameTimeMs <= lastGameTimeMs) {
                if (lastGameTimeAdvanceNs != 0L && arrivalNs - lastGameTimeAdvanceNs > GAME_PAUSE_HOLD_NS) {
                    hasMinClockGap = false
                    queueGrowthMs = 0
                    driftAccumNs = 0L
                }
                lastGameTimeMs = gameTimeMs
            } else {
                lastGameTimeAdvanceNs = arrivalNs
                val arrivalMs = arrivalNs / 1_000_000L
                val gapMs = arrivalMs - gameTimeMs.toLong()
                if (!hasMinClockGap || gapMs < minClockGapMs) {
                    minClockGapMs = gapMs
                    hasMinClockGap = true
                    lastDriftAdjustNs = arrivalNs
                    driftAccumNs = 0L
                    steadyStartNs = 0L
                    queueGrowthMs = 0
                } else {
                    val rawGrowth = (gapMs - minClockGapMs).coerceAtLeast(0L)
                    if (rawGrowth < DRIFT_GROWTH_CAP_MS && lastDriftAdjustNs != 0L) {
                        val dtNs = (arrivalNs - lastDriftAdjustNs).coerceAtLeast(0L)
                        driftAccumNs += dtNs / DRIFT_DIVISOR
                        while (driftAccumNs >= 1_000_000L && minClockGapMs < gapMs) {
                            minClockGapMs++
                            driftAccumNs -= 1_000_000L
                        }
                        steadyStartNs = 0L
                    } else {
                        driftAccumNs = 0L
                        val steadyPacket = prevClockArrivalNs != 0L &&
                            (arrivalNs - prevClockArrivalNs) <= STEADY_ARRIVAL_MAX_NS &&
                            hasPrevGap &&
                            abs(gapMs - prevGapMs) <= STEADY_GAP_STEP_MAX_MS
                        if (steadyPacket) {
                            if (steadyStartNs == 0L) {
                                steadyStartNs = arrivalNs
                                steadyStartGapMs = gapMs
                            } else if (arrivalNs - steadyStartNs >= RECOVERY_HOLD_NS) {
                                val steadyElapsedMs = ((arrivalNs - steadyStartNs) / 1_000_000L).coerceAtLeast(1L)
                                val steadyDriftMs = gapMs - steadyStartGapMs
                                if (steadyDriftMs <= (steadyElapsedMs / DRIFT_DIVISOR) + STEADY_GAP_STEP_MAX_MS &&
                                    (latencyMs < 0 || latencyMs < LATE_LOW_MS)
                                ) {
                                    minClockGapMs = gapMs
                                    steadyStartNs = 0L
                                }
                            }
                        } else {
                            steadyStartNs = 0L
                        }
                    }
                    lastDriftAdjustNs = arrivalNs
                    queueGrowthMs = (gapMs - minClockGapMs).coerceAtLeast(0L).toInt()
                }
                prevGapMs = gapMs
                hasPrevGap = true
                prevClockArrivalNs = arrivalNs
                lastGameTimeMs = gameTimeMs
            }
        }

        updateDataAge(arrivalNs)
    }

    /**
     * Advances the incremental lag correlation sweep by at most [maxLags] candidate lags per call.
     * Zero allocation.
     */
    fun advanceSearch(nowNs: Long, maxLags: Int = MAX_LAGS_PER_CALL) {
        lastSearchOps = 0
        if (maxLags <= 0) return

        if (!sweepActive) {
            if (!searchPending || !hasLastEchoBin) return
            if (lastSweepStartNs != 0L && nowNs - lastSweepStartNs < SWEEP_INTERVAL_NS) return
            searchPending = false

            val echoBin = lastEchoBin
            var eLen = 0
            var eMinL = 1f; var eMaxL = 0f
            var eMinR = 1f; var eMaxR = 0f
            for (j in 0 until WINDOW_BINS) {
                val eb = echoBin - j
                val es = echoSlot(eb)
                if (echoBinId[es] != eb) break
                eMinL = min(eMinL, echoMinLt[es])
                eMaxL = max(eMaxL, echoMaxLt[es])
                eMinR = min(eMinR, echoMinRt[es])
                eMaxR = max(eMaxR, echoMaxRt[es])
                eLen++
            }
            if (eLen < 6 || (eMaxL - eMinL < 0.25f && eMaxR - eMinR < 0.25f)) return

            sweepActive = true
            lastSweepStartNs = nowNs
            sweepEchoBin = echoBin
            sweepELen = eLen
            sweepNextK = 0
            sweepBestErr = Float.MAX_VALUE
            sweepBestK = -1
        }

        val endK = min(MAX_LAG_BINS, sweepNextK + maxLags - 1)
        val eLen = sweepELen
        val echoBin = sweepEchoBin
        val minReq = min(eLen, 6)
        var ops = 0
        for (k in sweepNextK..endK) {
            var err = 0f
            var ov = 0
            var sMinL = 1f; var sMaxL = 0f
            var sMinR = 1f; var sMaxR = 0f
            for (j in 0 until eLen) {
                ops++
                val eb = echoBin - j
                val sb = eb - k
                val es = echoSlot(eb)
                val sMinLv: Float; val sMaxLv: Float
                val sMinRv: Float; val sMaxRv: Float
                if (sb < sentValidFromBin) {
                    sMinLv = 0f; sMaxLv = 0f; sMinRv = 0f; sMaxRv = 0f
                } else {
                    val ss = sentSlot(sb)
                    if (sentBinId[ss] != sb) {
                        sMinLv = 0f; sMaxLv = 0f; sMinRv = 0f; sMaxRv = 0f
                    } else {
                        sMinLv = sentMinLt[ss]; sMaxLv = sentMaxLt[ss]
                        sMinRv = sentMinRt[ss]; sMaxRv = sentMaxRt[ss]
                        ov++
                    }
                }
                err += abs(echoMinLt[es] - sMinLv) + abs(echoMaxLt[es] - sMaxLv)
                err += abs(echoMinRt[es] - sMinRv) + abs(echoMaxRt[es] - sMaxRv)
                sMinL = min(sMinL, sMinLv); sMaxL = max(sMaxL, sMaxLv)
                sMinR = min(sMinR, sMinRv); sMaxR = max(sMaxR, sMaxRv)
            }
            if (ov >= minReq && (sMaxL - sMinL >= 0.25f || sMaxR - sMinR >= 0.25f)) {
                val me = err / (eLen * 4f)
                meanErrBuf[k] = me
                if (me < sweepBestErr) {
                    sweepBestErr = me
                    sweepBestK = k
                }
            } else {
                meanErrBuf[k] = Float.MAX_VALUE
            }
        }
        lastSearchOps = ops
        sweepNextK = endK + 1

        if (sweepNextK > MAX_LAG_BINS) {
            sweepActive = false
            finishSweep()
        }
    }

    private fun finishSweep() {
        val bestK = sweepBestK
        val bestErr = sweepBestErr
        if (bestK < 0 || bestErr > 0.25f) return

        val tieTol = bestErr + 0.005f
        var chosen = bestK
        if (lastLagBins >= 0 && meanErrBuf[lastLagBins] <= tieTol) {
            chosen = lastLagBins
        } else {
            var lowTied = -1
            var highTied = -1
            for (k in 0..MAX_LAG_BINS) {
                if (meanErrBuf[k] <= tieTol) {
                    if (lowTied < 0) lowTied = k
                    highTied = k
                }
            }
            if (highTied - lowTied > 10) {
                if (lastLagBins >= 0) {
                    var bestDist = Int.MAX_VALUE
                    for (k in lowTied..highTied) {
                        if (meanErrBuf[k] <= tieTol) {
                            val d = abs(k - lastLagBins)
                            if (d < bestDist) {
                                bestDist = d
                                chosen = k
                            }
                        }
                    }
                } else {
                    chosen = highTied
                }
            }
        }

        lastLagBins = chosen
        val lagMs = (chosen * BIN_MS).toInt()
        latencyMs = lagMs
        matchCount++
        confident = matchCount >= 2

        if (!clockTrusted && lastGameTimeMs > 0 && lastArrivalNs > 0L) {
            val currentGap = (lastArrivalNs / 1_000_000L) - lastGameTimeMs.toLong()
            minClockGapMs = currentGap - lagMs.toLong()
            hasMinClockGap = true
            queueGrowthMs = lagMs
            lastDriftAdjustNs = lastArrivalNs
            driftAccumNs = 0L
            clockTrusted = true
        }
    }

    /** Advances incremental lag search and hysteresis state using [nowNs]. */
    fun updateDataAge(nowNs: Long): Boolean {
        if (lastArrivalNs != 0L && nowNs - lastArrivalNs > PACKET_BREAK_NS) {
            clearEchoHistory()
        }
        advanceSearch(nowNs)
        val lateNow = (latencyMs >= 0 && latencyMs > LATE_HIGH_MS) ||
            (clockTrusted && queueGrowthMs > LATE_HIGH_MS)
        val underLow = clockTrusted &&
            (latencyMs < 0 || latencyMs < LATE_LOW_MS) &&
            queueGrowthMs < LATE_LOW_MS

        if (!paused) {
            if (lateNow) {
                paused = true
                recoveryStartNs = 0L
            }
        } else {
            if (underLow) {
                if (recoveryStartNs == 0L) {
                    recoveryStartNs = nowNs
                } else if (nowNs - recoveryStartNs >= RECOVERY_HOLD_NS) {
                    paused = false
                    recoveryStartNs = 0L
                }
            } else {
                recoveryStartNs = 0L
            }
        }
        dataAgeOk = !paused
        return dataAgeOk
    }
}
