package com.stintpilot.strategy

/**
 * Thread hand-off between the input thread (writes) and the UI / logger (reads). Holds only immutable
 * values behind @Volatile fields, so a reader never sees a half-updated forecast.
 */
class StintHub {
    companion object { const val PUBLISH_INTERVAL_NS = 100_000_000L } // 10 Hz

    @Volatile var forecast: StintForecast = StintForecast.EMPTY
        private set
    /** Selected strategy mode. Written by the UI (mode cards), read by the input loop. */
    @Volatile var mode: StrategyMode = StrategyMode.PUSH
    /** The user's "this is a single-player session" confirmation. Never persisted; false after every launch. */
    @Volatile var singlePlayerConfirmed: Boolean = false
    /** Online flag reported by the game: [SessionGuard.NET_UNKNOWN] / NET_OFFLINE / NET_ONLINE. */
    @Volatile var gameNetFlag: Int = SessionGuard.NET_UNKNOWN

    /** Set by the UI Reset button, consumed by the input loop. */
    @Volatile var resetRequested: Boolean = false
    /** Set when per-game profile overrides change in the UI. */
    @Volatile var profileReloadRequested: Boolean = false
    @Volatile var activeGameKind: Int = com.stintpilot.telemetry.GameKind.UNKNOWN
    @Volatile var activePresetName: String = ""
    @Volatile var activeCarCategory: com.stintpilot.assist.CarCategory = com.stintpilot.assist.CarCategory.GT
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

    private var lastPublishNs = 0L

    /** Input thread only. Recomputes and publishes at most 10 times a second. */
    fun publishIfDue(tracker: StintTracker, nowNs: Long, profileStore: GameProfileStore? = null) {
        if (nowNs - lastPublishNs < PUBLISH_INTERVAL_NS) return
        lastPublishNs = nowNs
        val id = tracker.profile.id
        val fMult = profileStore?.learner?.fuelMult(id, mode) ?: mode.fuelBurnMult
        val wMult = profileStore?.learner?.wearMult(id, mode) ?: mode.tireWearMult
        forecast = tracker.forecast(mode, fMult, wMult)
    }

    fun guardVerdict(): SessionGuard.Verdict = SessionGuard.check(singlePlayerConfirmed, gameNetFlag)
    fun guardText(): String = SessionGuard.describe(singlePlayerConfirmed, gameNetFlag)
}
