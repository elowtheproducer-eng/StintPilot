# Design notes: where the build differs from the brief, and why

1. **Online flag.** Forza's Data Out packet has no online/offline field (only `IsRaceOn`), so telemetry alone
   cannot prove a session is offline. `SessionGuard` therefore needs your explicit "single-player" confirmation
   (off every launch) AND the game not reporting online (EA F1 does, parsed in Section 2). The state is logged.
2. **Quadratic tire model instead of a straight line.** Games wear tires faster late in a stint; a linear
   extrapolation is too optimistic about the cliff lap (covered by a unit test).
3. **Worst tire, not average.** The most worn tire sets the cliff.
4. **Clean-lap filtering.** Pit laps, partial first laps and restarts are excluded from rates.
5. **Forecasts re-anchor to the live wear reading** every call.
6. **Log folder.** Section 2 added an always-on session log in `Downloads/StintPilot/` (two files per session:
   packets CSV and events log). The older drift CSV recorder still exists and only runs while its toggle is on.
7. **Threading.** The input thread owns `StintTracker` and `PedalEngine`. The UI reads only the immutable
   `StintForecast` from `StintHub` (published at 10 Hz). The log writer runs on its own thread behind a bounded
   queue and never blocks the input loop: packets are dropped and counted if it falls behind, events are also strictly non-blocking (`queue.offer` with no timeout) so the input thread never stalls.
8. **Single-player flag is never persisted**: it is false after every launch by design.
9. **Voice Bank storage (Section 3).** `VoiceBank` uses Android Storage Access Framework (`OpenDocumentTree`) so
   the user's chosen folder survives app upgrades/reinstalls and scans against `VoiceLines.all` to generate only
   missing lines.
10. **Pedal Engine & Mode Shaping (Sections 3-4).** `PedalEngine` is strictly gated by `SessionGuard.assistsAllowed`:
    when unconfirmed or online, triggers pass straight through unchanged. Throttle ramp limiting in `TIRE_SAVE` and
    `FUEL_SAVE` only limits upward rate—lifting off the throttle is always instant.
11. **Learned Mode Multipliers (Section 4).** `ModeMultiplierLearner` keeps the `StrategyMode` prior multipliers until
    at least 1 clean `PUSH` baseline lap and 2 clean mode laps are recorded for that game, then blends EWMA ratios
    clamped to `0.55..1.15` and persists them via `ProfilePrefs`.
12. **One source of truth for HUD thresholds (Section 5).** The screen and the voice used to hard-code their own limits.
    `HudModel` now owns them and `StintControls` reads them, so a red card and a spoken warning always coincide.
13. **Confirming single-player takes two taps, un-confirming takes one.** Arming assists asks a confirmation question;
    switching off is instant. If the game reports online the switch is disabled but can still be turned off.
14. **Only one toggle on the HUD.** Pedal assist. Everything else stays in the Profiles / settings dialogs so mid-race
    the only things in reach are the three mode cards, the confirm switch and that one toggle.
15. **Haptic tick on mode change** so a mode switch is felt without looking at the card.
16. **Known limitation:** the pedal toggle edits `DriftSettings.tuning` directly; if the legacy settings drawer is open
    at the same moment it can overwrite the change. Goes away when the drawer is retired in Section 6.
17. **Critical input path priority.** `DriftInputLoop` computes steering and `PedalEngine` (using pre-allocated `PedalShaping` constants) and calls `InputChannel.submitAndPump(...)` before any audio trigger, strategy update, UI snapshot, or logging. `VoicePlayer` decodes/plays MP3s on `stint-voice-audio` (background priority) instead of the UI thread, `CenterClickAudio` runs `AudioTrack` IPC on `stint-click-audio`, `ProfilePrefs.saveAsync()` runs off-thread, and `InputSendLimiter` includes 0.5 ms `JITTER_SLACK_NS` to prevent 250 Hz tick skips.
