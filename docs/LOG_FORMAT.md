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

## v4 Additions (Section 10F & Section 11F)
- **Folder layout:** `Downloads/StintPilot/runs/<run_id>/` (3-tier fallback via `StorageHome`).
- **Compressed multi-part CSV:** `stintpilot_packets_<stamp>_part<N>.csv.gz` (rotated every `log.csv_part_minutes`, default 30 min).
- **New v4 CSV columns:** `run_id`, `session_uid`, `build_version`, `device_id`, `fc_mode_level`, `weather`, `track_temp_c`, `air_temp_c`, `total_laps`, `track_len_m`, `session_type`, `formula`, `session_time_left_s`, `pit_speed_limit`, `safety_car`, `session_length_raw`, `fuel_mix`, `fuel_cap_kg`, `max_gears`, `visual_compound`, `power_ice_w`, `power_mguk_w`, `ers_store_j`, `ers_deploy`, `ers_harv_mguk_j`, `ers_harv_mguh_j`, `ers_dep_lap_j`, `drs_allowed`, `drs_active`, `rev_lights_pct`, `engine_temp_c`, `brk_temp_*`, `tyre_in_temp_*`, `tyre_p_*`, `lap_dist_m`, `s1_ms`, `s2_ms`, `delta_front_s`, `delta_leader_s`, `delta_behind_s`, `sector`, `penalties_s`, `warnings`, `gb_dmg`, `eng_dmg`, `mguh_wear`, `es_wear`, `ce_wear`, `ice_wear`, `mguk_wear`, `tc_wear`, `eng_blown`, `eng_seized`, `tyre_set_idx`, `tyre_set_life`.
- **Lazy raw & hex capture:** `stintpilot_raw_<stamp>.bin.gz` and `stintpilot_hex_<stamp>.txt` are opened lazily only when packets are written (zero 0-byte files).
- **v4 events:** `marker ...`, `shift_upshift ...`, `shift_manual ...`, `shift_clutch ...`, `shift_audit ...`, `fuel_save ...`, `phone_health ...`.
- **Batch analysis:** `python tools/analyze_batch.py <exports_or_runs_dir>` merges multi-part `.csv.gz` by `run_id`, excludes marker/special laps, and prints aggregated tables by compound, race length, mode/level, weather, coast decel, 11F/11G shift report, and soak health.
