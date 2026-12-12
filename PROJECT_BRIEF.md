# Project brief (read this first when continuing in a new chat)

Everything needed to continue is in this repo zip.

## Mandatory Repo Rules

> **CRITICAL RULE:**
> DO write and update unit tests as needed for the features we are building.
> NEVER execute any build, compile, or test-runner commands in the terminal (e.g., `./gradlew`, `kotlinc`, `mvn`).
> Do not attempt to verify your code locally. Once you finish writing the code and test files, stop immediately. I will push to GitHub Actions to run the build and paste the CI logs back to you if anything fails.

- **LLM instructions:** See `INSTRUCTIONS.md` for all consolidated repo rules.
- **Documentation maintenance rule:** **All `.md` files in the repo (`INSTRUCTIONS.md`, `PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/*.md`) must always be updated and maintained after every section.**
- **Zip rule:** Ship **only new and edited files** in `StintPilot-section<N>.zip`.

## What the owner wants
A personal, single-player Android app that reuses the former DriftMode repo's Xbox Remote Play streaming,
low-latency input loop and UDP telemetry, repurposed from drifting into a driving assist + stint/race strategy engine.

- Tire falloff lap and fuel-out lap predictions from live usage rates and per-game profiles (games differ in tire
  curves and fuel reporting).
- Telemetry-driven assists beyond a crude throttle cut: prevent brake lock; prevent throttle-induced spin-outs;
  detect a spin that has started and is not stopping and adjust throttle; smarter braking/throttle than the games' own aids.
- The owner is fast and normally drives with assists off: assists must feel surgical, non-intrusive, tailored to
  pace, never like training wheels.
- Only meaningful toggles. Selectable modes/profiles (Tire Save, Fuel Save, other practical ones) that change braking
  and throttle behaviour, switchable mid-race from large easy-to-hit cards.
- Strictly single-player, never online. Online/offline state goes in the logs (see `docs/DESIGN_NOTES.md` item 1).
- Log everything to `Downloads/StintPilot/`.
- Build in sections. After each: updated repo ZIP, updated `.md` files, and unit tests. Track done/remaining in chat
  and in `PROGRESS.md`.
- Do not just obey: if something can be engineered better, do it and explain what changed and why.
- Builds and tests run on GitHub Actions (`.github/workflows/build.yml`); the owner brings CI failure logs back to be fixed.

## Game facts used so far
- Forza Data Out: sled block identical across titles; dash block shifted +12 bytes in Horizon (324 bytes, FH6 single fixed 324-byte format); Forza Motorsport 2023 is 331 bytes and adds tire wear (4 floats at 311) and track ordinal at 327. Forza sends no online flag.
- EA F1 (2019–2025+): 29-byte header (`packetFormat` 2023+); Section 7 adds size-gated F1 25 (`packetFormat == 2025` only) parsing for Session (ID 1, 753 B, `networkGame` at byte 154), Lap Data (ID 2, 1285 B, stride 57), Car Status (ID 7, 1239 B, stride 55), and Car Damage (ID 10, 1041 B, stride 46).
- TTS APIs for Voice Bank: Speechify (`/v1/audio/speech`), ElevenLabs (`/v1/text-to-speech/{voice_id}`), OpenAI (`/v1/audio/speech`).

## Stint reset and voice bank (Section 3)
- Prominent manual Reset (`RESET STINT`) for tire falloff and fuel calculators: clears stint baselines and restarts from the current live frame.
- Voice Builder: generates every spoken word/phrase/sentence the app uses (e.g. `"Tire falloff window."` when telemetry shows it).
  TTS provider (Speechify, ElevenLabs, OpenAI) and API key are chosen/entered in the UI at runtime; never needs a rebuild.
- `Build Voice Bank (missing only)` and `Rebuild Voice Bank (all)` buttons; audio saved locally via SAF.
- Bank lives in a user-selected folder, independent of app version/package storage (a v1 bank works in v9).
  On select/load, scan against this version's manifest (`VoiceLines`) and offer to generate only missing lines.
- No drift recorder: this app is not for drifting.
- Label every zip by section: `StintPilot-section<N>.zip` (Sections 1–9 are complete).

## Race HUD (Section 5)
- `RaceHud` (top-left forecast card, top-right single-player switch and Pedal assist toggle, bottom three large mode cards).
- Mode cards write `StintHub.mode`; the confirm switch writes `StintHub.singlePlayerConfirmed` (never persisted, asks for confirmation).
  When the game reports online the switch is locked off.
- All text and urgency colours come from `strategy/HudModel.kt`, which is pure Kotlin and unit tested (`HudModelTest`).
- Legacy drift overlay and hold-wheel/counter-steer/drift-recorder paths are retired; `RaceHud` + `StintControls` run standalone.

## Input priority & zero-lag hardening
- Throttle, brake, steering, and `InputChannel.submitAndPump(...)` always run first on `drift-input` (`THREAD_PRIORITY_URGENT_AUDIO`) with zero allocations, zero locks, zero `SharedPreferences` I/O, and zero audio Binder IPC.
- Voice callouts (`VoicePlayer`) run on a background thread (`stint-voice-audio`) so they never stall `dispatchGenericMotionEvent` on the UI thread, and `CenterClickAudio` runs `AudioTrack` IPC on `stint-click-audio`.

## Section 7 — Latency Gate, F1 Data & Predictive Pedal Assists
- **Data age (`LatencyEstimator`):** Measures pedal echo lag (median of last 8 edge crossings) and clock queue growth (`arrivalMs - gameMs`). Pauses reactive assists above 150 ms with 2 s < 100 ms hysteresis; `HudModel` shows `TELEMETRY LATE x.x s — ASSISTS PAUSED` and `VoiceLines` adds `telemetry_late`.
- **Receiver (`TelemetryReceiver`):** Drains all queued UDP packets per wake before publishing once, filters self-test packets per datagram, uses 64 KB `RECV_BUF_BYTES`, promotes the active probe socket before stopping old primary/other probes 3 s after first external packet, runs at `THREAD_PRIORITY_URGENT_DISPLAY`, and exposes sender/broadcast (`unknown` when indeterminate)/F1 packet-rate stats.
- **Zero-alloc fixes:** `PedalShapingCache` refreshes only on `DriftTuning` change; `StintSessionLog` uses a preallocated 8192-slot ring (`logPacket`) with zero heap allocation on `drift-input`.
- **Predictive assists (`BrakeCeiling`, `GripEnvelope`):** 16-bin speed-indexed brake ceiling (3-packet lock debounce, aero monotone smoothing, persisted in `GameProfileStore`) and 16-bin lateral grip envelope replacing `|accX|/14` with 1.08 deadband.
- **Log v2 & Analyzer:** `log_version=2` columns, `stintpilot_hex_<stamp>.txt` (first 3 packets per F1 ID, 64 KB cap), health/latency/parse events, and `tools/analyze_log.py` latency gate + per-lap table.

## Section 8 — Static Assist Limits, Per-Game Isolation, Rewind, Media Diet, Rumble & Backup
- **8A Static Assist Limits:** Removed `BrakeCeiling` and `GripEnvelope` learning; `assist/AssistLimits.kt` holds static per-game and per-`CarCategory` limits editable in `GameProfileDialog`, with F1 game-time confirmation (`t.timestampMs`), `TrimCause` logging (`log_version=3`, `brake_trim_cause`, `throttle_trim_cause`, 1 Hz `trim_summary`), optional live HUD limit line, and `tools/analyze_log.py` trim breakdown + wheelspin p99 limit suggestion.
- **8B Per-Game Isolation:** Strict isolation keyed by `GameKind` and `CarCategory`; `UNKNOWN` passes through; switching `latest.game` resets `PedalEngine`, `LatencyEstimator`, `AssistController`, `StickShaper`, and trim counters; `analyze_log.py` rejects mixed/unknown games.
- **8C Rewind, Zero-Alloc Receiver & Media Diet:** `ForzaPacket` (`rewindCount`), `StintTracker` (`rewind_detected` keeping fuel/tire history), and `LatencyEstimator` (rewind before 5 s gap rule) handle rewinds without session restarts. `TelemetryReceiver` drains non-blocking via `Selector` + preallocated `ByteBuffer` and skips parsing outside F1 IDs `{0,1,2,6,7,10,13}` after hex capture. `mediaDiet` (default on) enforces 720p, 2 Mbit/s cap, video repair stripping, `NullVideoDecoderFactory`, Opus min + muted audio, level 0/1/2 ladder (15 s pre-drive fallback, 3 s pedal-echo HUD prompt), `video_kbps` in `rx_health`, Wi-Fi check & `wifi_lock` logging, >20 s late-data HUD hint, and 10 s link-health in `analyze_log.py`.
- **8D Controller I/O:** `RumbleOutput` logs `vibratorIds.size`, device name, and `hasVibrator`; `RumbleMixer` translates trigger rumble to 20–120 ms (default 30 ms) pulses and builds one combined waveform per motor (0..255); `DriftSettings` persists body/trigger toggles, strengths, pulse width, mirror, and stick inversions (`invertLeftX/Y`, `invertRightX/Y`) applied before `PedalEngine`, steering assist, and `submitAndPump` (post-inversion `pad_lx` logged).
- **8E Backup, Restore & Reset:** Pure-Kotlin `ProfileBackup` JSON envelope (`format: "stintpilot-backup"`, `schema: 1`) with SAF export/import (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`), preview + per-section Replace/Merge, 5-slot automatic backups in app storage, and confirmation-gated reset buttons, all off `drift-input` using temp-file-then-rename.
- **Section 8 Fixes:** `PeerManager`/`NullVideoDecoder` lifecycle & disposal safety for Media Diet, `LatencyEstimator` 125 ms/s sim-clock drift + steady-stream hitch recovery, and 2-column `GameProfileDialog` selector + `+ New` preset button in `StintControls`.

## Section 9 — Surgical Pedal Engine & Drift Steering Removal (Back to Original Intent)
- **Proportional F1 brake modulation (`PedalEngine.tickF1`):** Replaced the blunt flat 50% lock chop with wheel-speed-depth-proportional relief (`0.25..1.0` based on how far below `lockWheelSpeedRatio` the wheel dropped) and faster `8.0/s` release (`AssistLimits.F1_DEFAULT`).
- **F1 trail-braking & understeer awareness:** Enabled `trailBraking` and `understeerDetected` in `tickF1` using F1 MotionEx `slipFL..RR`, `accX`, and `steer`, applying surgical `BRAKE_UNDERSTEER` (5%–18% bleed) and `THR_UNDERSTEER` (5%–22% lift) trims on front washout.
- **Proportional F1 spin catch:** Replaced the binary 60% F1 spin-catch throttle cut with severity-scaled cuts (`0.25..1.0` based on `beta` excess + `betaDot`) and faster straight-line throttle recovery (`14.0/s`).
- **Load-aware `Tire Save` (no straight-line training wheels):** `TIRE_SAVE` no longer caps clean straight-line throttle at 96% (allows `1.00f` on straights, keeping `0.96f` in corners/traction zones) and blends `brakePeakMult` toward `1.00f` above `55 m/s` on high-downforce `FORMULA`/`PROTOTYPE` cars.
- **Drift steering retired from runtime:** Removed `AssistController`, `StickShaper`, and the `Steering Assist` UI toggle from `DriftInputLoop.kt` and `StintControls.kt` so steering is 100% raw passthrough after stick inversion.

## Section 10 & Section 11 — Strategy v2, Tunables, Logging v4, Full-Screen Settings & Auto-Shift
- **Section 10A–10E:** Full F1 25 packet fields + `F1Reference` tables; `TyreSetModel` (wet reset, damped calibration, fuel-corrected cliff detection), `RacePlan`/`StintPlanner`, `TargetModeController` (with freeze), `MarkerStore` + `ConditionSchedule`, `FuelSaveController` (per-track braking map + speed-ranked lift-and-coast), `PedalEngine` exit/brake/steer shaping (no 0.88 Fuel Save cap), and `ModeMultiplierLearner` (sliding window, lap 1 skipped, `Float.NaN` for unmeasured).
- **Section 10F–10H:** `StintSessionLog` v4 (compressed multi-part `.csv.gz`, lazy raw/hex capture, storage-guard shedding), `StorageHome` 3-tier SAF/MediaStore/AppFiles manager, `tools/analyze_batch.py`, `TunablesRegistry` + `TuningJsonCodec`, full-screen `SettingsScreen`, `BackupRestorePanel` (schema v2, v1->v2 migration, Replace/Merge, Undo), `PhoneHealthMonitor`, and `RaceCheckpoint` resume.
- **Section 11A–11H:** `ShiftLearner` + `AutoShifter` (power-crossover upshifter, manual always wins, 5-phase Forza clutch macro + `ClutchTimelineWidget`, 11G Self-Audit), `BindTable` + `PhysicalPad` learn + `ControlsScreen`, and `PeerManager.setStreamAudioMuted`.
