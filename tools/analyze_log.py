#!/usr/bin/env python3
"""StintPilot session log analyser & tuner (supports log_version=1, 2, 3, and 4; .csv and .csv.gz).

Usage:
    python tools/analyze_log.py stintpilot_packets_XXXX.csv[.gz] [stintpilot_events_XXXX.log] [--laps START-END]
    python tools/analyze_log.py path/to/run_folder_or_export.zip [--laps START-END]
"""
import argparse
import glob
import io
import os
import sys
import zipfile
import numpy as np
import pandas as pd

GAME_NAMES = {
    0: "UNKNOWN",
    1: "FORZA_HORIZON",
    2: "FORZA_MOTORSPORT",
    3: "F1",
    4: "DIRT",
}

TRIM_CAUSES = {
    0: "NONE",
    1: "BRK_MAX",
    2: "BRK_LOCK",
    3: "BRK_SPIN",
    4: "BRK_UNDER",
    5: "THR_WS",
    6: "THR_LAT",
    7: "THR_SPIN",
    8: "THR_UNDER",
    9: "LATE_DATA",
}


def load_run_inputs(path: str, events_arg: str = None):
    """Loads packet DataFrame (merging multi-part CSV/CSV.GZ if given a folder or zip) and event lines."""
    ev_lines = []
    if os.path.isdir(path):
        part_files = sorted(glob.glob(os.path.join(path, "stintpilot_packets_*.csv*")))
        dfs = [pd.read_csv(p, compression="infer") for p in part_files]
        d = pd.concat(dfs, ignore_index=True) if dfs else pd.DataFrame()
        ev_files = sorted(glob.glob(os.path.join(path, "stintpilot_events_*.log")))
        for ef in ev_files:
            ev_lines.extend(parse_events(ef))
        return d, ev_lines

    if zipfile.is_zipfile(path):
        dfs = []
        with zipfile.ZipFile(path, "r") as zf:
            names = sorted(zf.namelist())
            for name in names:
                base = os.path.basename(name)
                if base.startswith("stintpilot_packets_") and (base.endswith(".csv") or base.endswith(".csv.gz")):
                    comp = "gzip" if base.endswith(".gz") else None
                    with zf.open(name) as f:
                        dfs.append(pd.read_csv(io.BytesIO(f.read()), compression=comp))
                elif base.startswith("stintpilot_events_") and base.endswith(".log"):
                    with zf.open(name) as f:
                        for raw in io.TextIOWrapper(f, encoding="utf-8", errors="replace"):
                            s = raw.strip()
                            if s and not s.startswith("#"):
                                ev_lines.append(s)
        d = pd.concat(dfs, ignore_index=True) if dfs else pd.DataFrame()
        return d, ev_lines

    d = pd.read_csv(path, compression="infer")
    if events_arg:
        ev_lines = parse_events(events_arg)
    return d, ev_lines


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


def print_link_health(d: pd.DataFrame):
    print("\n== Link Health (10s windows) ==")
    if "mono_ms" not in d.columns or len(d) < 2:
        print("  Insufficient data for link health.")
        return
    t0 = float(d["mono_ms"].iloc[0])
    w_sec = ((d["mono_ms"] - t0) // 10000).astype(int)
    has_gt = "game_time_ms" in d.columns and "wall_ms" in d.columns
    first_healthy_rps = None
    print("  Win(s)   Rows/s  p99Gap(ms)  OffsetChg(ms)  EchoMed(ms)  AgeOK%  Flags")
    for w, grp in d.groupby(w_sec, sort=True):
        if len(grp) < 2:
            continue
        span_s = max(0.1, float(grp["mono_ms"].iloc[-1] - grp["mono_ms"].iloc[0]) / 1000.0)
        rps = len(grp) / span_s
        gaps = grp["mono_ms"].diff().dropna()
        p99_gap = float(gaps.quantile(0.99)) if len(gaps) > 0 else 0.0

        rewind_in_win = False
        offset_chg = 0.0
        if has_gt:
            gt = grp["game_time_ms"].astype(float)
            gt_diff = gt.diff().fillna(0.0)
            if (gt_diff < -1000.0).any():
                rewind_in_win = True
            else:
                valid_gt = grp[gt > 0]
                if len(valid_gt) >= 2:
                    offsets = valid_gt["wall_ms"].astype(float) - valid_gt["game_time_ms"].astype(float)
                    offset_chg = float(offsets.iloc[-1] - offsets.iloc[0])

        echo_med = -1.0
        if "latency_ms" in grp.columns:
            known = grp[grp["latency_ms"] >= 0]["latency_ms"]
            if len(known) > 0:
                echo_med = float(known.median())

        age_ok_pct = 100.0 * float(grp["data_age_ok"].mean()) if "data_age_ok" in grp.columns else 100.0
        if first_healthy_rps is None and age_ok_pct >= 90.0:
            first_healthy_rps = rps

        flags = []
        if rewind_in_win:
            flags.append("REWIND")
        if first_healthy_rps is not None and rps < 0.75 * first_healthy_rps:
            flags.append("RPS_DROP>25%")
        if not rewind_in_win and offset_chg > 500.0:
            flags.append("OFFSET_GROW>500ms")

        echo_str = f"{echo_med:10.0f}" if echo_med >= 0 else "         -"
        off_str = "       REWIND" if rewind_in_win else f"{offset_chg:13.0f}"
        print(f"  {int(w)*10:4d}s  {rps:7.1f}  {p99_gap:10.1f}  {off_str}  {echo_str}  {age_ok_pct:5.1f}%  {','.join(flags)}")


def main():
    parser = argparse.ArgumentParser(description="StintPilot session log analyser (v1-v4)")
    parser.add_argument("packet_csv", help="Path to stintpilot_packets_*.csv[.gz], run folder, or export .zip")
    parser.add_argument("events_log", nargs="?", default=None, help="Optional path to stintpilot_events_*.log")
    parser.add_argument("--laps", default=None, help="Optional lap range START-END for limit suggestions")
    args = parser.parse_args()

    d, ev_lines = load_run_inputs(args.packet_csv, args.events_log)
    if len(d) == 0:
        print("Empty packet log.")
        return

    # ---- 0. Game Identity Validation (Section 8B) ----
    if "game" not in d.columns:
        print("ERROR: Missing 'game' column in packet log. Rejecting analysis.")
        sys.exit(2)
    games = sorted(d["game"].dropna().astype(int).unique().tolist())
    if len(games) != 1 or games[0] not in (1, 2, 3, 4):
        print(f"ERROR: Mixed or unknown game IDs in log: {games}. Each log must contain exactly one known game.")
        sys.exit(2)
    game_id = games[0]
    game_name = GAME_NAMES.get(game_id, f"GAME_{game_id}")

    d["t_s"] = (d["mono_ms"] - d["mono_ms"].iloc[0]) / 1000.0
    dur = float(d["t_s"].iloc[-1])
    active = d[d["race_on"] == 1].copy()

    # ---- 1. Latency & Data Age Report ----
    print(f"== Telemetry Latency & Data Age ({game_name}) ==")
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

    print_link_health(d)

    # ---- 2. Session Summary ----
    sent_pct = 100.0 * d["sent_to_xbox"].mean() if "sent_to_xbox" in d.columns else 0.0
    run_id_str = str(d["run_id"].iloc[0]) if "run_id" in d.columns and len(d) > 0 else "-"
    print("\n== Session Summary ==")
    print(f"  Run ID: {run_id_str}  Rows: {len(d)}  Active (race_on=1): {len(active)}  Duration: {dur:.1f}s ({dur/60:.1f} min)")
    print(f"  Game: {game_name} ({game_id})  Packet-sent ticks (sent_to_xbox): {sent_pct:.1f}%")

    if ev_lines:
        print(f"\n== Events ({len(ev_lines)} lines) ==")
        interesting = (
            "lap_done", "mode=", "learned_mult", "refuel", "new tires", "log closing",
            "session_guard", "latency_state", "f1_parse_check", "trim_summary",
            "rewind_detected", "input_health", "rx_health", "wifi_lock",
            "shift_", "marker", "phone_health", "fuel_save"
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

    has_causes = "brake_trim_cause" in active.columns and "throttle_trim_cause" in active.columns

    print("\n== Per-Lap Summary ==")
    hdr = "  Lap   Time(s)  ThrTrim%  BrkCap%   Lock%  FuelUsed%  WearDelta  Assist"
    if has_causes:
        hdr += "  BrkMax% BrkLock% ThrWS% ThrLat% ThrSpin% Late%"
    print(hdr)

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
        line = (
            f"  {int(lap):3d}   {lap_time:7.1f}  {thr_trim_pct:7.1f}%  {brk_cap_pct:6.1f}%  {lock_pct:5.1f}%  "
            f"{f_burn:8.2f}%  {w_delta:9.3f}  {assist_str:6s}"
        )
        if has_causes:
            bc = sub["brake_trim_cause"]
            tc = sub["throttle_trim_cause"]
            b_max = 100.0 * float((bc == 1).mean())
            b_lock = 100.0 * float((bc == 2).mean())
            t_ws = 100.0 * float((tc == 5).mean())
            t_lat = 100.0 * float((tc == 6).mean())
            t_spin = 100.0 * float((tc == 7).mean())
            late_c = 100.0 * float(((bc == 9) | (tc == 9)).mean())
            line += f"  {b_max:6.1f}% {b_lock:7.1f}% {t_ws:5.1f}% {t_lat:6.1f}% {t_spin:7.1f}% {late_c:4.1f}%"
        print(line)

    # ---- 4. Assist ON vs OFF Comparison ----
    if not late_session and "assist_enabled" in active.columns and active["assist_enabled"].nunique() > 1:
        print("\n== Assist ON vs OFF Comparison ==")
        for state, grp in active.groupby("assist_enabled"):
            label = "ON " if state == 1 else "OFF"
            thr_trim = 100.0 * float(grp["throttle_trimmed"].mean()) if "throttle_trimmed" in grp.columns else 0.0
            brk_cap = 100.0 * float(grp["is_brake_capped"].mean())
            lock = 100.0 * float(grp["is_lock"].mean())
            print(f"  Assist {label}: pkts={len(grp):6d}  thr_trim={thr_trim:5.1f}%  brk_cap={brk_cap:5.1f}%  lock={lock:5.1f}%")

    # ---- 5. Mode & Level Breakdown ----
    if "fc_mode" in active.columns:
        print("\n== Strategy Mode Breakdown ==")
        if "fc_mode_level" in active.columns:
            counts = active.groupby(["fc_mode", "fc_mode_level"]).size()
            for (mode, lvl), cnt in counts.items():
                pct = 100.0 * cnt / len(active)
                print(f"  {mode:10s} ({lvl:8s}): {cnt:6d} pkts ({pct:5.1f}%)")
        else:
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

    # ---- 7. Limit suggestions (printed only, never applied) ----
    print("\n== Limit suggestions ==")
    req_cols = {"game_accel", "game_brake", "speed_ms", "vx", "vz", "ratio_rl", "ratio_rr", "throttle_trimmed", "assist_enabled"}
    if req_cols.issubset(set(active.columns)):
        s_df = active.copy()
        if args.laps and "-" in args.laps:
            lo_s, hi_s = args.laps.split("-", 1)
            s_df = s_df[(s_df["lap_key"] >= int(lo_s)) & (s_df["lap_key"] <= int(hi_s))]
        beta = np.abs(np.arctan2(s_df["vx"], s_df["vz"]))
        if "data_age_ok" in s_df.columns and "latency_ms" in s_df.columns and "queue_growth_ms" in s_df.columns:
            eff_late = np.maximum(s_df["latency_ms"], s_df["queue_growth_ms"])
            age_cond = (s_df["data_age_ok"] == 1) | (eff_late > 400)
        else:
            age_cond = True
        filt = (
            (s_df["game_accel"] / 255.0 > 0.5)
            & (s_df["game_brake"] / 255.0 < 0.05)
            & (s_df["speed_ms"] > 10.0)
            & (beta < 0.10)
            & (s_df["throttle_trimmed"] == 0)
            & age_cond
            & (s_df["assist_enabled"] == 1)
        )
        qual = s_df[filt]
        print("  Filter: game_accel>0.5, game_brake<0.05, speed>10, |beta|<0.10, throttle_trimmed=0, fresh_or_passthrough(>400ms), assist_enabled=1")
        print(f"  Qualifying rows: {len(qual)}")
        if len(qual) < 500:
            print("  Refused: fewer than 500 qualifying rows.")
        else:
            rear_s = qual[["ratio_rl", "ratio_rr"]].max(axis=1)
            p99_ws = float(rear_s.quantile(0.99))
            print(f"  Suggested wheelspinSlipThreshold (p99 rear slip): {p99_ws:.3f}")
    else:
        print("  Skipped: required columns missing.")

    # ---- 8. Profile Tuning ----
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
