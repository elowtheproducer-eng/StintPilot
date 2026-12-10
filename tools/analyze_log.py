#!/usr/bin/env python3
"""StintPilot session log analyser & tuner.

Usage:
    python tools/analyze_log.py stintpilot_packets_XXXX.csv [stintpilot_events_XXXX.log]

Reads the always-on session logs from Downloads/StintPilot/ and prints:
- Session summary (duration, game, Xbox send rate, event log drops if provided)
- Per-lap fuel burn and tire wear progression
- Strategy mode breakdown (PUSH / TIRE_SAVE / FUEL_SAVE)
- Pedal & slip summary (brake-lock ratio events, rear wheelspin, pad vs game pedal)
- Suggested GameProfile overrides tuned from observed clean laps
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
    active = d[d["race_on"] == 1]
    sent_pct = 100.0 * d["sent_to_xbox"].mean() if "sent_to_xbox" in d.columns else 0.0
    games = d["game"].unique().tolist()
    print(f"Rows: {len(d)}  Active (race_on=1): {len(active)}  Duration: {dur:.1f}s ({dur/60:.1f} min)")
    print(f"Game IDs: {games}  Sent-to-Xbox ticks: {sent_pct:.1f}%")

    if ev_path:
        ev_lines = parse_events(ev_path)
        print(f"\n== Events ({len(ev_lines)} lines) ==")
        for line in ev_lines:
            if any(k in line for k in ("lap_done", "mode=", "learned_mult", "refuel", "new tires", "log closing", "session_guard")):
                print(" ", line)

    if len(active) == 0:
        print("\nNo active race_on=1 packets recorded.")
        return

    # ---- Mode breakdown ----
    if "fc_mode" in active.columns:
        print("\n== Strategy Mode Breakdown ==")
        counts = active["fc_mode"].value_counts()
        for mode, cnt in counts.items():
            pct = 100.0 * cnt / len(active)
            print(f"  {mode:10s}: {cnt:6d} pkts ({pct:5.1f}%)")

    # ---- Per-lap fuel & tire wear ----
    active = active.copy()
    wear_cols = ["wear_fl", "wear_fr", "wear_rl", "wear_rr"]
    active["worst_wear"] = active[wear_cols].max(axis=1)

    print("\n== Per-Lap Stint Summary ==")
    laps = sorted(active["lap"].unique())
    fuel_burns = []
    wear_deltas = []
    for lap in laps:
        sub = active[active["lap"] == lap]
        if len(sub) < 10:
            continue
        f_start, f_end = float(sub["fuel_pct"].iloc[0]), float(sub["fuel_pct"].iloc[-1])
        w_start, w_end = float(sub["worst_wear"].iloc[0]), float(sub["worst_wear"].iloc[-1])
        f_burn = max(0.0, f_start - f_end)
        w_delta = max(0.0, w_end - w_start)
        if f_burn > 0.05:
            fuel_burns.append(f_burn)
        if w_delta > 0.001:
            wear_deltas.append(w_delta)
        max_spd = float(sub["speed_ms"].max()) * 3.6
        print(
            f"  Lap {int(lap):3d}: pkts={len(sub):5d}  fuel {f_start:5.1f}%->{f_end:5.1f}% (burn {f_burn:4.2f}%)  "
            f"worst_wear {w_start:.3f}->{w_end:.3f} (+{w_delta:.3f})  max_kmh={max_spd:5.1f}"
        )

    # ---- Pedal & Slip Diagnostics ----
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

    # ---- Tuning suggestions ----
    print("\n== Suggested Profile Tuning ==")
    if fuel_burns:
        med_burn_frac = float(np.median(fuel_burns)) / 100.0
        rec_reserve = round(min(0.25, max(0.02, med_burn_frac * 0.5)), 2)
        print(f"  Median fuel burn/lap: {med_burn_frac*100:.2f}% -> suggested fuelReserve: {rec_reserve:.2f}")
    else:
        print("  Not enough fuel burn data to suggest fuelReserve.")

    if wear_deltas:
        med_wear = float(np.median(wear_deltas))
        print(f"  Median worst-tire wear/lap: {med_wear:.4f} (at current rate, 0.65 cliff in ~{0.65/med_wear:.1f} laps)")
    else:
        print("  No tire wear progression observed (wear scale may be 0 or unsupported in this title).")


if __name__ == "__main__":
    main()
