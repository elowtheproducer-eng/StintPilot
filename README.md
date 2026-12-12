# StintPilot

Personal, **single-player-only** Android app for Xbox racing games. It reuses the low-latency Xbox Remote Play
bridge, 125/250 Hz input loop and UDP "Data Out" telemetry receiver from the former DriftMode app, and turns
them into a stint / race-strategy engine plus a surgical driving assist for fast drivers who normally play
with assists off.

LLM rules: see **INSTRUCTIONS.md**. Status and plan: see **PROGRESS.md**. Engine details: **docs/STRATEGY_ENGINE.md**. Design decisions and
what changed versus the original request: **docs/DESIGN_NOTES.md**.

## What exists today (Sections 1-9)
- Renamed from DriftMode (package `com.stintpilot`, app name StintPilot, logs to `Downloads/StintPilot/`).
- Telemetry parser reads fuel, lap number, distance, lap times, tire wear (Forza Motorsport 2023 & EA F1 25), tire slip
  ratio, wheel speeds, combined slip, RPM, tire temps, power/torque, position and track.
- `strategy/` engine: per-game profiles with persistent overrides (`GameProfileStore` / `ProfilePrefs`),
  lap-by-lap stint tracker, tire-cliff lap and fuel-out lap predictions, Push / Tire Save / Fuel Save modes
  with EWMA-learned multipliers (`ModeMultiplierLearner`), and a single-player session guard (`SessionGuard`).
- Always-on session log in `Downloads/StintPilot/` (see `docs/LOG_FORMAT.md`) and a 10 Hz forecast hand-off (`StintHub`).
- **Stint reset & Voice Bank (Section 3):** manual `RESET STINT` button, SAF-folder-based `VoiceBank` with runtime
  Speechify / ElevenLabs / OpenAI synthesis and live callouts (`StintControls`).
- **Pedal Engine (Section 3):** `PedalEngine` provides zero-allocation brake-lock prevention, trail-brake awareness,
  rear-slip traction control, spin detection (`beta`, `betaDot`, `angVelY`), and understeer detection, gated by `SessionGuard`.
- **Modes & Profiles (Section 4):** Tire Save and Fuel Save brake-peak and throttle-ramp shaping, per-game profile
  override dialog (`Profiles` in `StintControls`), and learned mode multipliers.
- **Race HUD (Section 5):** `RaceHud` shows a forecast card (headline, fuel, tires, pit-by lap, confidence), three large
  mode cards you can hit mid-race, the single-player confirm switch (with a confirmation dialog) and a Pedal assist toggle.
  Display logic lives in the unit-tested `HudModel`.
- **Input Priority & Audio/I/O Isolation:** `DriftInputLoop` sends throttle, brake, and steering first every tick; `VoicePlayer`, `CenterClickAudio`, `ProfilePrefs.saveAsync()`, and non-blocking `StintSessionLog` run off the critical input and UI motion-event paths.
- **Section 6 (Retire Drift Code & Tune from Logs):** Hold-wheel, counter-steer, center-click, and drift-recorder paths removed from `DriftInputLoop` / `DriftActivity` / `PhysicalPad`; `StintControls` hosts the `UDP Data Out` dialog; `tools/analyze_log.py` analyzes `Downloads/StintPilot/` session logs; CI hardened in `.github/workflows/build.yml`.
- **Section 7 (Latency Gate, Receiver Drain, F1 Data & Predictive Assists):** `LatencyEstimator` pauses reactive assists when telemetry lags >150 ms; `TelemetryReceiver` drains queued UDP packets per wake into a 64 KB buffer and shuts down probe sockets after 3 s; zero-allocation `StintSessionLog` ring (`log_version=2`) + raw F1 hex capture; size-gated F1 25 Session/Lap/Status/Damage parsing; predictive `BrakeCeiling` and `GripEnvelope` in `PedalEngine`.

- **Section 8 (Static Limits, Per-Game Isolation, Rewind, Media Diet, Rumble & Backup):** Static per-game/per-category `AssistLimits` (`log_version=3`, `TrimCause`), F1 rewind handling (`ForzaPacket`/`StintTracker`/`LatencyEstimator`), zero-alloc `TelemetryReceiver` drain, `mediaDiet` (level 0/1/2 ladder, `NullVideoDecoder`, Opus min), 4-motor trigger-to-body rumble + stick inversions, and SAF `ProfileBackup` export/restore/reset with 5 auto-backups.

- **Section 9 (Surgical Pedal Engine & Drift Removal):** Proportional F1 brake-lock modulation, F1 trail-brake/understeer awareness, severity-scaled F1 spin catch, load-aware `Tire Save` (100% straight-line throttle + aero-blended high-speed braking), and complete removal of `AssistController`/`StickShaper` from `DriftInputLoop` and `StintControls`.

- **Section 8 Fixes:** `PeerManager`/`NullVideoDecoder` safe `PeerConnection` disposal & `lifecycleLock`, `LatencyEstimator` 54 fps sim-clock drift & hitch recovery, and 2-column `GameProfileDialog` + `+ New` preset button.

## Building & Contributing
- GitHub Actions (`.github/workflows/build.yml`): native host tests, JVM unit tests, debug APK (`stintpilot-debug-apk`).
- **Never** run local build, compile, or test-runner commands (`./gradlew`, `kotlinc`, `mvn`) in the terminal; push to GitHub Actions and bring CI logs back if anything fails.
- **Always** update all `.md` files (`PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/*.md`) after every section.

## Game setup (Forza)
Settings > HUD and Gameplay > Data Out **On**, IP = the phone's Wi-Fi IP, port = the app's port (default 20440,
never 5200 to 5300). Details in `docs/legacy-driftmode/UDP_FIX_NOTES.md`.

- **Section 10 (Tunables, Strategy Engine v2, Fuel-Target Lift, Logging v4, Full-Screen Settings, Backup v2 & Batch Analysis):**
  - Full F1 25 packet decoding (`ForzaPacket`, `F1Reference`), fuel-corrected tyre cliff & race plan (`TyreAndPlanModel`), `RaceCheckpoint` resume, and 6 strategy modes (`Push`, `Tire Save`, `Fuel Save`, `Balanced`, `Cruise`, `Target`) with `−/+` intensity levels (`ModeLevel`).
  - Zero-alloc braking-map `FuelSaveController`, load/temp/steer-aware `PedalEngine` exit shaping & brake-release smoothing, and `ModeMultiplierLearner` sliding windows (`Float.NaN` when unmeasured).
  - `TunablesRegistry` + `tuning.json` codec + full-screen landscape `SettingsScreen` + HUD Quick-Tune Favourites drawer + `MarkerStore` & `TestAndReviewDialog` + `ProfileBackup` v2 + `StorageManagerPanel` + `log_version=4` compressed multi-part logs + `tools/analyze_batch.py`.
- **Section 11 (Upshift-Only Auto-Shifter, Forza Clutch Macro & Self-Audit):**
  - `ShiftLearner` (per-car gear ratios & power crossover RPM) + `AutoShifter` (upshift-only gates, manual press always wins, 5-phase Forza Manual-with-Clutch macro + `ClutchTimelineWidget`, 11G Self-Audit, and `BindTable` + `ControlsScreen` Learn/Test/Forza-defaults).
