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
- [ ] DEFERRED: F1 status/damage/lap/session packets (needs a real hex sample, offsets not guessed)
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

## Remaining
- All planned sections (1–6) complete.

## Needs your input / real data
- A log or hex dump from Forza Motorsport with tires worn, to confirm the wear scale (0 = new, 1 = worn assumed)
- A screenshot of the HUD on your Redmi in landscape, so placement can be tuned (CI cannot check layout)
- Which games you want first (Forza Motorsport and F1 are the ones with wear + fuel)
