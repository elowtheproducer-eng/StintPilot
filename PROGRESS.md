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

### Section 10 - Tunables, F1 25 Full Packets, Fuel/Tire/Plan Strategy, Logging v4, Full-Screen Settings, Backup/Storage & Batch Analysis (completed)
- [x] **10A F1 25 Packet Parsing & Reference Tables:** Extended `ForzaTelemetry` & `ForzaPacket` (`packetFormat == 2025` size-gated for Session 753 B, Lap Data 1285 B, Car Telemetry 1352 B, Car Status 1239 B, Car Damage 1041 B, Event 45 B `COLL` collision code); created `strategy/F1Reference.kt` (tracks, compounds, weather, flags, fuel mix, ERS deploy).
- [x] **10B Tyre Model, Race Plan, Checkpoints & Suggestions:** Created `strategy/TyreAndPlanModel.kt` (`TyreSetModel` with compound priors, wet reset, damped calibration, fuel-corrected lap time & cliff detection; `RacePlan` & `StintPlanner`; `ModeSuggestion`; `TargetModeController` with freeze toggle and step-delay hysteresis); extended `StintForecast`, `StintTracker` (bounded 128-lap history, `finishFinalLapIfPending()`, SC/VSC/RDFL tracking, `RaceCheckpoint`), and `StintHub`.
- [x] **10C Test Markers, Auto-Detectors & Review:** Created `strategy/MarkerStore.kt` (lookback markers `5s/10s/30s`, undo, confirm/edit/remove, auto-detectors for invalid lap / flashback / damage / F1 `COLL`, `SessionSetupCard`, randomized `ConditionSchedule`) and `ui/TestAndReviewScreens.kt`.
- [x] **10D Modes, Fuel-Target Lift & Coast, Tire Save Shaping:** Created `assist/FuelSaveController.kt` (zero-alloc per-track braking map, speed-ranked lift zones, pace-budget allocator, defending/wet/SC/turning safety gates, manual fallback, smooth ramp); extended `PedalEngine.kt` & `DriftInputLoop.kt` (`PedalShapingCache` 6 modes, level blending, exit shaping `absSteer + rearSlip`, temp-aware scaling, entry brake-release smoothing, optional steering smoothing, Push threshold scaling, removed hardcoded 0.88 Fuel Save cap).
- [x] **10E Mode Multiplier Learner:** Reworked `strategy/ModeMultiplierLearner.kt` (sliding window `tyres.learner_window_laps`, `minPushSamples = 2`, keyed by `(gameId, mode, level)`, skips lap 1/partial/special/marker-excluded laps, returns `Float.NaN` for unmeasured multipliers).
- [x] **10F Logging v4 & Batch Analysis:** Upgraded `StintSessionLog.kt` (`log_version=4`, `run_id`, compressed multi-part `.csv.gz`, lazy raw/hex capture with zero 0-byte files, storage-guard shedding), `StorageHome.kt` (3-tier fallback, `runFolderCheck`, `projectedRaceBytes`, `exportRunToZip`), `tools/analyze_log.py` (v4 + `.csv.gz`), and created `tools/analyze_batch.py`.
- [x] **10G Tunables Registry, `tuning.json`, & Full-Screen Settings:** Created `strategy/TunablesRegistry.kt` (all tunables with `DefaultSource`, `AppliesWhen`, `safeWhileDriving`, car scope, favourites max 8, undo/revert), `strategy/TuningJsonCodec.kt`, and `ui/SettingsScreen.kt` (full-screen landscape Settings with left rail, search, Changed-only, car scope, Reload JSON diff, Favourites quick-tune drawer in `RaceHud.kt`, `PhoneHealthMonitor.kt`).
- [x] **10H Backup/Restore v2 & Storage Manager:** Upgraded `strategy/ProfileBackup.kt` (schema v2, v1->v2 migration, diff preview, Replace/Merge, unknown-key preservation), `ProfilePrefs.kt` (auto-backups with retention, `pre_restore` undo, `race_checkpoint.json`), `ui/BackupRestoreScreens.kt`, and `ui/StorageManagerScreen.kt`.

### Section 11 - Upshift-Only Auto-Shifter, Forza Clutch Macro & Self-Audit (completed)
- [x] **11A–11C Telemetry Gear Ratios, Crossover RPM & Upshift Gates:** Created `assist/ShiftLearner.kt` (per-car gear ratios, power curves per `(fuelMix, ersDeploying)`, crossover RPM, Forza auto-learned fallback RPM, running median press-to-gear delay) and `assist/AutoShifter.kt` (throttle/speed/limiter/braking-zone/lockout/downshift-hold gates; manual press always wins).
- [x] **11D–11D.1 Forza Manual & Manual-with-Clutch Macro:** Implemented 5-phase clutch macro (`CLUTCH_LEAD`, `SHIFT_HOLD`, `WAIT_RELEASE`, `CLUTCH_RELEASE_RAMP`, `COOLDOWN`), closed-loop + timed presets, manual downshift clutch intercept, calibration, stationary/pit-lane test shift, and `ui/ClutchTimelineWidget.kt`.
- [x] **11E–11G Mode Offsets, Shift Logging & Self-Audit:** Added Tire/Fuel Save RPM offsets, shift event logging, and `11G` Self-Audit (`shift_error = (P_after - P_before)/P_before`, pool N, dead band, bounded step/cooldown/range, oscillation damping, missed-shift suspend) wired to `StintHub` and `TestAndReviewScreens.kt`.
- [x] **11H Controls & Input Mapping:** Created `input/BindTable.kt` (driver inputs + Xbox outputs, `applyOutputMask`, `missingForAutoShift`, `findConflicts`, `forzaDefaults`), updated `PhysicalPad.kt` (`lastExtraKeyCode`, `learnListener`), `PeerManager.kt` (`setStreamAudioMuted`), and created `ui/ControlsScreen.kt`.
- [x] **Unit Tests & Docs:** Added `Section10StrategyTest.kt` and `Section10FuelAndSection11ShiftTest.kt`, updated `ModeAndProfileStoreTest.kt` and `ProfileBackupTest.kt`, and updated all `.md` documentation files.

### Section 10 & 11 Review, Compile, UI & Test Fixes (completed)
- [x] **Compile & API Alignment Fixes:**
  - `telemetry/ForzaPacket.kt`: Reused existing `trackOrdinal`, `rpmMax`, `tempFL..RR`, `lapInvalid`, `gearboxDamagePct`, `engineDamagePct`, `tyreCompound` without adding duplicate fields; added `sessionTimeS` (F1 header offset 14, f32), `wingDamageFLPct`, `wingDamageFRPct`, and `rearWingDamagePct` (F1 25 Car Damage `base+28/+29/+30` u8 %), plus `clear()` and `copyFrom()` support.
  - `assist/AutoShifter.kt`, `assist/ShiftLearner.kt`, `input/DriftInputLoop.kt`: Unified `rpm` and `maxRpm` on `Float` everywhere (zero boxing, zero heap allocation per tick).
  - `input/BindTable.kt`: Added missing `import com.stintpilot.strategy.GameProfileStore`.
  - `strategy/StintSessionLog.kt`: Copied mutable `csvPartFactory`, `hexOutFactory`, and `rawOutFactory` to local `val`s before null checks.
  - `strategy/F1Reference.kt` & `strategy/MarkerStore.kt`: Added `open val sessionTimeS: Float` and `open val summary: String` to `F1GameEvent` (overridden in `Flashback` and `Collision`), used `t.lapInvalid != 0`, `effTimeS = if (t.sessionTimeS > 0f) t.sessionTimeS else t.raceTimeS`, wing+gearbox+engine damage sum, and `ConditionSchedule.entries()`.
  - `assist/FuelSaveController.kt`, `assist/PedalEngine.kt`, `strategy/StintTracker.kt`: Updated callers to `t.trackOrdinal`, `t.tempFL..RR`, and `t.tyreCompound`.
  - `ui/DriftActivity.kt`, `ui/RaceHud.kt`, `ui/StorageManagerScreen.kt`, `ui/TestAndReviewScreens.kt`: Fixed `RaceCheckpoint` field names (`savedAtWallMs`, `currentLap`, `trackId`, `stints`) and aligned silent tunable-key mismatches (`hud.keep_screen_on`, `log.raw_capture_policy`, `log.raw_event_window_s`, `log.full_capture_limit_min`, `autoshift.enabled`, `autoshift.rpm_offset`, `autoshift.audit_frozen`, `fuel.lift_manual_m`).
- [x] **Restored UI Controls & Wiring:**
  - `strategy/TunablesRegistry.kt` & `ui/SettingsScreen.kt`: Removed `"placeholder until measured"` descriptions (`tyres.f1_cliff_pct`, `tyres.f1_dead_pct`); added `safety.wheelspin_enabled`, `safety.wheelspin_slip_threshold`, and `safety.wheelspin_confirm_ms` synced to `ProfilePrefs.store.assistLimits`; restored full `DriftSettings.presets` management (switch, rename, new, copy, delete, `autoSwitchPresetByGame`, `CarCategory`), `GameProfileOverride` editor, and per-game/per-category `AssistLimitSet` editor (`Reset Limits`, `Reset Game`).
  - `ui/BackupRestoreScreens.kt`: Restored confirmation-gated global reset buttons (`Reset Learning`, `Reset Controller`, `Reset All`).
  - Verified wiring of `ClutchTimelineWidget` (`SettingsScreen` -> `Clutch & macro`), `ControlsScreen` Learn button (`SettingsScreen` -> `Controls`), HUD Favourites drawer (`QuickTuneDrawer` in `RaceHud`), `link.mute_stream_audio` (`SettingsScreen` -> `Link & latency` & `DriftActivity`), and Auto-shift kill switch (`AutoShiftCard` in `RaceHud`).
- [x] **Unit Tests Rewritten & Extended:**
  - Rewrote `Section10StrategyTest.kt` and `Section10FuelAndSection11ShiftTest.kt` against real APIs covering all Phase 10 fixtures: 120-lap synthetic race, Appendix A F1 25 packet sizes (753 B, 1239 B, 1352 B, 1285 B, 1041 B, 231 B), `tuning.json` round-trip & per-key validation, `ProfileBackup` v1->v2 migration with unknown-key preservation, `ModeMultiplierLearner`, `FuelSaveController`, `AutoShifter` + 5-phase clutch macro, `ShiftLearner`, `BindTable`, and `11G` Self-Audit.
  - Extended `F1PacketStrategy2025Test.kt` with `wingDamageFLPct` / `wingDamageFRPct` / `rearWingDamagePct` and `sessionTimeS` assertions.

## Section 10–11 Files Changed & Deviations

### Deviations from Plan / Draft Notes
1. **`ForzaTelemetry` Field Names:** Reused existing `trackOrdinal`, `rpmMax`, `tempFL..RR`, `lapInvalid`, `gearboxDamagePct`, `engineDamagePct`, and `tyreCompound` rather than adding duplicate aliases (`trackId`, `maxRpm`, `tyreSurfaceTemp*`, `currentLapInvalid`, `gearboxDamage`, `engineDamage`, `actualTyreCompound`). Added only missing fields: `sessionTimeS`, `wingDamageFLPct`, `wingDamageFRPct`, and `rearWingDamagePct`.
2. **`Float` RPM in Auto-Shifter:** `AutoShifter` and `ShiftLearner` use primitive `Float` for `rpm` and `maxRpm` throughout instead of `Int` or boxed `Float?`.
3. **Unmeasured Tyre Cliff/Dead Defaults:** `tyres.f1_cliff_pct` (`0.75f`) and `tyres.f1_dead_pct` (`0.85f`) use `DefaultSource.ASSUMED` with clean descriptions instead of `"placeholder until measured"` strings; `ModeMultiplierLearner` continues to return `Float.NaN` for unmeasured mode multipliers.
4. **Canonical API Symbols in Tests:** `Section10StrategyTest.kt` and `Section10FuelAndSection11ShiftTest.kt` target the real implemented signatures (`TyreSetModel`, `TargetModeController`, `ConditionSchedule.entries()`, `StintTracker`, `F1TrackCatalog`, `TuningParseResult(validValues, rejected, unknownKeys)`, `ModeLevel.PLUS1`, `MarkerKind.AUTO_WEAR_CLIFF`, `FuelSaveController.tick`, `ShiftLearner.onTelemetrySample`, `AutoShifter.tick`).

### Files Shipped in `StintPilot-section10-11-fix.zip` (53 total)
**New files (22):**
- `app/src/main/java/com/stintpilot/assist/AutoShifter.kt`
- `app/src/main/java/com/stintpilot/assist/FuelSaveController.kt`
- `app/src/main/java/com/stintpilot/assist/ShiftLearner.kt`
- `app/src/main/java/com/stintpilot/input/BindTable.kt`
- `app/src/main/java/com/stintpilot/strategy/F1Reference.kt`
- `app/src/main/java/com/stintpilot/strategy/MarkerStore.kt`
- `app/src/main/java/com/stintpilot/strategy/RaceModels.kt`
- `app/src/main/java/com/stintpilot/strategy/TunablesRegistry.kt`
- `app/src/main/java/com/stintpilot/strategy/TuningJsonCodec.kt`
- `app/src/main/java/com/stintpilot/strategy/TyreAndPlanModel.kt`
- `app/src/main/java/com/stintpilot/ui/BackupRestoreScreens.kt`
- `app/src/main/java/com/stintpilot/ui/ClutchTimelineWidget.kt`
- `app/src/main/java/com/stintpilot/ui/ControlsScreen.kt`
- `app/src/main/java/com/stintpilot/ui/SettingsScreen.kt`
- `app/src/main/java/com/stintpilot/ui/StorageManagerScreen.kt`
- `app/src/main/java/com/stintpilot/ui/TestAndReviewScreens.kt`
- `app/src/main/java/com/stintpilot/util/PhoneHealthMonitor.kt`
- `app/src/main/java/com/stintpilot/util/StorageHome.kt`
- `app/src/test/java/com/stintpilot/assist/Section10FuelAndSection11ShiftTest.kt`
- `app/src/test/java/com/stintpilot/strategy/Section10StrategyTest.kt`
- `docs/STINTPILOT_SECTION10_11_PLAN.md`
- `tools/analyze_batch.py`

**Modified files (31):**
- `INSTRUCTIONS.md`
- `PROGRESS.md`
- `PROJECT_BRIEF.md`
- `README.md`
- `app/src/main/java/com/stintpilot/assist/PedalEngine.kt`
- `app/src/main/java/com/stintpilot/input/DriftInputLoop.kt`
- `app/src/main/java/com/stintpilot/input/PhysicalPad.kt`
- `app/src/main/java/com/stintpilot/settings/ProfilePrefs.kt`
- `app/src/main/java/com/stintpilot/strategy/HudModel.kt`
- `app/src/main/java/com/stintpilot/strategy/ModeMultiplierLearner.kt`
- `app/src/main/java/com/stintpilot/strategy/ProfileBackup.kt`
- `app/src/main/java/com/stintpilot/strategy/StintForecast.kt`
- `app/src/main/java/com/stintpilot/strategy/StintHub.kt`
- `app/src/main/java/com/stintpilot/strategy/StintSessionLog.kt`
- `app/src/main/java/com/stintpilot/strategy/StintTracker.kt`
- `app/src/main/java/com/stintpilot/strategy/StrategyMode.kt`
- `app/src/main/java/com/stintpilot/stream/PeerManager.kt`
- `app/src/main/java/com/stintpilot/telemetry/ForzaPacket.kt`
- `app/src/main/java/com/stintpilot/telemetry/TelemetryReceiver.kt`
- `app/src/main/java/com/stintpilot/ui/DriftActivity.kt`
- `app/src/main/java/com/stintpilot/ui/HomeScreen.kt`
- `app/src/main/java/com/stintpilot/ui/RaceHud.kt`
- `app/src/main/java/com/stintpilot/ui/StintControls.kt`
- `app/src/main/java/com/stintpilot/util/StintLogSink.kt`
- `app/src/test/java/com/stintpilot/strategy/ModeAndProfileStoreTest.kt`
- `app/src/test/java/com/stintpilot/strategy/ProfileBackupTest.kt`
- `app/src/test/java/com/stintpilot/telemetry/F1PacketStrategy2025Test.kt`
- `docs/DESIGN_NOTES.md`
- `docs/LOG_FORMAT.md`
- `docs/STRATEGY_ENGINE.md`
- `tools/analyze_log.py`

### Section 10 & 11 Fix-2 Pass (completed)
- [x] `strategy/F1Reference.kt`: Added `F1TrackCatalog.nameFor(trackId)` helper delegating to `defaultTracks` (used by `DriftActivity.kt` and `Section10StrategyTest.kt`).
- [x] `app/src/test/java/com/stintpilot/strategy/Section10StrategyTest.kt`:
  - Fixed `BackupPreview` test to read `preview.root.optJSONObject("controller")` instead of nonexistent `preview.controllerSettings`.
  - Fixed `ModeMultiplierLearner` test to call `recordLap(gameId, mode, LapSummary(...), level)` instead of nonexistent `observeCleanLap(...)`.
  - Fixed 120-lap synthetic race test to assert `tracker.validTireLaps <= StintTracker.MAX_LAPS` instead of nonexistent `tracker.history()`.
- [x] `ui/SettingsScreen.kt`: Added bidirectional sync from Per-Game `AssistLimits` `Save Limits` back to `ProfilePrefs.tunables` (`safety.wheelspin_enabled`, `safety.wheelspin_slip_threshold`, `safety.wheelspin_confirm_ms`) when editing the active game.
- [x] Verified HUD/Settings reachability: Auto-shift kill switch (`AutoShiftCard` in `RaceHud.kt`), Favourites quick-tune drawer (`QuickTuneDrawer` in `RaceHud.kt`), `link.mute_stream_audio` (`SettingsScreen.kt` -> `Link & latency` & `DriftActivity.kt`), and `ControlsScreen` Learn button (`SettingsScreen.kt` -> `Controls`).
- [x] **Deviations:** `BackupPreview` exposes `root: JSONObject` rather than a dedicated `controllerSettings` field; `StintTracker` exposes `validTireLaps` and `MAX_LAPS` rather than a `history()` list; `ModeMultiplierLearner` uses `recordLap(..., LapSummary, ...)` instead of `observeCleanLap(...)`.

### Section 10 & 11 Fix-3 Pass (completed)
- [x] `ui/RaceHud.kt`: Updated `AutoShiftCard` (top-right, always visible while driving) with a dedicated one-tap, confirmation-free `KILL` button when auto-shift is ON that immediately sets `hub.autoShiftEnabled = false`, writes `autoshift.enabled = false` via `ProfilePrefs.tunables.setValue(...)`, requests profile reload, and always displays live gear/RPM (`HudModel.autoShiftSummaryLine(hub)`) regardless of ON/OFF state.
