# Session log format (log_version=3)

Folder: `Downloads/StintPilot/`. Up to three files per session, same timestamp:

- `stintpilot_packets_<stamp>.csv`: one row per accepted telemetry packet. Columns are defined by
  `StintSessionLog.PACKET_HEADER`.
  - **v1 groups:** time and sequence (`wall_ms`, `mono_ms`, `seq`), game/lap/distance/lap times/position,
    speed/rpm/gear and the game's own pedal/steer values, fuel %, wear (`FL FR RL RR`), tire slip ratio,
    wheel speed, combined slip, slip angle, tire temp, velocity/yaw rate/accel, power/torque, car and track
    ordinals, packet length, pad inputs (`pad_lx`, `pad_lt`, `pad_rt`, `pad_buttons`), assist outputs
    (`out_lx`, `out_lt`, `out_rt`, `out_buttons`, trim/spin/understeer/trail/steer flags), `sent_to_xbox`
    (**"this tick sent a packet"**, not a link-health metric), and the live forecast (`fc_*`).
  - **v2 additions (Section 7G):** `game_time_ms`, `frame_id`, `latency_ms`, `queue_growth_ms`,
    `data_age_ok`, `assist_enabled` (SessionGuard allowed AND `pedalAssistEnabled`), `brake_cap`,
    `pit_status`, `pit_stops`, `tyre_age`, `tyre_compound`, `game_fuel_laps`.
  - **v3 additions (Section 8):** `brake_trim_cause`, `throttle_trim_cause` (`TrimCause` codes); `pad_lx` now records the post-inversion left-stick X value.
- `stintpilot_events_<stamp>.log`: `#` header lines (device, `log_version=3`, session guard), then `<wall_ms> <text>` lines:
  - `lap_done` (includes `wear_delta_pct`), `refuel detected`, `new tires detected`, `session restart detected`,
    `manual stint reset`, `profile reloaded game=...`, `learned_mult ...`, `mode=`, `settings {json}`, `session_guard ...`
  - **v2 events:** `latency_state paused=0|1 latency_ms=... growth_ms=...`, `f1_parse_check issue_mask=... len=...`
    (rate-limited once per packet ID), `brake_ceiling_update ...` (rate-limited), `input_health ticks=... sends=... max_gap_ms=...`
    (1 Hz), `rx_health pps=... max_drain=... sender=... broadcast=yes|no|unknown` (1 Hz), and final
    `log closing packets_written=N packets_dropped=M`.
  - **v3 events (Section 8):** `trim_summary <cause>=<count>...` (1 Hz), `rewind_detected ...`, `wifi_lock held=true|false`, and `video_kbps=<N>` appended to `rx_health`.
- `stintpilot_hex_<stamp>.txt`: raw hex dump of the first 3 F1 packets per packet ID (`0..15`), capped at 64 KB.

`packets_dropped` should be 0. A non-zero value means the writer fell behind and rows are missing.
`StintSessionLog.logPacket(...)` and `event(...)` use preallocated rings and never block or allocate on `drift-input`.

Analyze recorded sessions (v1, v2, and v3) with `python tools/analyze_log.py stintpilot_packets_<stamp>.csv [stintpilot_events_<stamp>.log]`.
`analyze_log.py` reports telemetry latency first (skipping the assist on/off comparison with a warning if
`latency_ms > 150` for more than 10% of the session), followed by a per-lap summary table.

Section 8 analyzer additions: rejects mixed or unknown-game logs, prints per-lap trim cause counts and wheelspin p99 limit suggestion (>= 500 moving rows), and reports 10 s link-health windows (`rows/s`, p99 gap, offset growth, echo lag, `data_age_ok` share) excluding rewind windows.

Note: In F1 25 race-start logs where simulation time advances at ~54 fps (~90 ms/s slower than wall clock), `queue_growth_ms` now tracks simulation-clock drift up to 125 ms/s and re-anchors after 2 s of steady live packets.

Section 9 note: F1 logs (`game=3`) can now emit `BRAKE_UNDERSTEER` (4) and `THR_UNDERSTEER` (8) in `brake_trim_cause` / `throttle_trim_cause` when F1 `slipFL..RR` telemetry shows front washout.
