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

## Remaining
- [ ] **Section 2 - Stint data path and logging**: publish forecast snapshots to the UI thread, always-on session
      log in `Downloads/StintPilot/` (every packet field, every forecast, every setting change, session guard
      state, online flag), per-lap summary CSV, F1 status/damage/lap/session packets (needs a hex sample)
- [ ] **Section 3 - Pedal engine**: brake-lock prevention from slip ratio + wheel speed, throttle traction from
      rear slip / combined slip / yaw, spin detection and throttle management, trail-brake aware, steering
      telemetry used to spot understeer
- [ ] **Section 4 - Modes and profiles**: Tire Save / Fuel Save shaping of brake peak and throttle ramp, per-game
      profile storage, learned mode multipliers
- [ ] **Section 5 - UI**: race HUD, large mid-race mode cards, minimal toggles, forecast card, single-player confirm
- [ ] **Section 6 - Retire drift code and tune from logs**: remove hold-wheel/counter-steer paths, CI hardening

## Needs your input / real data
- A log or hex dump from Forza Motorsport with tires worn, to confirm the wear scale (0 = new, 1 = worn assumed)
- Which games you want first (Forza Motorsport and F1 are the ones with wear + fuel)
