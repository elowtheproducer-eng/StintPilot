package com.stintpilot.strategy

import java.util.EnumMap

/**
 * Thread hand-off between the input thread (writes) and the UI / logger (reads). Holds only immutable
 * values behind @Volatile fields, so a reader never sees a half-updated forecast.
 */
class StintHub {
    companion object { const val PUBLISH_INTERVAL_NS = 100_000_000L } // 10 Hz

    @Volatile var forecast: StintForecast = StintForecast.EMPTY
        private set

    /** Selected strategy mode and level. Written by UI / controller shortcuts, read by input loop. */
    @Volatile var mode: StrategyMode = StrategyMode.PUSH
    @Volatile var modeLevel: ModeLevel = ModeLevel.BASE
    @Volatile var modeChangeSource: String = "driver"

    private val lastLevelByMode = EnumMap<StrategyMode, ModeLevel>(StrategyMode::class.java).apply {
        for (m in StrategyMode.entries) put(m, ModeLevel.BASE)
    }

    @Synchronized
    fun lastLevelFor(m: StrategyMode): ModeLevel =
        m.clampLevel(lastLevelByMode[m] ?: ModeLevel.BASE)

    @Synchronized
    fun setModeAndLevel(m: StrategyMode, level: ModeLevel, source: String) {
        val clamped = m.clampLevel(level)
        lastLevelByMode[m] = clamped
        mode = m
        modeLevel = clamped
        modeChangeSource = source
    }

    @Synchronized
    fun selectMode(m: StrategyMode, source: String = "driver") {
        val lvl = lastLevelFor(m)
        mode = m
        modeLevel = lvl
        modeChangeSource = source
    }

    @Synchronized
    fun stepLevel(m: StrategyMode, delta: Int, source: String = "driver"): ModeLevel {
        val cur = if (mode == m) modeLevel else lastLevelFor(m)
        val next = cur.step(delta, m.maxLevel)
        setModeAndLevel(m, next, source)
        return next
    }

    @Synchronized
    fun snapshotModeLevels(): Map<StrategyMode, ModeLevel> = HashMap(lastLevelByMode)

    @Synchronized
    fun restoreModeLevels(levels: Map<StrategyMode, ModeLevel>) {
        for ((m, lvl) in levels) {
            lastLevelByMode[m] = m.clampLevel(lvl)
        }
        modeLevel = lastLevelFor(mode)
    }

    /** Target mode freeze switch (10D.0). */
    @Volatile var targetModeFrozen: Boolean = false

    /** The user's "this is a single-player session" confirmation. Never persisted; false after every launch. */
    @Volatile var singlePlayerConfirmed: Boolean = false
    /** Online flag reported by the game: [SessionGuard.NET_UNKNOWN] / NET_OFFLINE / NET_ONLINE. */
    @Volatile var gameNetFlag: Int = SessionGuard.NET_UNKNOWN

    /** Set by the UI Reset button, consumed by the input loop. */
    @Volatile var resetRequested: Boolean = false
    /** Set when per-game profile overrides or tunables change in the UI. */
    @Volatile var profileReloadRequested: Boolean = false
    @Volatile var activeGameKind: Int = com.stintpilot.telemetry.GameKind.UNKNOWN
    @Volatile var activePresetName: String = ""
    @Volatile var activeCarCategory: com.stintpilot.assist.CarCategory = com.stintpilot.assist.CarCategory.GT
    @Volatile var activeCarId: String = ""
    @Volatile var liveRawRt: Float = 0f
    @Volatile var liveRawLt: Float = 0f
    @Volatile var liveOutRt: Float = 0f
    @Volatile var liveOutLt: Float = 0f
    @Volatile var liveGameRt: Float = 0f
    @Volatile var liveGameLt: Float = 0f

    /** Telemetry latency / data-age status (Section 7A). */
    @Volatile var latencyMs: Int = -1
    @Volatile var queueGrowthMs: Int = 0
    @Volatile var assistsPausedLate: Boolean = false
    @Volatile var lastTrimCause: Int = 0
    @Volatile var lastTrimValue: Float = 0f
    @Volatile var lastTrimLimit: Float = 0f
    @Volatile var lateDataDurationMs: Long = 0L
    @Volatile var activeMediaLevel: Int = -1
    @Volatile var videoKbps: Int = -1
    @Volatile var wifiWarning: String? = null
    @Volatile var mediaOffNoEchoPrompt: Boolean = false

    /** Auto-shift live status (Section 11F, 11G). */
    @Volatile var autoShiftEnabled: Boolean = false
    @Volatile var autoShiftGear: Int = 0
    @Volatile var autoShiftRpm: Int = 0
    @Volatile var autoShiftMaxRpm: Int = 0
    @Volatile var autoShiftCrossoverRpm: Int = 0
    @Volatile var autoShiftOffsetRpm: Int = 0
    @Volatile var autoShiftDelayMedianMs: Int = 0
    @Volatile var autoShiftAuditState: String = "Learning"
    @Volatile var autoShiftAuditPoolCount: Int = 0
    @Volatile var autoShiftAuditPoolTarget: Int = 12
    @Volatile var autoShiftLastAdjustReason: String = ""
    @Volatile var autoShiftSuspendedReason: String? = null
    @Volatile var autoShiftLastDecision: String = ""
    @Volatile var autoShiftMacroTimelineText: String = ""
    @Volatile var autoShiftTestShiftRequested: Boolean = false
    @Volatile var autoShiftCalibrateRequested: Boolean = false

    /** Fuel Save controller live status (Section 10D.1). */
    @Volatile var fuelSaveStatusText: String = ""
    @Volatile var fuelSaveDeficitPct: Float = 0f
    @Volatile var fuelSaveAchievablePct: Float = 0f
    @Volatile var fuelSaveActiveLift: Boolean = false

    /** Phone health & storage status (2.5 rule 7, 9). */
    @Volatile var phoneBatteryPct: Int = -1
    @Volatile var phoneTempC: Float = Float.NaN
    @Volatile var phoneHealthWarning: String? = null
    @Volatile var projectedLogBytes: Long = 0L

    /** Live detector summary for Test & Debug screen (10C). */
    @Volatile var liveDetectorSummary: String = ""

    /** Pending 10C marker / assist-off-for-lap requests. */
    @Volatile var assistOffForLap: Boolean = false

    private var lastPublishNs = 0L

    /** Input thread only. Recomputes and publishes at most 10 times a second. */
    fun publishIfDue(
        tracker: StintTracker,
        nowNs: Long,
        profileStore: GameProfileStore? = null,
        tunables: TunableSnapshot? = null
    ) {
        if (nowNs - lastPublishNs < PUBLISH_INTERVAL_NS) return
        lastPublishNs = nowNs
        forecast = tracker.forecast(
            mode = mode,
            modeLevel = modeLevel,
            learner = profileStore?.learner,
            tunables = tunables
        )
    }

    fun guardVerdict(): SessionGuard.Verdict = SessionGuard.check(singlePlayerConfirmed, gameNetFlag)
    fun guardText(): String = SessionGuard.describe(singlePlayerConfirmed, gameNetFlag)
}
