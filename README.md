# StintPilot

Personal, **single-player-only** Android app for Xbox racing games. It reuses the low-latency Xbox Remote Play
bridge, 125/250 Hz input loop and UDP "Data Out" telemetry receiver from the former DriftMode app, and turns
them into a stint / race-strategy engine plus a surgical driving assist for fast drivers who normally play
with assists off.

Status and plan: see **PROGRESS.md**. Engine details: **docs/STRATEGY_ENGINE.md**. Design decisions and
what changed versus the original request: **docs/DESIGN_NOTES.md**.

## What exists today (Sections 1-2)
- Renamed from DriftMode (package `com.stintpilot`, app name StintPilot, logs to `Downloads/StintPilot/`).
- Telemetry parser reads fuel, lap number, distance, lap times, tire wear (Forza Motorsport 2023), tire slip
  ratio, wheel speeds, combined slip, RPM, tire temps, power/torque, position and track.
- `strategy/` engine: per-game profiles, lap-by-lap stint tracker, tire-cliff lap and fuel-out lap predictions,
  Push / Tire Save / Fuel Save what-ifs, and a single-player session guard. Unit tested.
- Always-on session log in `Downloads/StintPilot/` (see docs/LOG_FORMAT.md) and a 10 Hz forecast hand-off (`StintHub`). Still no UI for the forecast (Section 5).
- All DriftMode drift features still work unchanged until they are retired in Section 6.

## Building
GitHub Actions (`.github/workflows/build.yml`): native host tests, JVM unit tests, debug APK
(artifact `stintpilot-debug-apk`). Bring any failure log back and it gets fixed.

## Game setup (Forza)
Settings > HUD and Gameplay > Data Out **On**, IP = the phone's Wi-Fi IP, port = the app's port (default 20440,
never 5200 to 5300). Details in `docs/legacy-driftmode/UDP_FIX_NOTES.md`.
