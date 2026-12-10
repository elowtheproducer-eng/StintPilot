# StintPilot progress

Updated after every section. Each section ships: updated ZIP, updated .md files, a state that builds.

## Done
### Section 1 - Foundation and stint engine (this zip)
- [x] Rename DriftMode to StintPilot (package, manifest, theme, JNI class path, CI artifact, log folder)
- [x] Legacy DriftMode docs moved to `docs/legacy-driftmode/`
- [x] Telemetry model + parser extended (fuel, lap, distance, lap times, tire wear, slip ratio, wheel speed,
      combined slip, rpm, temps, power, torque, position, track, game kind); old 21 packet tests still pass
- [x] `strategy/GameProfile` (Forza Motorsport, Forza Horizon, F1, generic) with per-game wear scale, cliff and curve prior
- [x] `strategy/StintTracker`: clean-lap detection, fuel burn EWMA, quadratic tire wear fit, live re-anchoring,
      tire-cliff lap / fuel-out lap / pit-by lap, mode what-ifs, pit-stop and restart handling
- [x] `strategy/SessionGuard`: single-player interlock
- [x] 12 new unit tests (verified locally with kotlinc 2.1.0; Android/Gradle parts verified only by CI)
- [x] Tracker wired into `DriftInputLoop` (4 lines)

### Section 2 - Data path and always-on logging (this zip)
- [x] `StintHub`: immutable forecast snapshot published at 10 Hz, selected mode, single-player confirm flag, game net flag
- [x] `StintSessionLog`: always-on packet CSV (every parsed field, pad inputs, live forecast) + events log
      (laps, refuel / new tires / restart, mode and settings changes, session guard state, closing counts)
- [x] `StintTracker` listener (lap summaries and pit/restart events)
- [x] `util/StintLogSink`: opens both files in `Downloads/StintPilot/` (falls back to app files dir)
- [x] Wired in `DriftActivity` (opens on screen start, closes on leave) and `DriftInputLoop`
- [x] 4 new unit tests (16 strategy tests total pass locally)
- [ ] DEFERRED: F1 status/damage/lap/session packets (needs a real hex sample, offsets not guessed)
- [x] `PROJECT_BRIEF.md` added so the zip alone is enough to continue

## Remaining
- [ ] **Section 3 - Pedal engine** (next): brake-lock prevention from slip ratio + wheel speed, throttle traction from
      rear slip / combined slip / yaw, spin detection and throttle management, trail-brake aware, steering
      telemetry used to spot understeer
- [ ] **Section 4 - Modes and profiles**: Tire Save / Fuel Save shaping of brake peak and throttle ramp, per-game
      profile storage, learned mode multipliers
- [ ] **Section 5 - UI**: race HUD, large mid-race mode cards, minimal toggles, forecast card, single-player confirm
- [ ] **Section 6 - Retire drift code and tune from logs**: remove hold-wheel/counter-steer paths, CI hardening

## Needs your input / real data
- A log or hex dump from Forza Motorsport with tires worn, to confirm the wear scale (0 = new, 1 = worn assumed)
- Which games you want first (Forza Motorsport and F1 are the ones with wear + fuel)
