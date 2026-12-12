# Design notes: where the build differs from the brief, and why

1. **Online flag.** Forza's Data Out packet has no online/offline field (only `IsRaceOn`), so telemetry alone
   cannot prove a session is offline. `SessionGuard` therefore needs your explicit "single-player" confirmation
   (off every launch) AND the game not reporting online (EA F1 25 session packet ID 1, 753 bytes, `networkGame` at byte 154, parsed in Section 7C). The state is logged.
2. **Quadratic tire model instead of a straight line.** Games wear tires faster late in a stint; a linear
   extrapolation is too optimistic about the cliff lap (covered by a unit test).
3. **Worst tire, not average.** The most worn tire sets the cliff.
4. **Clean-lap filtering.** Pit laps, partial first laps and restarts are excluded from rates.
5. **Forecasts re-anchor to the live wear reading** every call.
6. **Log folder.** Section 2 added an always-on session log in `Downloads/StintPilot/` (two files per session:
   packets CSV and events log). The legacy drift CSV recorder was retired in Section 6.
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
16. **Legacy drawer retired (Section 6):** `DriftOverlayScreen`, `AssistPanels`, `DriftEngine`, `AssistController`, `CenterClickAudio`, and `TelemetryLogger` are retired from active paths; steering passes straight through from `PhysicalPad`.
17. **Critical input path priority.** `DriftInputLoop` computes steering and `PedalEngine` (using pre-allocated `PedalShaping` constants) and calls `InputChannel.submitAndPump(...)` before any audio trigger, strategy update, UI snapshot, or logging. `VoicePlayer` decodes/plays MP3s on `stint-voice-audio` (background priority) instead of the UI thread, `CenterClickAudio` runs `AudioTrack` IPC on `stint-click-audio`, `ProfilePrefs.saveAsync()` runs off-thread, and `InputSendLimiter` includes 0.5 ms `JITTER_SLACK_NS` to prevent 250 Hz tick skips.
18. **Data-age gate before assist tuning (Section 7A).** In the 5-lap F1 25 log, telemetry trailed sent pedals by up to ~5 s, making arrival-time freshness (`rxNs < 250 ms`) pass stale frames. `LatencyEstimator` now measures echo lag incrementally (`<= 40` lags per `updateDataAge` tick, `100 ms` sweep cadence) and clock queue growth directly, pausing reactive assists above 150 ms.
19. **Receiver batch drain & 64 KB buffer (Section 7B).** `TelemetryReceiver` drains all waiting UDP datagrams per wake (merging F1 sub-packets in order before a single volatile publish), caps `RECV_BUF_BYTES` at 64 KB so stale packets drop at the OS level, promotes the active probe socket to primary before shutting down the old primary and unused probe sockets 3 s after the first external packet arrives, filters self-test packets per datagram, and reports broadcast status as `unknown` on live sockets, and runs at `THREAD_PRIORITY_URGENT_DISPLAY`.
20. **Zero-allocation input & logging path (Section 7C).** `PedalShapingCache` refreshes `PedalShaping` holders only when `DriftTuning` changes, and `StintSessionLog` uses a preallocated 8192-slot ring (`logPacket`) instead of allocating `PacketRow`/`ForzaTelemetryCopy` per packet.
21. **Size-gated F1 25 parsing & hex capture (Section 7D).** F1 25 Session (753 B), Lap Data (1285 B), Car Status (1239 B), and Car Damage (1041 B) packets are parsed only when `packetFormat == 2025` and on exact length match with plausibility checks; the first 3 packets per F1 ID are hex-dumped to `stintpilot_hex_<stamp>.txt` (64 KB cap) to verify offsets from real runs.
22. **Predictive brake ceiling & grip envelope (Sections 7E–7F).** Because Remote Play adds 60–120 ms round-trip latency, `BrakeCeiling` leads with a speed-binned learned cap and debounces lock detection to 3 consecutive packets; `GripEnvelope` tracks per-bin `learned` state with EMA (`tau = 0.20 s`) and `0.3 s` dwell so unlearned bins never synthesize a lateral cap and clean high-G corners are not trimmed.
23. **Static assist limits & per-game isolation (Sections 8A–8B).** Learned `BrakeCeiling` and `GripEnvelope` were replaced with static per-game, per-`CarCategory` limits in `assist/AssistLimits.kt` (`ModeMultiplierLearner` strategy learning stays). Forza reports wheel rotation in `rad/s` while F1/DiRT report `m/s`; `HudModel.gameUnitsHelpText` explains this in the Profiles UI.
24. **Rewind handling & zero-alloc receiver (Section 8C).** `ForzaPacket` detects F1 rewinds (>1 s game-time jump back on any F1 packet) via `rewindCount`, `StintTracker` logs `rewind_detected` while preserving fuel/tire history, and `LatencyEstimator` handles rewinds before the 5 s gap rule without resetting latency to 40 ms or trusting `queueGrowthMs` until the first post-rewind echo. `TelemetryReceiver` drains non-blocking via `Selector` + preallocated `ByteBuffer` and skips parsing F1 IDs outside `{0,1,2,6,7,10,13}` after hex capture.
25. **Media diet & Wi-Fi hygiene (Section 8C).** `mediaDiet` (default on) keeps the 60 Hz UDP telemetry and `input` data channel untouched while cutting WebRTC media to level 0 (`a=inactive`) -> level 1 (720p, 2 Mbit/s `b=AS:`, no video `nack`/`pli`/`fir`, `NullVideoDecoderFactory`, Opus min + muted audio) -> level 2 (full), with a one-time 15 s pre-drive fallback and a 3 s post-press pedal-echo HUD prompt. `OsHints` logs `wifi_lock held=true/false` and re-acquires on resume.
26. **Controller rumble hardware limits & stick inversion (Section 8D).** Trigger feel is an approximation emulated on the body eccentric motors with a 20–120 ms (default 30 ms) pulse waveform combined with body rumble per motor (0..255); results vary by controller and Android driver, and a 1-motor pad cannot separate left from right (mirror is disabled). Raw stick inversions (`invertLeftX/Y`, `invertRightX/Y`) apply before `PedalEngine`, steering assist, and `submitAndPump`; `invertOutput` flips assisted steering output only.
27. **Canonical profile registry (Section 8E).** What counts as a profile in `ProfileBackup` (`format: "stintpilot-backup"`, `schema: 1`):
    1. Per-game static assist limits (`AssistLimitTable` in `GameProfileStore`)
    2. `GameProfileStore` strategy profile overrides (`overrides`)
    3. `ModeMultiplierLearner` data (`learned`)
    4. `DriftSettings` presets and tuning (including `rumble*` and `invert*` settings)
    Any new profile/setting added later must register itself in this list and in `ProfileBackup`.
28. **Section 8 fixes (Media Diet, Sim-Clock Drift & Profile UI).** `PeerManager` disposes `PeerConnection` under `lifecycleLock` before `PeerConnectionFactory.dispose()` and guards one-time `PeerConnectionFactory.initialize`. `LatencyEstimator` absorbs up to 125 ms/s simulation-clock pacing (F1 25 at ~54 fps) and re-anchors after 2 s of steady live arrivals following a race-start hitch. `GameProfileDialog` uses a 2-column chip grid so F1 and DiRT are not clipped off-screen.
29. **Section 9 — Back to original surgical intent.** F1 `tickF1` was upgraded from flat binary cuts to wheel-depth-proportional lock modulation, severity-scaled spin catch, and real F1 `slipFL..RR` trail-brake/understeer detection. `TIRE_SAVE` no longer handicaps clean straight-line throttle (`1.00f` on straights, `0.96f` in corners) or high-aero braking (`>55 m/s` on Formula/Prototype). Leftover `AssistController`/`StickShaper` drift steering was removed from `DriftInputLoop` and `StintControls`.

30. **Section 10 — Tunables Registry, Fuel-Target Lift & Unmeasured NaN Policy.** Every tunable lives in `TunablesRegistry` and `tuning.json` with explicit `DefaultSource` and `safeWhileDriving` metadata. `ModeMultiplierLearner` returns `Float.NaN` (`"unmeasured"`) until at least 2 clean Push laps (skipping lap 1, partial, special, and marker-excluded laps) and 2 clean mode laps are recorded. The hardcoded `0.88x` Fuel Save throttle cap is replaced by `FuelSaveController` braking-map lift-and-coast.
31. **Section 10 — Full-Screen Settings, Backup v2 & Storage Tiers.** `SettingsScreen` replaces the legacy modal dialogs; `ProfileBackup` (schema v2) migrates v1 backups cleanly, preserves unknown keys, and supports Replace/Merge + `pre_restore` undo; `StorageHome` manages SAF tree / MediaStore / AppFiles fallback with lazy raw/hex capture (zero 0-byte files).
32. **Section 11 — Upshift-Only Auto-Shifter & Forza Clutch Macro.** `AutoShifter` never auto-downshifts, always yields to manual driver presses, drives Forza Manual-with-Clutch via a 5-phase macro (`ClutchTimelineWidget`), and refines upshift RPM via 11G Self-Audit with oscillation damping and missed-shift suspension.
