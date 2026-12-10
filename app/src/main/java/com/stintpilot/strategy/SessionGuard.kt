package com.stintpilot.strategy

/**
 * Single-player interlock. StintPilot changes your throttle, brake and steering, which is only acceptable
 * offline, so assists need BOTH:
 *   1. you confirming "single-player session" in the app (the default each launch is NOT confirmed), and
 *   2. the game not reporting an online session.
 *
 * Why the double check: Forza's Data Out packet carries no online/offline flag, so a telemetry-only check
 * can never prove a session is offline there. EA's F1 session packet does carry one (parsed in section 2).
 * The app therefore never trusts "no flag" as "offline": it treats it as unknown and relies on you.
 */
object SessionGuard {
    const val NET_UNKNOWN = -1
    const val NET_OFFLINE = 0
    const val NET_ONLINE = 1

    enum class Verdict { ALLOWED, NOT_CONFIRMED, GAME_REPORTS_ONLINE }

    fun check(userConfirmedSinglePlayer: Boolean, gameNetFlag: Int): Verdict = when {
        gameNetFlag == NET_ONLINE -> Verdict.GAME_REPORTS_ONLINE
        !userConfirmedSinglePlayer -> Verdict.NOT_CONFIRMED
        else -> Verdict.ALLOWED
    }

    fun assistsAllowed(userConfirmedSinglePlayer: Boolean, gameNetFlag: Int): Boolean =
        check(userConfirmedSinglePlayer, gameNetFlag) == Verdict.ALLOWED

    /** Text for the log header / HUD. */
    fun describe(userConfirmedSinglePlayer: Boolean, gameNetFlag: Int): String {
        val net = when (gameNetFlag) { NET_ONLINE -> "online"; NET_OFFLINE -> "offline"; else -> "not reported" }
        return "single_player_confirmed=$userConfirmedSinglePlayer game_net=$net verdict=${check(userConfirmedSinglePlayer, gameNetFlag)}"
    }
}
