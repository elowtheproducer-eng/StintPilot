# Session log format (log_version=1)

Folder: `Downloads/StintPilot/`. Two files per session, same timestamp:

- `stintpilot_packets_<stamp>.csv`: one row per accepted telemetry packet. Columns are defined by
  `StintSessionLog.PACKET_HEADER`. Groups: time and sequence, game/lap/distance/lap times, speed/rpm/gear and the
  game's own pedal and steer values, fuel %, wear (FL FR RL RR, 0..1), tire slip ratio, wheel speed, combined
  slip, slip angle, tire temp, velocity/yaw rate/accel, power/torque, car and track ordinals, packet length,
  the pad's left stick X and triggers, the button mask, whether the tick was sent to the Xbox, and the live
  forecast (mode, fuel-out lap, tire cliff lap, limiter, pit-by lap, confidence).
- `stintpilot_events_<stamp>.log`: `#` header lines (device, version, session guard), then `<wall_ms> <text>` lines:
  `lap_done` (includes `wear_delta_pct`), `refuel detected`, `new tires detected`, `session restart detected`,
  `manual stint reset`, `profile reloaded game=...`, `learned_mult game=... mode=... fuel_mult=... wear_mult=...`,
  `mode=`, `settings {json}`, `session_guard ...`, and a final `log closing packets_written=N packets_dropped=M`.

`packets_dropped` should be 0. A non-zero value means the writer fell behind and rows are missing.
Online/offline: logged as `game_net=` inside `session_guard` (Forza: always "not reported").

Section 5 adds no new log lines. HUD actions show up through existing events: mode card taps appear as `mode=<NAME>`,
the single-player switch as a changed `session_guard ...` line, and the Pedal assist toggle as a `settings {json}` line
(`pedalAssistEnabled`).

`StintSessionLog.event(...)` is strictly non-blocking (`queue.offer` with no wait) so log backpressure can never delay throttle, brake, or steering packets.

Analyze recorded sessions with `python tools/analyze_log.py stintpilot_packets_<stamp>.csv [stintpilot_events_<stamp>.log]`.
