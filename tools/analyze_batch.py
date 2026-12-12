#!/usr/bin/env python3
"""StintPilot Section 10F & 11F Batch Log Analyser.

Reads a folder of exported run zips (`*.zip`) or run subfolders (`runs/<runId>/`),
merges multi-part `.csv.gz` / `.csv` files by `run_id`, excludes marker-flagged
and special laps, and prints aggregated tables:
- By tyre compound
- By race length
- By strategy mode & level
- By weather
- Fuel burn vs throttle integral & coast deceleration
- 11F/11G Shift timing & self-audit report
- Soak health (battery, temp, log size)

Usage:
    python tools/analyze_batch.py path/to/exports_or_runs_dir
"""
import argparse
import glob
import io
import os
import re
import zipfile
import numpy as np
import pandas as pd


def load_all_runs(root_dir: str):
    runs = {}  # run_id -> {"dfs": [], "events": [], "size_bytes": int}

    def ensure_run(rid: str):
        if rid not in runs:
            runs[rid] = {"dfs": [], "events": [], "size_bytes": 0}
        return runs[rid]

    # 1. Exported .zip files
    for zpath in sorted(glob.glob(os.path.join(root_dir, "*.zip"))):
        rid = os.path.splitext(os.path.basename(zpath))[0]
        rec = ensure_run(rid)
        rec["size_bytes"] += os.path.getsize(zpath)
        with zipfile.ZipFile(zpath, "r") as zf:
            for name in sorted(zf.namelist()):
                base = os.path.basename(name)
                if base.startswith("stintpilot_packets_") and (base.endswith(".csv") or base.endswith(".csv.gz")):
                    comp = "gzip" if base.endswith(".gz") else None
                    with zf.open(name) as f:
                        rec["dfs"].append(pd.read_csv(io.BytesIO(f.read()), compression=comp))
                elif base.startswith("stintpilot_events_") and base.endswith(".log"):
                    with zf.open(name) as f:
                        for raw in io.TextIOWrapper(f, encoding="utf-8", errors="replace"):
                            s = raw.strip()
                            if s and not s.startswith("#"):
                                rec["events"].append(s)

    # 2. Subdirectories (run folders)
    for entry in sorted(os.listdir(root_dir)):
        sub = os.path.join(root_dir, entry)
        if not os.path.isdir(sub):
            continue
        pfiles = sorted(glob.glob(os.path.join(sub, "stintpilot_packets_*.csv*")))
        if not pfiles:
            continue
        rec = ensure_run(entry)
        for pf in pfiles:
            rec["size_bytes"] += os.path.getsize(pf)
            rec["dfs"].append(pd.read_csv(pf, compression="infer"))
        for ef in sorted(glob.glob(os.path.join(sub, "stintpilot_events_*.log"))):
            rec["size_bytes"] += os.path.getsize(ef)
            with open(ef, "r", encoding="utf-8", errors="replace") as f:
                for raw in f:
                    s = raw.strip()
                    if s and not s.startswith("#"):
                        rec["events"].append(s)

    return runs


def extract_excluded_laps(events: list) -> set:
    excluded = set()
    for line in events:
        if "marker" in line or "AUTO_FLASHBACK" in line or "AUTO_DAMAGE" in line or "AUTO_INVALID_LAP" in line:
            m = re.search(r"lap=(\d+)", line)
            if m:
                excluded.add(int(m.group(1)))
    return excluded


def main():
    parser = argparse.ArgumentParser(description="StintPilot Section 10F batch analyser")
    parser.add_argument("folder", help="Folder containing exported run .zip files or run directories")
    args = parser.parse_args()

    if not os.path.isdir(args.folder):
        print(f"ERROR: Not a directory: {args.folder}")
        return

    runs = load_all_runs(args.folder)
    if not runs:
        print(f"No runs found in {args.folder}")
        return

    lap_records = []
    shift_events = []
    audit_events = []
    soak_rows = []

    for rid, rec in runs.items():
        if not rec["dfs"]:
            continue
        df = pd.concat(rec["dfs"], ignore_index=True)
        if "run_id" in df.columns and df["run_id"].notna().any():
            rid_actual = str(df["run_id"].dropna().iloc[0])
        else:
            rid_actual = rid

        excluded_laps = extract_excluded_laps(rec["events"])
        for ev in rec["events"]:
            if "shift_upshift" in ev or "shift_manual" in ev or "shift_clutch" in ev:
                shift_events.append((rid_actual, ev))
            if "shift_audit" in ev:
                audit_events.append((rid_actual, ev))

        active = df[df["race_on"] == 1].copy() if "race_on" in df.columns else df.copy()
        if len(active) == 0:
            continue

        dur_min = (float(active["mono_ms"].iloc[-1] - active["mono_ms"].iloc[0]) / 60000.0) if "mono_ms" in active.columns else 0.0
        soak_rows.append({
            "run_id": rid_actual,
            "duration_min": dur_min,
            "size_mb": rec["size_bytes"] / (1024.0 * 1024.0),
            "rows": len(df),
        })

        wear_cols = [c for c in ("wear_fl", "wear_fr", "wear_rl", "wear_rr") if c in active.columns]
        active["worst_wear"] = active[wear_cols].max(axis=1) if wear_cols else 0.0
        if "lap" not in active.columns:
            continue

        for lap, grp in active.groupby("lap", sort=True):
            lap_int = int(lap)
            if len(grp) < 20 or lap_int <= 1 or lap_int in excluded_laps:
                continue
            if "safety_car" in grp.columns and (grp["safety_car"] > 0).mean() > 0.25:
                continue

            t_s = float(grp["cur_lap_s"].max()) if "cur_lap_s" in grp.columns and grp["cur_lap_s"].max() > 1.0 else (
                float(grp["mono_ms"].iloc[-1] - grp["mono_ms"].iloc[0]) / 1000.0 if "mono_ms" in grp.columns else 0.0
            )
            f_burn = max(0.0, float(grp["fuel_pct"].iloc[0]) - float(grp["fuel_pct"].iloc[-1])) if "fuel_pct" in grp.columns else 0.0
            w_delta = max(0.0, float(grp["worst_wear"].iloc[-1]) - float(grp["worst_wear"].iloc[0]))
            thr_int = float((grp["pad_rt"] > 0.05).mean()) if "pad_rt" in grp.columns else 0.0
            thr_trim = 100.0 * float(grp["throttle_trimmed"].mean()) if "throttle_trimmed" in grp.columns else 0.0
            mode = str(grp["fc_mode"].mode().iloc[0]) if "fc_mode" in grp.columns and len(grp["fc_mode"].mode()) > 0 else "UNKNOWN"
            level = str(grp["fc_mode_level"].mode().iloc[0]) if "fc_mode_level" in grp.columns and len(grp["fc_mode_level"].mode()) > 0 else "BASE"
            compound = int(grp["tyre_compound"].mode().iloc[0]) if "tyre_compound" in grp.columns else -1
            weather = int(grp["weather"].mode().iloc[0]) if "weather" in grp.columns else -1
            total_laps = int(grp["total_laps"].max()) if "total_laps" in grp.columns else 0

            # Coast deceleration (m/s^2 when both pedals near 0 and speed > 15 m/s)
            coast_decel = np.nan
            if {"pad_rt", "pad_lt", "speed_ms", "mono_ms"}.issubset(grp.columns):
                coast = grp[(grp["pad_rt"] < 0.05) & (grp["pad_lt"] < 0.05) & (grp["speed_ms"] > 15.0)]
                if len(coast) >= 10:
                    dv = coast["speed_ms"].diff()
                    dt = coast["mono_ms"].diff() / 1000.0
                    valid = (dt > 0.001) & (dt < 0.2)
                    if valid.any():
                        coast_decel = float((-dv[valid] / dt[valid]).median())

            lap_records.append({
                "run_id": rid_actual,
                "lap": lap_int,
                "lap_time_s": t_s,
                "fuel_burn_pct": f_burn,
                "wear_delta": w_delta,
                "thr_duty": thr_int,
                "thr_trim_pct": thr_trim,
                "mode": mode,
                "level": level,
                "compound": compound,
                "weather": weather,
                "total_laps": total_laps,
                "coast_decel_ms2": coast_decel,
            })

    if not lap_records:
        print("No qualifying clean laps found across batch.")
        return

    ldf = pd.DataFrame(lap_records)
    print(f"== Batch Summary ({len(runs)} runs, {len(ldf)} clean laps) ==")

    def print_group(col_list, title):
        print(f"\n== By {title} ==")
        g = ldf.groupby(col_list, sort=True).agg(
            laps=("lap", "count"),
            med_lap_s=("lap_time_s", "median"),
            med_fuel=("fuel_burn_pct", "median"),
            med_wear=("wear_delta", "median"),
            med_thr_trim=("thr_trim_pct", "median"),
            med_coast_decel=("coast_decel_ms2", "median"),
        )
        print(g.to_string())

    print_group(["mode", "level"], "Mode & Level")
    print_group(["compound"], "Tyre Compound")
    print_group(["weather"], "Weather")
    print_group(["total_laps"], "Race Length")

    print("\n== 11F/11G Shift Report ==")
    print(f"  Logged shift events: {len(shift_events)}")
    print(f"  Logged 11G audit adjustments: {len(audit_events)}")
    for rid, ev in audit_events[-10:]:
        print(f"    [{rid}] {ev}")

    print("\n== Soak & Storage Health ==")
    sdf = pd.DataFrame(soak_rows)
    if len(sdf) > 0:
        print(sdf.to_string(index=False))


if __name__ == "__main__":
    main()
