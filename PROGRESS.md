# StintPilot progress

**LLM instructions:** See `INSTRUCTIONS.md`.
**Maintenance rule:** All `.md` files in the repo (`INSTRUCTIONS.md`, `PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/*.md`) must always be updated and maintained after every section.
**Build/Test rule:** Write and update unit tests for every feature, but **never** run `./gradlew`, `kotlinc`, `mvn`, or any local build/compile/test-runner commands—CI runs on GitHub Actions.

## Done
### Section 1 - Foundation and stint engine
- [x] Rename DriftMode to StintPilot (package, manifest, theme, JNI class path, CI artifact, log folder)
- [x] Legacy DriftMode docs moved to `docs/legacy-driftmode/`
- [x] Telemetry model + parser extended (fuel, lap, distance, lap times, tire wear, slip ratio, wheel speed,
      combined slip, rpm, temps, power, torque, position, track, game kind); old 21 packet tests still pass
- [x] `strategy/GameProfile` (Forza Motorsport, Forza Horizon, F1, generic) with per-game wear scale, cliff and curve prior
- [x] `strategy/StintTracker`: clean-lap detection, fuel burn EWMA, quadratic tire wear fit, live re-anchoring,
      tire-cliff lap / fuel-out lap / pit-by lap, mode what-ifs, pit-stop and restart handling
- [x] `strategy/SessionGuard`: single-player interlock
- [x] 12 new unit tests
- [x] Tracker wired into `DriftInputLoop`

### Section 2 - Data path and always-on logging
- [x] `StintHub`: immutable forecast snapshot published at 10 Hz, selected mode, single-player confirm flag, game net flag
- [x] `StintSessionLog`: always-on packet CSV (every parsed field, pad inputs, live forecast) + events log
      (laps, refuel / new tires / restart, mode and settings changes, session guard state, closing counts)
- [x] `StintTracker` listener (lap summaries and pit/restart events)
- [x] `util/StintLogSink`: opens both files in `Downloads/StintPilot/` (falls back to app files dir)
- [x] Wired in `DriftActivity` (opens on screen start, closes on leave) and `DriftInputLoop`
- [x] 4 new unit tests (16 strategy tests total)
- [x] F1 25 session/lap/status/damage packets implemented in Section 7D (size-gated + plausibility checked + raw hex capture)
- [x] `PROJECT_BRIEF.md` added so the zip alone is enough to continue

### Section 3 - Stint reset, voice bank, and pedal engine (completed)
- [x] Prominent manual `RESET STINT` in `ui/StintControls.kt` + `StintHub.resetRequested` + `DriftInputLoop` re-baseline
- [x] `voice/VoiceBank.kt` (`VoiceLines` manifest, `TtsProvider` for Speechify / ElevenLabs / OpenAI, SAF folder scan & save)
- [x] Voice Builder dialog and live callouts (`tire_falloff_window`, `fuel_low`, `box_this_lap`, `stint_reset`) in `StintControls.kt`
- [x] `assist/PedalEngine.kt`: surgical, zero-allocation brake-lock prevention (slip ratio + wheel speed vs vehicle speed),
      trail-brake awareness, throttle traction control (rear slip + combined slip), active spin detection (`beta`, `betaDot`,
      `angVelY`) with progressive throttle management, and understeer detection from steering + front vs rear slip
- [x] `AssistTuning` extended with `pedalAssistEnabled` and `pedalStrength`
- [x] Wired `PedalEngine` into `DriftInputLoop` gated by `SessionGuard.assistsAllowed`
- [x] Unit tests in `PedalEngineTest.kt` and `ModeAndProfileStoreTest.kt` (voice manifest)

### Section 4 - Modes and profiles (completed)
- [x] `StrategyMode` + `PedalShaping`: Tire Save (`0.92x` brake peak, `3.5/s` throttle ramp, `0.96x` throttle peak) and
      Fuel Save (`0.95x` brake peak, `2.8/s` throttle ramp, `0.88x` throttle peak) shaping in `PedalEngine`
- [x] `strategy/GameProfileStore.kt`: pure Kotlin, JSON-serializable per-game overrides (`tireCliffWear`, `tireDeadWear`,
      `tireCurvePrior`, `fuelReserve`)
- [x] `strategy/ModeMultiplierLearner.kt`: EWMA learning of per-game `StrategyMode` fuel & tire multipliers relative to
      `PUSH` from clean completed laps (`LapSummary.wearDeltaPct`)
- [x] `settings/ProfilePrefs.kt`: Android `SharedPreferences` persistence for `GameProfileStore`
- [x] `StintTracker` + `StintHub` + `DriftInputLoop` + `DriftActivity` wired to resolve profile overrides and apply learned multipliers
- [x] In-app `GameProfileDialog` in `ui/StintControls.kt` to edit/reset per-game profile overrides and inspect/clear learned multipliers
- [x] Unit tests in `PedalEngineTest.kt` and `ModeAndProfileStoreTest.kt`

### Section 5 - Race HUD (completed)
- [x] `strategy/HudModel.kt` (pure Kotlin): forecast to display rows, urgency levels (`OK` / `WATCH` / `CRITICAL`), headline priority
      (box > fuel low > tires at cliff > watch > pit window > ok), guard banner text, mode card list; thresholds are shared with the voice callouts
- [x] `ui/RaceHud.kt`: forecast card (collapsible with the HUD chip), three large mode cards (Push / Tire Save / Fuel Save) at the bottom,
      single-player confirm switch with a confirmation dialog, one minimal toggle (Pedal assist), haptic tick on mode change
- [x] `StintControls` voice callouts now use the `HudModel` thresholds so voice and screen never disagree
- [x] `DriftActivity` hosts `RaceHud` next to `StintControls`
- [x] `HudModelTest` (10 tests)
- [x] Legacy drift overlay removed in Section 6; `RaceHud` + `StintControls` now own the screen cleanly

### Input Priority & Audio/I/O Isolation (hardening)
- [x] `audio/VoicePlayer.kt`: offloaded `MediaPlayer` creation/decode/playback from UI thread to dedicated `THREAD_PRIORITY_BACKGROUND` thread (`stint-voice-audio`) so voice callouts never stall `dispatchGenericMotionEvent` (throttle/brake)
- [x] `audio/CenterClickAudio.kt`: decoupled `AudioTrack` Binder IPC onto dedicated `stint-click-audio` thread (`LockSupport.unpark`, zero IPC on `drift-input`)
- [x] `input/DriftInputLoop.kt`: reordered tick so steering + `PedalEngine` + `submitAndPump` always execute first with zero heap allocations (`PedalShaping` mode constants), strictly before audio triggers, strategy, UI snapshots, and logs
- [x] `settings/ProfilePrefs.kt` + `ui/DriftActivity.kt`: added `saveAsync()` so `drift-input` never acquires `ProfilePrefs.lock` or writes `SharedPreferences`
- [x] `strategy/StintSessionLog.kt`: made `event()` strictly non-blocking (removed 20 ms queue wait) and lowered writer priority
- [x] `input/InputSendLimiter.kt`: added 0.5 ms `JITTER_SLACK_NS` so early `LockSupport.parkNanos` wakeups at 250 Hz never skip a tick
- [x] Unit tests added in `InputGateTest.kt` and `StintSessionLogTest.kt`

### Section 6 - Retire drift code and tune from logs (completed)
- [x] Retired hold-wheel (`DriftEngine`), counter-steer (`AssistController`, `StickShaper`, `CsIdleDecay`, `CsIntent`, `GameSteerModel`, `AssistOutput`), `CenterClickAudio`, and drift recorder (`TelemetryLogger`, `AssistTelemetry`, `DriftTelemetry`, `DriftOverlayScreen`, `AssistPanels`) from active runtime paths (`DriftInputLoop`, `DriftActivity`, `PhysicalPad`)
- [x] `StintControls.kt`: added `UDP Data Out` dialog (port, bind IP, self-test), link status/RTT readout, and `Exit` button
- [x] `tools/analyze_log.py`: rewritten for StintPilot session logs (`stintpilot_packets_*.csv` + `stintpilot_events_*.log`) with per-lap fuel/wear, slip/pedal diagnostics, and `GameProfile` tuning suggestions
- [x] `.github/workflows/build.yml`: hardened with `concurrency`, `timeout-minutes: 15`, `--stacktrace`, and removal of stale lowercase duplicate cleanup

### Section 7 - Latency gate, receiver drain, F1 data, predictive assists & log v2 (completed)
- [x] **7A Data age & stand-down:** `assist/LatencyEstimator.kt` (750-slot sent ring, 8-edge median lag, clock queue growth), `PedalEngine` `dataAgeOk` hysteresis (>150 ms pause, 2 s <100 ms recovery), `StintHub` latency fields, `HudModel` `TELEMETRY LATE x.x s — ASSISTS PAUSED` headline + `telemetry_late` voice line, `latency_state` event
- [x] **7B Receiver drain & probe shutdown:** `TelemetryReceiver` non-blocking batch drain + single publish, 64 KB `RECV_BUF_BYTES`, 3 s probe shutdown, `THREAD_PRIORITY_URGENT_DISPLAY`, `lastSenderBroadcast`, 16-slot `f1PacketRates`, `HudModel.udpSetupSummary` + broadcast hint in `StintControls`
- [x] **7C Rule fixes:** `PedalShapingCache` (refresh only on tuning change), zero-allocation preallocated ring slots in `StintSessionLog`, F1 session packet (ID 1, 753 B, byte 154) setting `StintHub.gameNetFlag`
- [x] **7D F1 strategy data:** size-gated F1 25 parsing for Lap Data (ID 2, 1285 B), Car Status (ID 7, 1239 B), Car Damage (ID 10, 1041 B), plausibility checks + `f1_parse_check` event, raw hex capture (`stintpilot_hex_<stamp>.txt`, 64 KB cap), `GameProfile.hasPitSignals` + `StintTracker` pit signal handling
- [x] **7E Predictive brake ceiling:** `assist/BrakeCeiling.kt` (16 speed bins, 3-packet lock debounce, aero monotone smoothing, `GameProfileStore` / `ProfilePrefs.saveAsync()` persistence, `Reset brake learning` button, updated `StintControls` slider text)
- [x] **7F Grip envelope throttle:** `assist/GripEnvelope.kt` (16 speed bins, 0.3 s sustained `|accX|`, 0.2%/s decay, 8 m/s^2 floor), 1.08 deadband, degraded 150–400 ms spin catch (0.60 floor), real-log replay test (`replay_20261210_excerpt.csv`, 161 real rows re-aligned by 5.0 s)
- [x] **7G Log v2 & analyzer:** `log_version=2` columns in `StintSessionLog` / `StintLogSink` / `docs/LOG_FORMAT.md`, `input_health` / `rx_health` / `brake_ceiling_update` events, `tools/analyze_log.py` latency gate + per-lap table

- [x] **Section 7 review fixes (1–6, 8–12):**
  - `TelemetryReceiver`: kept probe promoted to primary before shutting down old primary/other probes (`restart()`/`start()` verified with real localhost sockets); per-packet self-test filtering during drain; nullable `lastSenderBroadcast` (`null` -> `"unknown"` instead of false `"unicast"`).
  - `LatencyEstimator`: replaced edge-matching heuristics with zero-alloc 20 ms-bin sent/echo history correlation over `0..8000 ms` (updating only when pedals moved and preserving higher lag on ambiguous periodic patterns); reset clock-gap baseline on packet break (>5 s), `raceOn == 0`, or stalled `gameTimeMs` (>250 ms); absorb slow clock drift (<0.5 ms/s) while keeping >=80 ms queue growth visible.
  - `DriftInputLoop`: `BrakeCeilingSaveGate` moved outside `if (stintLog != null)` so saves run with logging off and cooldown-skipped updates flush later or on `stop()`.
  - `PedalEngine` & `HudModel`: `max(latencyMs, queueGrowthMs)` drives the 400 ms cutoff and `"TELEMETRY LATE x.x s — ASSISTS PAUSED"` headline; `BrakeCeiling` records speed and time at the first lock packet and skips learning when `latencyMs < 0`.
  - `ForzaPacket` & `StintTracker`: F1 Session/Lap/Status/Damage gated strictly on `packetFormat == 2025`; F1 formats without pit packets fall back to fuel/wear jump detection; added DiRT 3-lap `StintTracker` test.

- [x] **Fix 7 (`PedalEngineReplayTest`):** Replaced with 167 real rows from `stintpilot_packets_20261210_215807.csv` (`replay_20261210_excerpt.csv`), re-aligned by 5.0 s across 4 fast clean corners (`~88-91.6 m/s`) + 1 real wheelspin, warming `GripEnvelope` from earlier real cornering rows and verifying clean-corner pass-through + bounded wheelspin catch.

- [x] **Follow-up compile & test fixes:** Fixed `TelemetryReceiverTest` signatures (`start(port)`, `packets=`, top-level `DrainedPacket`), fixed `StintTracker` early return for DiRT (`profile.kind == 0`), and added `LatencyEstimatorTest` cases for 400 ms periodic toggles, random 200–1600 ms toggles, and 80->5000 ms delay ramp.
- [x] **Section 7 review fixes (latest):** Fixed `TelemetryReceiverTest` `AssistTuning.DEFAULT_PORT` import; rewrote `GripEnvelope` with per-bin `learned`, EMA (`tau=0.20 s`), dwell `>=0.3 s`, `isLearned(speed)` gating `latDemand` in `PedalEngine`, and updated `GripEnvelopeTest` (keeping `PedalEngineReplayTest` untouched); made `LatencyEstimator` lag sweep incremental (`<=40` lags/tick, `100 ms` sweep rate limit) and updated `LatencyEstimatorTest` to 250 Hz/60 Hz streams + bounded-ops test; triggered `HudModel.udpSetupSummary` broadcast hint on `latencyMs > 150 || queueGrowthMs > 150` (wired in `StintControls`); moved `BrakeCeiling` JSON serialization out of `assist/` into `GameProfileStore`.


### Section 8 - Static limits, per-game isolation, rewind, media diet, controller I/O & backup (completed)
- [x] **8A Static assist limits:** Deleted `BrakeCeiling` & `GripEnvelope`; added pure-Kotlin `assist/AssistLimits.kt` (`TrimCause`, `AssistLimitSet`, `AssistLimitTable`) with static per-game and per-`CarCategory` limits, F1 game-time confirmation (`t.timestampMs`), degraded `150..400 ms` & `>400 ms` passthrough, `log_version=3` (`brake_trim_cause`, `throttle_trim_cause`, 1 Hz `trim_summary`), optional live HUD limit line, `GameProfileDialog` limit editor, `tools/analyze_log.py` trim breakdown + wheelspin p99 limit suggestion, `replay_20261211_excerpt.csv`, and unit tests (`AssistLimitsTest`, `PedalEngineReplayTest`, `PedalEngineTest`, `AllGamesAssistTest`)
- [x] **8B Per-game isolation:** Strict isolation keyed by `GameKind` and `CarCategory`; `UNKNOWN` passthrough; legacy Forza/DiRT defaults preserved; Forza rad/s documented in `HudModel.gameUnitsHelpText` & `DESIGN_NOTES.md`; reset engine/estimator/controller/shaper on `latest.game` change; `analyze_log.py` rejects mixed/unknown games
- [x] **8C Rewind, receiver & media diet:** `ForzaPacket` (`rewindCount` on any F1 packet, lower lap accepted only after rewind, new `sessionUID` resets), `StintTracker` (`rewind_detected` keeping history & marking lap unclean), `LatencyEstimator` (rewind before 5 s gap rule, untrusted clock until post-rewind echo); zero-alloc `TelemetryReceiver` non-blocking `Selector` drain + F1 ID filtering outside `{0,1,2,6,7,10,13}`; `mediaDiet` (default on, 720p ladder, `videoBitrateCapMbps` 1..150 default 2 replacing `b=AS:`, strip video `nack`/`nack pli`/`ccm fir`, `NullVideoDecoderFactory`, level 0/1/2 ladder with 15 s pre-drive fallback + 3 s pedal-echo HUD prompt, Opus min + muted audio, `video_kbps` in `rx_health`); Wi-Fi check & `wifi_lock` logging; `HudModel` >20 s late-data hint & 60 s media level readout; `analyze_log.py` 10 s link-health; unit tests (`F1PacketStrategy2025Test`, `StintTrackerTest`, `LatencyEstimatorTest`, `TelemetryReceiverTest`, `MediaDietTest`, `HudModelTest`)
- [x] **8D Controller vibration, trigger rumble & stick inversion:** `RumbleOutput` diagnostics (`vibratorIds.size`, device name, `hasVibrator`, 1-motor disable), `RumbleMixer` trigger-to-body 20..120 ms (default 30 ms) waveform + combined per-motor mixing (0..255), `DriftSettings` rumble & stick invert fields (`invertLeftX/Y`, `invertRightX/Y`), "Test rumble" UI buttons, stick inversion in `DriftInputLoop` before `PedalEngine`/steering/`submitAndPump`, post-inversion `pad_lx` logging, hardware limits in `DESIGN_NOTES.md`, and `VibrationReportTest`
- [x] **8E Save, backup, restore & reset:** Pure-Kotlin `ProfileBackup` JSON envelope (`format: "stintpilot-backup"`, `schema: 1`) with SAF `ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`, preview + per-section Replace/Merge, 5-file auto-backup in app storage, confirmation-gated reset buttons, atomic temp-file-then-rename off `drift-input`, and `ProfileBackupTest`

- [x] **Section 8 bug fixes (Media Diet crash, LatencyEstimator 54 fps drift, GameProfileDialog layout):**
  - `PeerManager` & `NullVideoDecoder`: serialized `PeerConnection` lifecycle with `lifecycleLock`, disposed `PeerConnection` before `PeerConnectionFactory.dispose()`, guarded one-time `PeerConnectionFactory.initialize(...)`, fixed L2 audio unmute, and added non-null `NOOP_RELEASE` + release guard in `NullVideoDecoder`.
  - `LatencyEstimator`: raised `DRIFT_DIVISOR` to `8L` (125 ms/s) to absorb 52–60 fps game-clock pacing (verified against 2026-12-11 F1 25 log where `sessionTime` ran at ~54.4 fps), and added 2 s steady-stream re-anchor recovery after race-start hitches; added unit tests in `LatencyEstimatorTest`.
  - `StintControls`: replaced overflowing single `Row` in `GameProfileDialog` with a 2-column `FilterChip` grid so all 4 games (`Forza Motorsport`, `Forza Horizon`, `EA F1`, `DiRT / WRC / GRID`) are visible, and added an explicit `+ New` button in `SettingsAndProfilesDialog`.


### Section 9 - Surgical Pedal Engine & Drift Steering Removal (completed)
- [x] **Proportional F1 brake-lock modulation:** `PedalEngine.tickF1` scales lock relief (`0.25..1.0`) by wheel-speed deficit instead of a flat 50% chop, with `8.0/s` brake release and `6.0/s` throttle release in `AssistLimits.F1_DEFAULT`
- [x] **F1 trail-brake & understeer awareness:** `tickF1` now computes `trailBraking` and `understeerDetected` from F1 `slipFL..RR`, `accX`, and `steer`, trimming `BRAKE_UNDERSTEER` / `THR_UNDERSTEER` on front washout
- [x] **Proportional F1 spin catch:** `tickF1` scales spin-catch throttle cuts (`0.25..1.0`) by slide severity (`beta` + `betaDot`) and recovers faster on straights (`14.0/s`)
- [x] **Load-aware `Tire Save` (no straight-line training wheels):** Clean straight-line throttle reaches `1.00f` (cornering stays `0.96f`), and `FORMULA`/`PROTOTYPE` high-speed aero braking (`>55 m/s`) blends `brakePeakMult` toward `1.00f`
- [x] **Drift steering retired from runtime:** Removed `AssistController`/`StickShaper` execution from `DriftInputLoop.kt` and the `Steering Assist` toggle from `StintControls.kt`
- [x] **Unit tests updated:** Updated `PedalEngineTest.kt`, `AssistLimitsTest.kt`, and `PedalEngineReplayTest.kt` for surgical proportional F1 behavior and load-aware `TIRE_SAVE`

## Remaining
- [ ] **CI compile & test verification:** Per the repo rule, no local Gradle/kotlinc builds or tests were run; GitHub Actions CI run is unverified until pushed.

## Needs your input / real data
- A log or hex dump from Forza Motorsport with tires worn, to confirm the wear scale (0 = new, 1 = worn assumed)
- A screenshot of the HUD on your Redmi in landscape, so placement can be tuned (CI cannot check layout)
- F1 25 `_hex_` capture log from a 3-lap run (assists off) to confirm field offsets and tune `GameProfile.F1` cliff/dead/prior from real wear

## Files to delete
Because section zips contain only new and edited files, remove these four retired Section 7 files from the repo when applying the Section 8 zip:
- `app/src/main/java/com/stintpilot/assist/BrakeCeiling.kt`
- `app/src/main/java/com/stintpilot/assist/GripEnvelope.kt`
- `app/src/test/java/com/stintpilot/assist/BrakeCeilingTest.kt`
- `app/src/test/java/com/stintpilot/assist/GripEnvelopeTest.kt`
