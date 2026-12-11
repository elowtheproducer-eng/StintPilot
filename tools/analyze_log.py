#!/usr/bin/env python3
"""StintPilot session log analyser & tuner (supports log_version=1 and log_version=2).

Usage:
    python tools/analyze_log.py stintpilot_packets_XXXX.csv [stintpilot_events_XXXX.log]

Reads the always-on session logs from Downloads/StintPilot/ and prints:
- Latency & data-age gate summary (warns and skips assist on/off comparison if >10% of session >150 ms)
- Session summary (duration, game, Xbox send rate, event log highlights)
- Per-lap table: lap time, % throttle trimmed, % brake capped, lock %, fuel used, wear delta, assist on/off
- Assist ON vs OFF comparison (when latency is healthy and both states appear)
- Strategy mode breakdown, pedal & slip diagnostics, and suggested GameProfile overrides
"""
import sys
import numpy as np
import pandas as pd


def parse_events(path: str):
    lines = []
    with open(path, "r", encoding="utf-8", errors="replace") as f:
        for raw in f:
            raw = raw.strip()
            if not raw or raw.startswith("#"):
                continue
            lines.append(raw)
    return lines


def assign_laps(df: pd.DataFrame) -> pd.Series:
    """Uses `lap` column when it varies; falls back to ~4000m distance buckets for v1 logs without lap."""
    if "lap" in df.columns and df["lap"].nunique() > 1:
        return df["lap"].astype(int)
    if "dist_m" in df.columns and df["dist_m"].max() > 500:
        return (df["dist_m"] // 4000.0).astype(int) + 1
    return df["lap"].astype(int) if "lap" in df.columns else pd.Series(1, index=df.index)


def main():
    if len(sys.argv) < 2:
        print("Usage: python tools/analyze_log.py stintpilot_packets_XXXX.csv [stintpilot_events_XXXX.log]")
        sys.exit(1)

    pkt_path = sys.argv[1]
    ev_path = sys.argv[2] if len(sys.argv) > 2 else None

    d = pd.read_csv(pkt_path)
    if len(d) == 0:
        print("Empty packet log.")
        return

    d["t_s"] = (d["mono_ms"] - d["mono_ms"].iloc[0]) / 1000.0
    dur = float(d["t_s"].iloc[-1])
    active = d[d["race_on"] == 1].copy()

    # ---- 1. Latency & Data Age Report (always first) ----
    print("== Telemetry Latency & Data Age ==")
    late_session = False
    if "latency_ms" in d.columns:
        known = d[d["latency_ms"] >= 0]
        if len(known) > 0:
            med_lat = float(known["latency_ms"].median())
            p95_lat = float(known["latency_ms"].quantile(0.95))
            late_frac = float((known["latency_ms"] > 150).mean())
            print(f"  Latency median={med_lat:.0f} ms  p95={p95_lat:.0f} ms  >150ms={100.0 * late_frac:.1f}%")
            if "queue_growth_ms" in d.columns:
                print(f"  Queue growth max={int(d['queue_growth_ms'].max())} ms")
            if "data_age_ok" in d.columns:
                paused_pct = 100.0 * (1.0 - float(d["data_age_ok"].mean()))
                print(f"  Assists paused (data_age_ok=0): {paused_pct:.1f}%")
            if late_frac > 0.10:
                late_session = True
                print("  WARNING: Latency exceeded 150 ms for >10% of the session; skipping assist ON/OFF comparison.")
        else:
            print("  Latency: unknown (-1 across session; no pedal edge matched)")
    else:
        print("  Latency columns not present (log_version=1).")

    # ---- 2. Session Summary ----
    sent_pct = 100.0 * d["sent_to_xbox"].mean() if "sent_to_xbox" in d.columns else 0.0
    games = d["game"].unique().tolist()
    print("\n== Session Summary ==")
    print(f"  Rows: {len(d)}  Active (race_on=1): {len(active)}  Duration: {dur:.1f}s ({dur/60:.1f} min)")
    print(f"  Game IDs: {games}  Packet-sent ticks (sent_to_xbox): {sent_pct:.1f}%")

    if ev_path:
        ev_lines = parse_events(ev_path)
        print(f"\n== Events ({len(ev_lines)} lines) ==")
        interesting = (
            "lap_done", "mode=", "learned_mult", "refuel", "new tires", "log closing",
            "session_guard", "latency_state", "f1_parse_check", "brake_ceiling_update",
            "input_health", "rx_health"
        )
        for line in ev_lines:
            if any(k in line for k in interesting):
                print(" ", line)

    if len(active) == 0:
        print("\nNo active race_on=1 packets recorded.")
        return

    # ---- 3. Per-Lap Table ----
    wear_cols = ["wear_fl", "wear_fr", "wear_rl", "wear_rr"]
    active["worst_wear"] = active[wear_cols].max(axis=1)
    active["lap_key"] = assign_laps(active)
    min_ratio_all = active[["ratio_fl", "ratio_fr", "ratio_rl", "ratio_rr"]].min(axis=1)
    active["is_lock"] = (active["speed_ms"] > 5.0) & (min_ratio_all < -0.15)
    if "brake_cap" in active.columns:
        active["is_brake_capped"] = (active["brake_trimmed"] == 1) | (active["brake_cap"] < 0.999)
    elif "brake_trimmed" in active.columns:
        active["is_brake_capped"] = active["brake_trimmed"] == 1
    else:
        active["is_brake_capped"] = False

    print("\n== Per-Lap Summary ==")
    print("  Lap   Time(s)  ThrTrim%  BrkCap%   Lock%  FuelUsed%  WearDelta  Assist")
    fuel_burns = []
    wear_deltas = []
    for lap, sub in active.groupby("lap_key", sort=True):
        if len(sub) < 10:
            continue
        lap_time = float(sub["t_s"].iloc[-1] - sub["t_s"].iloc[0])
        if "cur_lap_s" in sub.columns and sub["cur_lap_s"].max() > 1.0:
            lap_time = max(lap_time, float(sub["cur_lap_s"].max()))
        thr_trim_pct = 100.0 * float(sub["throttle_trimmed"].mean()) if "throttle_trimmed" in sub.columns else 0.0
        brk_cap_pct = 100.0 * float(sub["is_brake_capped"].mean())
        lock_pct = 100.0 * float(sub["is_lock"].mean())
        f_burn = max(0.0, float(sub["fuel_pct"].iloc[0]) - float(sub["fuel_pct"].iloc[-1]))
        w_delta = max(0.0, float(sub["worst_wear"].iloc[-1]) - float(sub["worst_wear"].iloc[0]))
        if f_burn > 0.05:
            fuel_burns.append(f_burn)
        if w_delta > 0.001:
            wear_deltas.append(w_delta)
        if "assist_enabled" in sub.columns:
            a_mean = float(sub["assist_enabled"].mean())
            assist_str = "ON" if a_mean > 0.9 else ("OFF" if a_mean < 0.1 else "MIX")
        else:
            assist_str = "-"
        print(
            f"  {int(lap):3d}   {lap_time:7.1f}  {thr_trim_pct:7.1f}%  {brk_cap_pct:6.1f}%  {lock_pct:5.1f}%  "
            f"{f_burn:8.2f}%  {w_delta:9.3f}  {assist_str}"
        )

    # ---- 4. Assist ON vs OFF Comparison (skipped if latency > 150ms for >10% of session) ----
    if not late_session and "assist_enabled" in active.columns and active["assist_enabled"].nunique() > 1:
        print("\n== Assist ON vs OFF Comparison ==")
        for state, grp in active.groupby("assist_enabled"):
            label = "ON " if state == 1 else "OFF"
            thr_trim = 100.0 * float(grp["throttle_trimmed"].mean()) if "throttle_trimmed" in grp.columns else 0.0
            brk_cap = 100.0 * float(grp["is_brake_capped"].mean())
            lock = 100.0 * float(grp["is_lock"].mean())
            print(f"  Assist {label}: pkts={len(grp):6d}  thr_trim={thr_trim:5.1f}%  brk_cap={brk_cap:5.1f}%  lock={lock:5.1f}%")

    # ---- 5. Mode breakdown ----
    if "fc_mode" in active.columns:
        print("\n== Strategy Mode Breakdown ==")
        counts = active["fc_mode"].value_counts()
        for mode, cnt in counts.items():
            pct = 100.0 * cnt / len(active)
            print(f"  {mode:10s}: {cnt:6d} pkts ({pct:5.1f}%)")

    # ---- 6. Pedal & Slip Diagnostics ----
    print("\n== Pedal & Slip Diagnostics ==")
    moving = active[active["speed_ms"] > 5.0]
    if len(moving) > 0:
        min_ratio = moving[["ratio_fl", "ratio_fr", "ratio_rl", "ratio_rr"]].min(axis=1)
        rear_slip = moving[["ratio_rl", "ratio_rr"]].max(axis=1)
        lock_pkts = int((min_ratio < -0.15).sum())
        spin_pkts = int((rear_slip > 0.12).sum())
        braking = moving[moving["pad_lt"] > 0.05]
        throttle = moving[moving["pad_rt"] > 0.05]
        print(f"  Moving packets (>5 m/s): {len(moving)}")
        print(f"  Brake-lock events (slip ratio < -0.15): {lock_pkts} ({100.0 * lock_pkts / len(moving):.2f}%)")
        print(f"  Rear-spin events  (slip ratio > +0.12): {spin_pkts} ({100.0 * spin_pkts / len(moving):.2f}%)")
        if len(braking) > 0:
            print(f"  Avg brake while braking: pad_lt={braking['pad_lt'].mean():.3f}  game_brake={braking['game_brake'].mean()/255:.3f}")
        if len(throttle) > 0:
            print(f"  Avg throttle while on gas: pad_rt={throttle['pad_rt'].mean():.3f}  game_accel={throttle['game_accel'].mean()/255:.3f}")

    # ---- 7. Tuning suggestions ----
    print("\n== Suggested Profile Tuning ==")
    if fuel_burns:
        med_burn_frac = float(np.median(fuel_burns)) / 100.0
        rec_reserve = round(min(0.25, max(0.02, med_burn_frac * 0.5)), 2)
        print(f"  Median fuel burn/lap: {med_burn_frac*100:.2f}% -> suggested fuelReserve: {rec_reserve:.2f}")
    else:
        print("  Not enough fuel burn data to suggest fuelReserve.")

    if wear_deltas:
        med_wear = float(np.median(wear_deltas))
        print(f"  Median worst-tire wear/lap: {med_wear:.4f}")
    else:
        print("  No tire wear progression observed (wear scale may be 0 or unsupported in this title).")


if __name__ == "__main__":
    main()
