# StintPilot: test findings, Section 10 and Section 11 plan (2026-12-12, version 5)

## What changed in version 5 (2026-12-12)

- **Self-contained.** This file plus the repo zip is the only input. No logs, hex captures or research notes are needed: their facts are in Part 1 and Appendix A to E, checked against the repo.
- **Part 0 rewritten as one continuous build order.** Phases and file groups, why each comes before the next, and an explicit no-stopping rule. Core pure-Kotlin logic first, Android and UI last, so nothing references a file that does not exist yet.

---

## What changed in version 4 (2026-12-12)

- **Track ID 17 is the Red Bull Ring** (confirmed). Open item list in Part 6 updated.
- **The 5-lap races were only tests.** The plan no longer assumes any race length. New rules for full-length and endurance races are in 2.5, the evidence is in 1.8, and the affected parts (10A log volume, 10B stint planner, 10D mode targets, 11G audit sample counts) are rewritten.
- **New 10G: dedicated Settings panel** (a full screen you click into, built from the tunables registry so every tunable appears automatically), with live nudges and a favourites drawer on the HUD.
- **New 10H: the `Downloads/StintPilot/` folder as the app's home.** Folder layout, save, auto-backup, restore with a diff preview, `tuning.json`, setups, learned data, storage manager, and a folder self-test (because I cannot test Android folder access, CI only).
- **New 10D.0: mode levels.** Every mode gets − / base / + / ++ / +++ (Push gets − / base / +). Defaults are decided by me, relative to lap time and burn so they work on any track and race length. Three new modes: Balanced, Cruise and Target.
- **11D.1 clutch timing** (hold, lead, release and more) and **11H Controls screen** (button binds set in the app, with a Learn button, no rebuild).
- Part 5 (registry) and Part 6 (needs from you) updated.

---

## How to read this

- The repo has Sections 1-9 complete (README and PROGRESS). This file is the build spec for **Section 10** (parts 10A to 10H) and **Section 11** (auto-shift, parts 11A to 11H).
- **This file plus the repo zip is everything needed.** Nothing else is required: the facts that came from test logs, a hex capture and a research pass are written into this file (Part 1, Appendix A to E). Save it into the repo as `docs/STINTPILOT_SECTION10_11_PLAN.md` first, and add it to the file list in `INSTRUCTIONS.md` section 2.
- **Everything is built in one run, in the order in Part 0 (Phases 0 to 10).** Sections 10 and 11 ship together as one zip. Do not stop between steps and do not ask questions: where something is unclear, follow this file's defaults and write the deviation into `PROGRESS.md`.
- Status: no app code has been changed yet. Sections 10 and 11 are not started.
- Repo rules that apply: no local builds or tests (push to CI and bring the logs back), the zip contains only new and edited files (this run is one zip, `StintPilot-section10-11.zip`, which overrides the per-section label rule in `INSTRUCTIONS.md` for this run only), all `.md` files in the repo are updated at the end of the run (add this plan to the file list in `INSTRUCTIONS.md` section 2), `log_version` goes to 4 in Section 10.
- Two rules apply to everything new in Sections 10 and 11. They are in Part 2: **no placeholders**, and **everything is tunable without a rebuild**.
- Sources: two test sessions on EA F1 (single player, 5-lap test races at the Red Bull Ring (track ID 17, confirmed), 4,323 m laps, about 70 s per lap, soft tyres), plus the hex capture from session B (its verified contents are in 1.6 and Appendix A, so the capture itself is not needed).
  - Session A: logs 191306 and 194402, all Push.
  - Session B: log 202823, lap 1 Push, laps 2-3 Tire Save, laps 4-5 Fuel Save.


---

## Part 0. Single-run build order

**One run, one zip, no stopping.** Do every phase below in sequence in the same run. Do not stop after a phase, do not ask questions, do not leave a stub (rule 2.1). Where something is unclear, use this file's default and write the deviation into `PROGRESS.md`. The order exists only because later code uses earlier code, so each phase is written complete before the next starts. The only stop is at the very end, after packaging (`INSTRUCTIONS.md` section 1: never run builds or tests, CI does).

**Inputs:** this file and the repo zip. Nothing else.

### Phase 0. Read (no code)
`INSTRUCTIONS.md`, this whole file, `PROJECT_BRIEF.md`, `PROGRESS.md`, `docs/STRATEGY_ENGINE.md`, `docs/LOG_FORMAT.md`, `docs/DESIGN_NOTES.md`. Appendix E says where things live. Confirm the repo matches Appendix E (it was checked: `log_version=3` in `StintLogSink`, `MIN_PUSH_SAMPLES = 1`, F1 profile 0.70/0.85/0.07, `FUEL_SAVE` 0.88, speaker mute in `PeerManager`, `SettingsAndProfilesDialog` and `GameProfileDialog` in `StintControls.kt`, `ProfileBackup` schema 1).

### Phase 1. Pure-Kotlin core (no Android imports, all unit tested)
Build these first; every later phase registers into or reads from them.
1. **Tunables registry** with every tunable from Part 5 and every tunable named anywhere in Parts 3 and 4 (key, group, label, unit, type, default, min, max, step, default label, applies, safe-while-driving, description), the level tables of 10D.0 as registry data, the immutable value snapshot swapped atomically, clamping, per-tunable/feature/global reset, change log entries (old, new, source).
2. **`tuning.json` codec** (write, parse, diff, per-key validation with reasons) and **setups** (named sets, optional track ID link).
3. **`ProfileBackup` schema 2** with schema 1 migration, unknown-key preservation, merge and replace, diff preview.
4. **Bind table** (outputs, inputs, action binds, conflict rules, mask add/remove logic; 11H).
5. **Shared small types:** F1 25 track table and compound tables (Appendix A), event decoder for every code in Appendix A, run ID and stint/lap record types, marker type, race checkpoint codec.

### Phase 2. Telemetry and log v4 (10A)
Parser additions for every field in Appendix A (Session, Car Status, Car Telemetry, Lap Data, Car Damage, Tyre Sets, Event), receiver ID filter opened for 3, 11, 12 and 15, track ID and car ID, gaps, `lap_done` for the final lap, best lap, `log_version=4`, run folders, gzip multi-part CSV, raw capture policies (2.5 rule 7) with no empty files and a logged reason, tunables snapshot and change events, `docs/LOG_FORMAT.md`. Parser fixtures come from the Appendix A test values.

### Phase 3. Storage layer (10H)
Folder grant, `MediaStore`, app-folder fallback chain; atomic temp-then-rename writes; `Downloads/StintPilot/` layout; auto-backup; restore with `pre_restore` and undo; `tuning.json` file I/O and reload; per-lap race checkpoint and resume; storage manager; Folder check. All off the input thread.

### Phase 4. Learner and forecast (10E, 10B)
Learner fixes (skip lap 1, clean-lap flags, `MIN_PUSH_SAMPLES` 2, windowed learning, no default multipliers), fuel-corrected lap time, tyre model by compound and race length with live calibration, forecast to finish and to next stop, stint planner, plan card data, special laps, weather and wet tyres, time-limited sessions.

### Phase 5. Modes (10D)
Level tables in use, Fuel Save controller with braking map and lift-and-coast, Tire Save shaping, Push, Balanced, Cruise, Target, suggestions, old Fuel Save cap behind a debug switch.

### Phase 6. Auto-shift (Section 11)
In this order: 11A data and learning, 11B decision, 11C overrides and kill switch, 11D and 11D.1 (Forza macro, timings, calibration, test shift), 11E mode integration, 11G self-audit and adaptive offset, 11F shift logging. Then the one input-loop hook (bind mask and shift bits added in the existing mask step on `drift-input`, no extra work there).

### Phase 7. Markers and test screen logic (10C)
Marker store with lookback, auto-detected markers, learner exclusion windows, setup card data, condition schedule.

### Phase 8. UI (last, because it only reads what exists)
Full-screen Settings generated from the registry (10G), level grid, Controls screen with Learn (11H), clutch timeline, favourites and HUD quick-tune drawer, mode cards with −/+, plan card, test and debug screen, review screen, backup and restore screens, storage manager, audit panel, kill-switch button, **mute stream audio** switch. Replace `SettingsAndProfilesDialog` and `GameProfileDialog`. `HudModel` holds all text and thresholds (repo rule).

### Phase 9. Tools
`tools/analyze_batch.py` (10F, including the shift report) and `tools/analyze_log.py` updated for log v4.

### Phase 10. Finish and package
Tests for everything above including the 120-lap synthetic race (2.5 rule 4); update every `.md` (`INSTRUCTIONS.md` section 2 file list gains this plan, `PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/STRATEGY_ENGINE.md`, `docs/DESIGN_NOTES.md`, `docs/LOG_FORMAT.md`, this file's status); list files to delete in `PROGRESS.md`; package `StintPilot-section10-11.zip` (new and edited files only; this one zip overrides the per-section label rule in `INSTRUCTIONS.md` section 3 for this run).

**Compile safety (nothing can be built locally):** small focused files; only APIs the repo already uses or documented stable Android APIs; `strategy` and `assist` classes free of Android imports and zero-allocation per tick on the input thread; every `when` exhaustive; every nullable handled; re-read each file once after writing it; tests written alongside each phase.

Where this file and `INSTRUCTIONS.md` disagree, `INSTRUCTIONS.md` wins, except for the one-zip exception above.

---

## Part 1. Findings

### 1.1 What worked
- **Fuel forecast:** actual burn was 1.31 / 1.28 / 1.26 %/lap (Session A). The estimate settled within about 0.03 of actual, the fuel-out lap held steady, and confidence climbed to 0.75 (A) and 1.0 (B). Laps-left counts down to the 3% F1 reserve correctly.
- **Logging and link:** zero dropped packets in all logs. Laps were consistent (about 70-71 s). Latency pauses (280-360 ms spikes) paused the assists and resumed cleanly. Trims only happened after the single-player confirm.
- **Brake-lock and wheelspin trims:** about 2% of packets, mostly slow corner exits. Zero spins in Session B, two short bursts on one lap in Session A.
- **Tire Save:** wear about 4%/lap against about 5%/lap in Push (about 20% less), fuel about 4% higher, no lap-time loss (lap 3 at 69.4 s was the fastest lap of the session). Throttle trimmed on about 5% of samples, average cut about 0.03.

### 1.2 What missed (each is fixed in the part named)
1. **Fuel Save does not save fuel (10D).** Actual 1.39 / 1.40 %/lap against about 1.28 in Push (about +9%) at the same lap time, with a 6% wear lap on lap 4. Throttle was cut on about 85% of samples (average cut about 0.10), top speed fell from 88.6 to 82.5 m/s, and time above 80 m/s fell from 18.5% to 3.7%. The driver held full pedal 76-78% of the time against 63-70% in other modes. The reason is in 1.3.
2. **The forecast promises savings that are not measured (10E).** Fuel Save assumes 0.88x burn: about 1.20 %/lap predicted against 1.40 actual. At the start of lap 5 it showed 1.36 laps of fuel left against about 1.16 real.
3. **Learner baseline bug (10E).** The Push baseline is one sample: lap 1, a standing-start lap (3% wear, 1.41% fuel). Tire Save's learned wear multiplier drifted from 0.82 to 0.988 when the data suggests about 0.8. Cause: `ModeMultiplierLearner` accepts lap 1 as a clean baseline with `MIN_PUSH_SAMPLES = 1`.
4. **Tyre wear forecast too pessimistic in Session A (10B, 10E).** Predicted 6.05 / 6.75 / 7.45 %/lap against exactly 5.0. Likely causes: the F1 wear prior is still a 7% placeholder (`GameProfile.F1` cliff 0.70, dead 0.85, prior 0.07, flagged in the repo as "to be set from real wear logs") and the curve fit runs on whole-number wear readings. Session B forecasts (3.3-5.3 predicted against 4 actual) looked better.
5. **Final lap never logged (10A).** No `lap_done` for lap 5 in either session. At race end the lap counter stays at 5 and `cur_lap_s` resets.
6. **`best_lap_s` is always 0 for F1 (10A).** It can be derived from the minimum of `last_lap_s`.
7. **Track ID and car ID are 0 in every F1 log (10A).** The F1 parser does not read them. Per-track braking maps (10D) and per-track wear need the track ID.
8. **Lap 1 flags (10E).** In Session A lap 1 had `counted=true` while `fuel_clean=false` and `tire_clean=false` (rewind). The learner must not use it.
9. **Only a thin slice of the F1 data is read (10A).** The parser reads fuel, wear, compound, tyre age, pit status and the game's fuel laps. The hex capture shows the game sends much more that the app ignores (1.6).
10. **Raw capture is too small (10A).** The hex dump holds only the first 3 packets per packet ID, capped at 64 KB.
11. **`game_fuel_laps` is unexplained (10A).** It was 2.65 on lap 1 and 2.39 by lap 5 while the tank went from about 10% to about 3.5%. Keep logging it, do not use it for decisions.
12. **Two hex capture files from 2026-12-12 were empty (0 bytes) (10A).** The cause is not known: the capture only records F1 packet IDs 0 to 15 and creates its file even when nothing is written, so a non-F1 session or a session with no accepted F1 packets would give an empty file. 10A must write a line to the events log saying how many raw packets were captured and why a capture is empty, and must not create empty capture files.

### 1.3 Why the Fuel Save cap failed: fuel burn against throttle and rpm (measured)
About 1,150 half-second windows from Session A (log 194402) and Session B (laps 2 and later, moving), grouped by the throttle the game applied:

| Throttle applied | Fuel burn (% of tank per second) | Share of lap time |
|---|---|---|
| 0 to 5% (off throttle) | 0.0027 | 13.7% |
| 20-40% | 0.0065 | 5-50% together: 6.3% |
| 40-60% | 0.0120 | 50-80% together: 6.5% |
| 60-80% | 0.0171 | (see above) |
| 80-95% | 0.0235 | 39.0% |
| 95-100% | 0.0237 | 34.5% |

- Burn flattens out above about 80% throttle, and 73.5% of lap time is spent there. A 0.88 cap only clips throttle inside the range where burn is already at its maximum, so it saved almost nothing.
- Fully lifted throttle burns about 11% of full burn. One second of lift at full throttle saves about 0.021% of the tank.
- A lap burns about 1.3%. Saving 8% (about 0.1%) needs about 5 seconds of lifting per lap, spread over several corners.
- Rough time cost (estimate, not validated): measured coast deceleration is about 6-10 m/s² with few samples at high speed. A 60 m lift before a braking point at 80 m/s costs about 0.02-0.03 s, so the 8% saving costs about 0.15-0.2 s per lap. The real figure depends on the track.
- **At full throttle, burn does not depend on rpm:** 0.0231 %/s at 9-10k rpm (2 windows), 0.0246 at 10-11k (19), 0.0242 at 11-13k (494). So short-shifting at full throttle is unlikely to save fuel in F1 (see 11E).

### 1.4 Mode comparison

| | Fuel/lap | Tyre wear/lap | Lap time |
|---|---|---|---|
| Push (A, laps 2-4) | about 1.28% | 5% | 70.0-71.1 s |
| Tire Save (B, laps 2, 3) | 1.32 / 1.35% | 4 / 4% | 70.7 / 69.4 s |
| Fuel Save (B, laps 4, 5) | 1.39 / 1.40% | 6 / 4% | 70.5 / 71.1 s |

### 1.5 Other findings and caveats
- **Understeer flag (revised view):** its share of samples rises with tyre wear (about 4% on lap 1, then 8, 12, 14, 15%), so it is probably real rather than noise. In Fuel Save its throttle cut is larger (about 0.16 against 0.08 in Tire Save).
- **Order confound:** in Session B Fuel Save always came after Tire Save, at higher tyre wear and lower fuel load, so mode is mixed up with lap number. This may partly explain the 6% wear lap. Random or alternating mode order (10C) removes it.
- Only 2 laps per mode, wear is a whole-number percent, and the Push baseline comes from Session A.
- All findings come from 5-lap races, which were only tests. 1.8 lists what they cannot tell us about full-length and endurance races.
- Session A log 1 (191306) was mostly idle (about 28 minutes) before the race. Rewinds happened in Session A (lap 1, lap 5).
- Tire Save's throttle peak (0.96) is bypassed on straights by design.
- Public data checked: f1laps.com publishes average F1 25 wear per lap per track for soft, medium and hard (soft about 1.3-3.2%/lap, hard about 1.7-2.8%/lap). Your 5%/lap soft is above that range, so a fixed table would be wrong for you too. Forum threads on where the tyre cliff sits conflict and are unclear. No clean per-compound, per-race-length curve was found.

### 1.6 What the hex capture showed (verified)
- Format 2025, game year 25. All packet sizes match the F1 25 layout: Motion 1349, Session 753, Lap Data 1285, Event 45, Participants 1284, Car Setups 1133, Car Telemetry 1352, Car Status 1239, Car Damage 1041, Session History 1460, Tyre Sets 231, Motion Ex 273, Lap Positions 1131. The header is 29 bytes and the player car index is at byte 27 (value 19 in this capture).
- **Session packet (payload offsets after the header, verified):** weather @0 (1), track temp @1 (31), air temp @2 (22), total laps @3 (5), track length @4 u16 (4323), session type @6 (15 = race), track ID @7 (17), formula @8, session time left @9 u16, session duration @11 u16 (7200 s), pit speed limit @13 (80). Track ID 17 is the Red Bull Ring (confirmed by you, and it matches the 4,323 m length).
- **Session length setting (verified):** the Session packet field `sessionLength` is at absolute byte 700 and was 3 in the 5-lap race; `ruleSet` at 695 was 1 and `gameMode` at 694 was 4. The spec enum names 3 "Short", yet that race was 5 laps (25% of the real distance would be about 18 laps). So **the enum names and the in-game race-length names do not match reliably**; a research source infers Very Short = 5 laps and Short = 25%, and the capture contradicts it. The app must never map this value to a name or a distance: it uses `totalLaps` (absolute byte 32) and logs the raw value. The full Session offset table is in Appendix A; a published offset list for the last fields is off by one (see Appendix A).
- **Car Status (per car 55 bytes from byte 29, verified; power is in watts, 472,001.75 W = 472 kW ICE and 0 W MGU-K in the capture):** fuel in tank @5 f32 (11.04 kg), capacity @9 (110 kg), fuel remaining laps @13 (2.62), max rpm @17 u16 (13,099), idle rpm @19 (4,000), max gears @21 (9), actual compound @25 (16), visual compound @26 (16), tyre age @27, **engine power ICE @29 f32 (472 kW at capture), engine power MGU-K @33 f32**, ERS store @37 f32 (4,000,000 J), ERS deploy mode @41, harvested MGU-K @42, MGU-H @46, deployed @50.
- **Car Telemetry (per car 60 bytes from byte 29):** speed u16 @0, throttle f32 @2, steer f32 @6, brake f32 @10, **clutch u8 @14**, gear i8 @15, rpm u16 @16, DRS @18, rev lights percent @19, brake temps @22, tyre surface temps @30, inner temps @34, engine temp @38, tyre pressures @40. Values in the capture were plausible (gear 1, rpm 9,448, clutch 0, pressures 21.5 to 24.2).
- **Lap Data (per car 57 bytes from byte 29):** last lap time u32 @0, current lap time u32 @4, sector 1 @8 (u16 ms + u8 minutes), sector 2 @11, **delta to car in front @14 (u16 ms + u8 minutes), delta to leader @17**, lap distance f32 @20, total distance f32 @24, safety car delta @28, position @32, lap number @33, pit status @34, pit stops @35, sector @36, lap-invalid flag @37, then penalties, warnings and grid position. The capture showed plausible values (position 9, grid 8, lap 1, lap distance 95 m).
- **Car Damage (per car 46 bytes from byte 29):** the size fits exactly (29 + 22 x 46 = 1041). Per the spec as remembered it holds per-wheel wear, tyre, brake and body damage, gearbox damage, engine damage, **engine component wear (ICE, energy store, control electronics, turbocharger, MGU-K, MGU-H)** and engine blown or seized flags. All values were zero at capture (new car), so the engine-wear offsets are not verified yet.
- **Compound codes (confirmed by the spec and the capture):** the fitted set in the capture has visual compound 16 (Soft) and actual compound 16 (C5, the softest Pirelli grade). Actual and visual are different enums: Appendix A has both tables. The 20 Tyre Sets records in the capture decode exactly as the spec says (fitted index 8).
- Consequence: the F1 power curve can be measured from the game (ICE plus MGU-K power against rpm), the track, race length, weather and temperatures are all available, and gaps to other cars come straight from Lap Data.

### 1.7 Gear and shift findings (F1, from the same logs)
Gear ratios as rpm per m/s, measured from telemetry: gear 1 447.5, 2 330.3, 3 267.4, 4 224.9, 5 193.1, 6 166.6, 7 144.2, 8 128.3. Rpm after an upshift is therefore about 0.74x (1 to 2), 0.81x, 0.84x, 0.86x, 0.86x, 0.87x, 0.89x (7 to 8) of the rpm before it. Rev limit 13,099, and rpm up to 13,397 was seen.

Your own upshifts (196 of them): median rpm before the shift by gear: 1: 13,036, 2: 12,878, 3: 12,894, 4: 12,936, 5: 12,627, 6: 12,482, 7: 12,310.

Acceleration at full throttle on straight sections (m/s²) by rpm band, showing the falloff:

| Gear | 10.5-11.5k | 11.5-12.2k | 12.2-12.8k | above 12.8k | share of full-throttle time above 12.8k |
|---|---|---|---|---|---|
| 3 | 12.7 | 11.3 | 10.6 | 3.7 | 22% |
| 4 | 10.4 | 10.0 | 8.9 | 5.3 | 41% |
| 5 | 9.5 | 8.7 | 7.8 | 3.9 | 35% |
| 6 | 7.0 | 5.8 | 4.7 | 2.5 | 23% |

- Acceleration roughly halves above 12,800 rpm. The crossover (where the next gear pulls as hard after the rpm drop) is about 12,400-12,700 rpm, a little below your median shift point. The gain from auto-shift is therefore modest in pace and real in consistency.
- The best shift point is the crossover, not the peak-power rpm: shift when power at the post-shift rpm is at least the power at the current rpm.
- In low gears rpm climbs about 3,000-6,000 rpm per second, so every 100 ms of delay is 300-600 rpm. The trigger must use predicted rpm.

### 1.8 What the 5-lap tests cannot tell us
Both test sessions were 5 laps. A full race at this track is about 70 laps (the real Grand Prix is 71; the app reads the real number from the Session packet, never from a table). Things that look fine over 5 laps change over a full race or an endurance race:

| Topic | In the 5-lap tests | Over a full or endurance race |
|---|---|---|
| Fuel | About 6.5% of the tank used, the 3% reserve is never in danger. | About 1.3% per lap times about 70 laps is about 90% of the tank, so the margin is thin and Fuel Save matters. Lap times also fall as the car gets lighter (slope unmeasured, see 10E). |
| Tyres | The 70% cliff prior (a placeholder) is never reached. | At the measured 5%/lap on softs, the 70% prior would arrive near lap 14 and the 85% dead prior near lap 17 (arithmetic on placeholder priors, not a measurement). A full race is several stints, so stint planning and the cliff matter far more than in the tests. Other compounds are unmeasured. |
| Mode effect | Two laps per mode. | Savings accumulate: Tire Save at about 4%/lap against 5% turns a 14-lap stint into about 17 laps (same arithmetic caveat). Learners get dozens of laps, so they must use recent laps (a window), not all laps ever. |
| Shifts | About 132 upshifts counted in the 535 s session. | About 7 or more upshifts per lap, so several hundred over a race. Per-gear adaptation (11G) becomes possible. |
| Log volume | 12 MB CSV (23,901 rows at about 45 rows/s, about 510 bytes per row). | About 83 minutes is about 225,000 rows, so about 115 MB for the v3 columns and probably over 200 MB for v4. The receiver saw a median of 312 UDP packets/s. If the full raw packets were stored that would be roughly 0.3-0.4 MB/s (the average packet size is an estimate from the capture sizes), so well over 1 GB for a full race before compression. The default capture policy in 2.5 exists because of this. |
| Events | Safety car, weather change, damage, pit stops never happened. | They will. They must not corrupt baselines (flagging) and must be accounted for in the forecasts (2.5). |
| Phone and link | Short sessions. | 80-120 minutes of streaming plus logging: battery, heat, Wi-Fi drops, app restarts. Needs a keep-awake, battery and temperature readout and a way to resume after a restart (2.5, 10H). |
| Race length setting | The packet showed a value 3 for a 5-lap race. | Published lists of F1 session lengths differ between game versions (F1 24 lists 5 laps, 25%, 35%, 50%, 100%; an F1 25 guide lists Short as 25% and Very Short as 5 laps), so the app never maps the setting value to a name or a distance. It uses total laps from the Session packet and logs the raw setting value. |

---

## Part 2. Rules for Sections 10 and 11

### 2.1 No placeholders
- No stub screens, dummy values or half-built buttons. A feature is either finished or not in the app.
- Every number the app shows is one of three things: read from the game, learned from your laps with its sample count shown, or marked unknown ("learning", "no data"). Unknown values are never fed into strategy decisions. A default shown as if measured (the old 0.88 Fuel Save multiplier) counts as a placeholder and is removed.
- Every telemetry field the game exposes about the player's car and the session is logged, even if no feature uses it yet.

### 2.2 Everything is tunable without a rebuild
- Every threshold, timing, gain, distance, limit and mapping introduced in Sections 10 and 11 lives in one tunables registry (name, unit, default, minimum, maximum, description, which feature uses it). No such number is hard-coded in the logic.
- Each tunable can be edited in the Settings panel (10G: a full screen grouped by feature, per game, per car where it makes sense), saved in the per-game profile overrides (`GameProfileStore` / `ProfilePrefs`), and included in backup and restore (Section 8E, extended in 10H).
- Each tunable can also be set from a `tuning.json` file in `Downloads/StintPilot/` and reloaded with one tap (the log already has a "profile reloaded" event for this), so a change needs no rebuild and no typing on the phone (folder access and the fallback chain are in 10H).
- Every change (old value, new value, source: screen or file) is written to the events log, and the full tunables set goes into the settings snapshot at session start (10A). Reset-to-default exists per tunable, per feature and for everything.
- Every default is labelled one of: "measured from logs" (with the figure), "from game data", "community value, unverified" or "design default, not yet measured". Defaults that are not measured are shown as such in the tuning screen.
- Every automatic function has: an on/off switch on screen, a manual fallback (an override value or manual entry for whatever it would have decided) and a kill switch on the race HUD where it acts during driving.
- If a game packet cannot be read (size mismatch after a game update, failed plausibility check) the affected field is marked unreadable in the UI and can be entered by hand on the session setup card (10C), so the app keeps working.

### 2.3 Live, no shadow mode
New automatic behaviour (auto-shift, lift-and-coast, new throttle shaping) goes live straight away. The safety net is the kill switches, the per-feature switches, the live nudge controls and the full decision logging in 10A, not a dry run.

### 2.4 Definition of done
- Section 10: one run produces one self-describing export (full raw capture, CSV, events, markers, setup card, tunables, build version) and the batch tool (10F) can read it.
- Section 11: each upshift in a run is logged with its decision data (11F), the self-audit and adaptive timing (11G) run and log their decisions, and every Section 11 setting can be changed without a rebuild.
- Out of scope, and not stubbed: controller-button shortcuts for markers, cloud upload of runs, any game other than F1 beyond the field audit in 10A, downshift automation.

### 2.5 Race length and endurance rules
These apply to everything in Sections 10 and 11.

1. **Nothing assumes a lap count.** Laps in the race come from the Session packet (total laps). For F1 25 the total laps come from the Session packet (10A adds the read; the repo does not read it yet). The Forza Motorsport Data Out packets have **no total-laps or race-length field** (confirmed from the official field list; `LapNumber` is only the current lap), so for Forza the plan card asks for the lap count or time limit and says "manual". If a session is time-limited, laps remaining is session time left divided by the reference lap time, plus the lap in progress. No constant, table or test in the repo may hard-code 5 laps or any other length.
2. **Always forecast to the finish.** Fuel and tyre forecasts show the margin to the end of the race (including planned stops), not only to the next stop. The HUD shows the number to the finish and the number to the next stop.
3. **Windowed learning.** Burn, wear, pace and shift data are learned from the last N clean laps on the current tyre set (N is a tunable, default 8) with fuel-load correction, never from every lap since the start. Every figure shows its lap count ("learning, 2 laps", "learned, 8 laps"). Window sizes are in the registry.
4. **Bounded memory and constant work per packet.** Nothing grows with race length on `drift-input`. Per-lap and per-stint summaries are tiny records kept for the whole race; the per-packet and per-shift detail lives in the log, not in memory. A unit test replays a synthetic 120-lap race and checks that memory use and per-tick work stay flat.
5. **Special laps are first-class.** Safety car, virtual safety car, red flag, pit in and out laps, formation laps, rain and damage are flagged laps. They are excluded from baselines but counted in laps remaining. Their burn and wear are learned separately and shown as "unmeasured" until measured (no invented factors).
6. **Stint model.** A stint is the laps on one tyre set. The plan card (10B) holds planned stops and per-stint targets, and both save modes can aim at a stint target (10D.0, mode Target).
7. **Log volume policy (the full raw capture of 10A is not automatic for long races).** The raw capture has three policies, chosen in the settings panel, each with a size cap:
   - **Full:** every packet of every parsed ID, compressed. Default when the race is short (laps times reference lap time under the "full capture limit", default 20 minutes).
   - **Windowed (default for long races):** the first 10 minutes, then a rolling window, plus a window of 30 seconds before and after every marker, collision, flashback, safety car event, shift decision that the audit excluded for an unexplained reason, and the last 5 minutes before the end.
   - **Parsed only:** no raw bytes, only the CSV and events.
   The CSV is written gzip-compressed and split into a new part every 30 minutes or at every pit stop (tunables), so one crash never loses a whole race and no single file is huge. A storage guard (10H) shows the projected size at the start of the session, warns when free space is low and stops the raw capture first, then the CSV detail, but never the events log. These sizes are estimates until the first long run measures them; the app records its own bytes per second in the events log.
8. **Resume after a restart.** The race state (fuel and wear baselines, current mode and level, race plan, learned data, auto-shift offset) is checkpointed to the app folder at the end of every lap, off the input thread (10H). If the app is restarted mid-race it offers "Resume race" and the new log part is linked to the same run ID.
9. **Phone health.** Keep-awake while racing, battery and temperature readout on the HUD and in the log once a minute, and a warning at tunable thresholds. A 2-hour stream on a phone can heat up and throttle, and the latency gate would then pause the assists with no obvious cause.
10. **Test discipline.** Every feature is checked on a short race (3-5 laps) and a long one (20 laps or more, or at least 25 minutes). The first long run is an explicit "soak" run whose job is to measure log size, battery, heat and learner stability. No feature is signed off on a 5-lap run alone.

### 2.6 Defaults decided by design
You asked me to choose defaults because you have no numbers yet. The rules I used:
- **Relative, not absolute.** Pace budgets are a percentage of the reference lap, saving targets are a percentage of Push burn, lift is a share of lap time. They work on any track and any race length without typing anything.
- **Start gentle.** Every default is on the cautious side; the + and ++ steps exist so you go further with one tap, and the app tells you what each step costs once it has measured it.
- **Labelled.** Each default carries one of the labels from 2.2, and an unmeasured default is shown as unmeasured.
- **Suggested from your laps.** After enough clean laps the settings panel shows a "suggested from your laps" chip next to a value (for example the pace budget at the lap-time spread you actually have). Tapping it applies the suggestion; nothing is applied silently.

---

## Part 3. Section 10

### 10A. Telemetry capture and logging (`log_version=4`)

| Item | Why |
|---|---|
| **Full-session raw capture:** extend the existing hex capture (first 3 packets per ID, 64 KB) under the policy in 2.5 (every packet for short sessions, a windowed capture for long ones, or parsed-only), written compressed on the background writer with no allocation on `drift-input`. Show the projected and actual file size and offer auto-delete of old sessions. | The CSV holds only the fields chosen in advance. With the raw capture, a missed field or a new question is answered later by replaying the session, and unconfirmed offsets (1.6) can be checked. |
| **Parse and log the F1 fields listed in 1.6 that the app does not read yet:** Session (weather, track and air temperature, total laps, track length, session type, track ID, session time left and duration, pit speed limit, safety car status, weather forecast samples, pit window, game mode and rule set, session length setting, assist flags once verified); Car Status (max and idle rpm, max gears, fuel mix, fuel capacity, actual and visual compound, tyre age, **engine power ICE and MGU-K**, ERS store, ERS deploy mode, ERS harvested and deployed, DRS); Car Telemetry (**clutch**, rev lights percent, brake and tyre temperatures, tyre pressures, engine temperature, DRS); Lap Data (sector times, lap validity, penalties, delta to car in front and to leader, pit lane state); Car Damage (per-wheel wear and damage, body damage, gearbox damage, engine damage, **engine component wear and blown/seized flags**); Tyre Sets (wear and life per set). Keep the size gating and plausibility checks. | The tyre, weather, race-length and shift questions cannot be answered from the current columns. Power and clutch are needed by Section 11. |
| **Read track ID and car ID for F1** | Both are 0 in every F1 log. Needed for braking maps, per-track wear and per-car shift data. |
| **Gaps to other cars** from the Lap Data deltas (to the car in front and to the leader; the gap behind is the next car's delta) | Traffic and dirty air affect wear, fuel and lap time, and it is measured without asking the driver. Also used to switch lifting off when defending (10D). |
| **Game events** with timestamps: the Event packet (ID 3, 4-character code at byte 29) with the full code list in Appendix A (collision, flashback, safety car, penalty, retirement, overtake, fastest lap, start lights and the rest), each decoded with its own payload layout | Many "what happened here" questions are answered by the game itself. |
| **Identifiers on every row:** run ID, session UID, game frame and session time, lap, lap distance, build version, device ID (`game_time_ms` and `frame_id` already exist) | Runs will be bulk and parallel, so every log must identify itself and merge cleanly. |
| **Tunables snapshot** (2.2) at session start and on every change, plus build version and learned multipliers (extends the existing `settings {json}` event) | Any log can be traced to the exact behaviour that produced it. |
| **Raw detector inputs** behind the lock, wheelspin, spin and understeer flags, not only the yes/no | Lets us tune the detectors from data. |
| **Every control decision** (each trim, each lift, each shift) with its predicted effect | So mode and shift success can be measured per mode, compound and race length. |
| **Write the final lap** (`lap_done`) at race end, **derive best lap** from the minimum of `last_lap_s` for F1, **log `game_fuel_laps`** as it is | Findings 5, 6 and 11. |
| **Log markers and the setup card** from 10C as events | Makes the driver's input part of the record. |
| **Manual fallback for unreadable fields** (2.2) | A game update must not break the app. |

Done when: a short race and a race of 20 laps or more both produce a v4 CSV (compressed, in parts) and an event log containing every field above, with track ID 17 and the real total laps visible in the rows, and the raw capture follows the policy in 2.5 with its projected and actual size logged.

### 10B. Tyre model and race context

- **Per compound and per race length.** Wear rate and the point where grip falls off depend on the compound and on the race-length setting. The single F1 profile (cliff 0.70, dead 0.85, prior 0.07) is replaced by a model keyed by compound and race length.
- **Live calibration is the core.** Public figures only seed the first laps. After a couple of clean laps the model uses the driver's own measured wear per lap (recent clean laps, simple trend, not a curve fitted to a few whole-number readings).
- **Starting values** come from research plus our own logs and are editable (2.2). Public data (F1Laps community medians, for example soft about 4.0%/lap at Spa and about 1.7%/lap at Montreal) is directional only; a universal grip cliff percentage is unverified and stays a placeholder until measured. Your measured soft wear at the Red Bull Ring is about 5%/lap. The research gap (1.5) is filled by the bulk runs of 10F: wear per lap and cliff per compound per race length.
- **Live cliff detection:** fuel-corrected lap-time loss against wear, the rising understeer share, and the "tyres just fell off" marker from 10C.
- **The app shows what it is using:** compound, tyre age, per-wheel wear, race distance and percent complete (total laps and the race-length setting from the session data), weather and temperatures, with each forecast carrying its sample count ("learning, 1 lap" or "learned, 5 laps").
- **Forecasts use the context:** fuel to the end, number of stops, wear and cliff by compound and race length, and weather and temperature effects on wear and fuel.
- **Sets and stops:** reset wear baselines per tyre set at pit stops (the app already detects new tyres).
- **Manual fallback:** compound, race length and cliff can be entered by hand if the game data is unreadable.
- Open check for the bulk runs: how much race length really changes wear rate.

**Race plan card and stint planner (new in version 4, for full-length and endurance races)**
- **Plan card, once per race:** auto-filled from the Session packet (total laps, track ID and name, weather, temperatures) and the first Car Status packets (start fuel, compound). Editable: planned number of stops, planned compound per stint, planned stop laps, a finish margin. Everything the game reports is shown as "from game"; everything you type is shown as "manual".
- **Forecast to the finish and to the next stop,** both always visible (2.5 rule 2). Fuel to the finish uses the reserve (3% for F1, from game data) plus a finish margin in laps (design default 0.3 lap, tunable) so a late safety-car restart or a lost lap does not strand the car.
- **Stint targets:** "laps to run on this set". Required wear per lap = (cliff wear minus current wear) divided by laps left in the stint. The planner compares it with the measured wear per lap in each mode and level and tells you which level would make it (10D.4). Unmeasured levels say "unmeasured".
- **Stops:** the app already detects new tyres. At each stop it closes the stint record, resets the wear baseline for the new set (only the new set's laps feed the wear model) and keeps the fuel baseline.
- **Special laps (2.5 rule 5):** safety car, virtual safety car and red-flag laps are flagged from the game events, excluded from baselines and counted in laps remaining. Their burn is logged and shown as "unmeasured" until a few have been seen.
- **Weather change:** a compound change to intermediate or wet tyres starts a new tyre model that is "unknown" until laps are measured, never a dry-tyre number reused. Wet-tyre wear and fuel are logged for the batch tool.
- **Time-limited sessions:** laps remaining = session time left divided by the reference lap, plus the current lap.
- **Manual override:** you can enter "I will pit on lap X" or "this set must last N laps" at any time; it replaces the plan card value and is logged.

Done when: the HUD shows compound, tyre age, laps and race percent, weather and temperatures, and each forecast shows its sample count and its margin to the finish, in a short test race and in a race of 20 laps or more; and the plan card survives a pit stop and an app restart.

### 10C. Test and debug screen

Purpose: let you tell the app, with one tap, what the telemetry cannot know. Each tap is stored as a marker with wall time, game session time, lap, lap distance and a lookback ("this happened N seconds ago"), so a tap after the event still points to the right moment.

**How it works**
- Big buttons on a dedicated test screen, usable with one thumb, no typing during a run.
- Lookback selector (5 s, 10 s, 30 s) applies to the next tap, default 10 s (tunable). "Undo last marker". A review screen after every lap and after the race to add, remove or move markers.
- Markers for crash, off-track, spin, ignore-lap, paused and restart automatically flag the lap as unclean and exclude a window around them from the learner and baselines, so a crash never trains the model.
- Auto-detect first, confirm second: where the game data already shows the event (collision event, damage jump, g-force spike, invalid lap, flashback) the app adds the marker itself and you only confirm or reject it in the review screen.

**Buttons (what only you can tell us)**

| Button | What it tells us | Why |
|---|---|---|
| I crashed / hit a wall | Telemetry around now is a crash | Impact looks like a spin or lock-up and would corrupt wear, fuel and detector data. |
| I went off track / cut a corner | Off-line driving | Same reason. Invalid laps are caught automatically, harmless off-tracks are not. |
| Spun / lost the car | A real spin | Validates the spin detector. |
| Tyres just fell off | Grip dropped right now | The most direct way to find the true cliff per compound. |
| Tyres feel good / worn / gone (3-way) | Subjective wear state | A second cliff signal next to lap times. |
| Felt understeer / felt oversteer | What the car did | Validates the understeer and spin detectors. |
| Felt lock-up / felt wheelspin | What you felt | Validates those detections. |
| Assist helped | The trim was good | Tells us which interventions work. |
| Assist felt wrong (then brake, throttle or steering) | A trim was unwanted | Finds false positives, invisible in the data. |
| **Shift too early / too late / missed / wrong shift** | How an auto-shift felt | Judges Section 11 live, since there is no dry run. |
| **Clutch macro failed** | A Forza clutch shift did not go through | Finds timing problems in 11D. |
| Input lag felt | Stream or controller lag | Separates latency from assist problems. |
| Lifted or coasted on purpose | Driver intent | Otherwise looks like an assist effect, and matters most for judging Fuel Save. |
| Slow on purpose (traffic, safety car, learning) | Unrepresentative lap | Keeps slow laps out of baselines. |
| Ignore this lap | Lap unusable | Removes laps we cannot judge. |
| Paused or away | Game paused or you left | Timing breaks. |
| Restarted or rewound | Session reset or flashback | The game reports flashbacks, this covers restarts. |
| Free note (short text or voice, added after the run) | Anything else | Catch-all in the review screen. |

**Session setup card** (once per run, defaults remembered, one tap if nothing changed). Only what the UDP does not give: controller or wheel and whether input is streamed, in-game settings the telemetry does not expose (any tyre-wear or fuel-burn rate setting, damage setting, difficulty; confirm against what the spec exposes so we ask only for the rest), track conditions note, the purpose of the run, and the manual entries for any unreadable field (2.2).

**Debug controls**

| Control | Why |
|---|---|
| Per-feature switches: peak cap, ramp, lock trim, wheelspin trim, understeer trim, spin trim, lift-and-coast, auto-shift | Each feature's effect can be measured by turning it off for a lap. |
| Assist off for this lap | A clean unassisted baseline in the same session, tyres and conditions. |
| Mode picker with level (− to +++, 10D.0) | Every change is logged as "by driver" or "by app". |
| Live nudge controls ("earlier" and "later" in small steps) for auto-shift rpm and the lift distance | Tune live and log the change, no rebuild. |
| Condition schedule: optional automatic alternation of mode or assist state lap by lap in random order (off by default) | Removes the order confound (1.5). |
| Live view of raw detector inputs, the current forecast with its sample count, and the last shift decision | Shows why something fired, during the run. |
| Tuning screen, `tuning.json` reload, reset buttons (2.2) | Changes without a rebuild. |
| Export and share the run as one file with one tap | Bulk runs must not end in a pile of files. |

**What the telemetry already tells us (the screen never asks):** collisions and flashbacks, damage changes, invalid laps, pit status, safety car, weather, temperatures, compound and age, race length, gaps to cars ahead and behind, per-wheel wear.

Done when: every button above stores a marker with lookback in the events log, the review screen edits them, and the export is a single file.

### 10D. Mode rework

**Intent and success measures** (proposed numbers, you decide, all tunable):

| Mode | Intent | What changes | Success measure |
|---|---|---|---|
| Push | Fastest lap, safety only | Only the safety trims (lock, wheelspin, spin). No shaping, so it is a clean reference for every comparison. | Lap time equals the unassisted driver within noise. |
| Tire Save | Less wear per lap at nearly no lost time | Works today (about 20% less wear), so refine carefully and keep what works (10D.2). | Wear per lap on the same compound at least 15% below Push, at most 0.1 s per lap slower. |
| Fuel Save | Reach the finish on the fuel available at the least lost time | Replace the throttle cap with a fuel-target controller (10D.1). | Burn within 2% of target, lap-time loss at or below the pace budget. |

#### 10D.0 Mode levels (− / base / + / ++ / +++), new modes and decided defaults
You asked for a simple "give me more or less" control, so every mode gets a level. On the HUD each mode card has its own **−** and **+** buttons next to its name (for example `Fuel Save ++`). Tapping a card selects the mode at the level it was last used. The same two actions can be put on controller buttons in the Controls screen (11H).

**Rules**
- Level steps are − (gentle), base, +, ++, +++. Push has only −, base and +.
- A level change is blended over a short time (tunable, default 1.0 s) so the pedals never jump. Changes are logged with the mode, the level and who made it (driver, Target mode, or an accepted suggestion).
- The effect of a level is read from the level table below (in the registry, editable in the settings panel as a grid). The forecast shows the measured effect of a level once at least 2 clean laps exist in it; until then it shows the design target in grey with "not measured". The learner never extrapolates beyond the levels it has measured.
- All numbers below are design defaults, relative to your own lap time and burn. Only the Tire Save base row is based on logs (two laps, low confidence).

**Fuel Save levels** (replaces the old 0.88 throttle cap)

| | − | base | + | ++ | +++ |
|---|---|---|---|---|---|
| Target saving against Push burn | 2% | 4% | 8% | 12% | 16% |
| Most lap time spent lifting (share of reference lap) | 2% | 3.5% | 7% | 10.5% | 14% |
| Pace budget (most lap time you give up, share of reference lap) | 0.10% | 0.15% | 0.30% | 0.50% | 0.80% |
| That budget on a 70 s lap | 0.07 s | 0.10 s | 0.21 s | 0.35 s | 0.56 s |

Where the numbers come from: a lifted second saves about 0.021% of the tank against an average burn of about 0.0186% per second at this track (1.3), so the saving is roughly 1.13 times the share of lap time spent lifting. The time cost of about 0.15-0.2 s for 8% (1.3) is an estimate, not validated. Cost is not linear: the controller takes the cheapest zones first (end of the longest straights), so the higher steps cost disproportionately more, and the pace budget is the hard ceiling. If the zones cannot deliver the saving inside the budget the HUD says so (10D.1 step 6).

**Tire Save levels** (base row = the behaviour that worked in Session B)

| | − | base | + | ++ | +++ |
|---|---|---|---|---|---|
| Throttle peak in corners | 0.98 | 0.96 | 0.94 | 0.92 | 0.90 |
| Throttle ramp per second | 5.0 | 3.5 | 3.0 | 2.5 | 2.0 |
| Brake peak | 0.96 | 0.92 | 0.90 | 0.88 | 0.85 |
| Exit shaping strength (10D.2) | x0.5 | x1.0 | x1.25 | x1.5 | x2.0 |
| Steering smoothing (10D.2, rate limit) | off | off | off | light | medium |
| Target wear saving against Push | about 10% | about 20% (measured, 2 laps) | 25% | 30% | 35% |

The straight-line bypass (full throttle on clean straights) stays at every level. The + steps beyond base are untested and will probably cost lap time; the data will show it. The existing `tireSave*` and `fuelSave*` fields in `AssistTuning` become the base column so nothing already saved is lost.

**Push levels**

| | − | base | + |
|---|---|---|---|
| Safety trim thresholds (lock, wheelspin, spin) | x0.9 (trims earlier) | x1.0 | x1.1 (trims later) |
| Shaping | none | none | none |

Push + only relaxes the safety thresholds by 10% and never beyond the static per-game limits. This is the lowest-priority ladder and can be left out of the first build without affecting the rest.

**New modes** (all with the same − to +++ steps)
- **Balanced (race pace):** Tire Save and Fuel Save together, each one step lower than the level you chose. Balanced base = both at −, Balanced + = both at base, Balanced ++ = both at +, Balanced +++ = both at ++. No extra tables. For the long middle of a race where you want a little of both.
- **Cruise:** for safety car, virtual safety car, formation lap, in-lap, out-lap or a damaged car. Heavy lifting and gentle pedals: Fuel Save at +++ with a pace budget of 5% of the reference lap at base (3% at −, 8% at +) and Tire Save at ++. The app suggests it when the game reports a safety car (10D.4) and never selects it by itself.
- **Target (auto level):** you pick the goal, the app picks the level. Goals: "finish on the fuel I have", "make this set last N laps", or both. Each lap it compares the measured burn and wear with what the goal needs and moves the level at most one step per lap, only after the average of the last 2 laps says so (tunable), inside a window you set (default − to ++). The HUD shows "Target: Fuel Save ++ (auto)" and a one-tap freeze. This is a mode you choose, so it does not break the rule that the app never switches modes on its own (10D.4); plain modes never change by themselves.

#### 10D.1 Fuel Save as a fuel-target controller with lift-and-coast
Your idea (compare recent lap times on the compound, then lift and coast an amount that does not lose too much time) is possible and implementable with data the app already has. It is a medium-sized piece of work.

1. **Fuel target.** Required burn per lap = (fuel now - reserve) / laps remaining, using the race distance (10B) and any planned stop. Deficit = recent measured burn minus required burn. If the deficit is zero or negative the mode does nothing.
2. **Pace reference.** The median of the last X clean laps (X is a tunable) on the current tyre set (no marker, no invalid lap, no safety car, not an in-lap or out-lap), corrected for fuel load and tyre wear using slopes learned from the same logs. While the slopes are unlearned the app says so and uses the uncorrected reference.
3. **Pace budget.** The most lap time the controller may give up, as a share of the reference lap, set by the level (10D.0) and shown on the HUD. You can override it in seconds in the settings panel. The controller never plans above it.
4. **Where to lift.** From your own recent laps the app builds a braking map by lap distance: for each corner, the median distance where braking starts. A lift zone starts a set distance before the brake point and ends at it, so you still brake where you normally brake. Zones are ranked by speed at the brake point. The end of the longest straights costs the least time per unit of fuel saved, so those are used first, and lower-speed zones only if the deficit is not closed.
5. **How much.** Lift distance per zone is chosen so the fuel saved (from the learned burn-against-throttle table, 1.3) closes the deficit while predicted time cost (from measured coast deceleration at that speed) stays under the pace budget. After each lap, measured fuel and lap time correct the model. Single laps are noisy (a tenth or two), so it adjusts slowly on the average of several laps.
6. **If it cannot be done.** When the deficit cannot be closed inside the pace budget, the app shows the needed saving, the achievable saving and the time cost, and suggests the options (accept a slower budget, plan a stop). The driver decides.
7. **Smooth and predictable.** Throttle comes off with a short ramp, at the same places every lap, and is handed back the moment you brake. Zones are visible in a list or track view and each can be switched off by a tap.
8. **Safety and exceptions.** No lifting when the car is turning hard, when you are already off the throttle, in the wet (until validated), under safety car or in the pit lane, or when a car close behind is within a gap you set (defending; from the Lap Data gaps in 10A). One tap disables lift-and-coast immediately.
9. **Manual fallback.** Fixed lift distance per zone, entered by hand, replaces the controller. The live nudge control (10C) changes the lift distance in steps.

Needs: track ID (10A), lap distance (already logged), brake onset per lap, fuel per packet (already logged), clean-lap flags (10C). Practical limits: it works only after a few clean laps have built the braking map, and the savings and time costs in 1.3 are estimates from a small sample until the bulk runs confirm them.

Other fuel levers, logged only in this section (no control until the data supports it): the game's fuel mix setting and ERS deploy mode. Both are now parsed (10A). Whether the app can change them through the controller buttons it already sends is to be checked first; no claim is made here.

#### 10D.2 Tire Save: better throttle shaping out of corners
It worked with a light touch. Each idea below is tested against the current version:
- **Exit shaping scheduled by steering angle and rear slip,** not a flat peak and ramp. Allowed throttle is a smooth function of how much steering is applied and how much the rear is sliding, so throttle opens progressively as the car straightens and is fully open on the straight (the existing straight bypass stays).
- **Temperature-aware strength.** Tyre temperatures are now parsed (10A). Forum posts report wear rising sharply when tyres run hot (unconfirmed by our data), so shaping tightens while a tyre is above its working range and relaxes otherwise. The working range is learned per compound from the logs.
- **Brake release smoothing on corner entry** to cut front wear (front right was the worst wheel in Session A, not yet checked for Session B). Trail-brake detection already exists and can drive it.
- **Optional steering smoothing** (rate limit) as a separate switch, off by default, judged on its own in the bulk runs. The steering path exists but is switched off today.
- **Earlier upshifts in low gears while wheelspin trims are firing** (see 11E).
- Per-feature switches (10C) so each piece is measured separately. All gains are tunables (2.2).

#### 10D.3 Push
Remove any shaping and keep only the safety trims, so both save modes compare against a clean baseline on the same compound, race length and weather.

#### 10D.4 Mode and level suggestions (suggest only, except Target mode)
The app may recommend a mode and level from the forecasts (for example "fuel short by 0.4 laps to the finish, Fuel Save + would close it, not yet measured" or "this set needs Tire Save ++ to reach lap 38") and shows it as one tap to accept. It never switches a mode or level on its own, with one exception: Target mode (10D.0), which you select and which moves the level inside the window you set. Every mode and level change is logged as made by the driver, by Target mode, or as an accepted suggestion.

Done when: Push applies only safety trims, Tire Save and Fuel Save run as described, every mode has working −/+ levels on the HUD, every trim and lift is in the log with its predicted effect, and the old Fuel Save cap is available behind a debug switch for one round.

### 10E. Learner, forecast and bug fixes

| Fix | Why |
|---|---|
| Learner baseline: skip lap 1 and partial laps, ignore laps with `fuel_clean=false` or `tire_clean=false` or a marker, require at least 2 clean Push laps (`MIN_PUSH_SAMPLES`) before learning any multiplier | Findings 3 and 8. |
| Remove default mode multipliers from the forecast until measured. Show "unmeasured" instead of a saving the data has not shown | Finding 2. This is the placeholder rule in practice. |
| Damp the tyre wear trend when few laps are available, and use the compound and race-length model from 10B | Finding 4. |
| Fuel-corrected lap-time tracking per lap | The signal for the tyre cliff and for judging modes fairly (the car loses about 1.3% fuel per lap). |
| Keep the old Fuel Save cap behind a debug switch for one round | So old and new behaviour can be compared in the same data. |

Done when: no forecast shows a mode saving that has not been measured, and lap 1 never enters a baseline.

### 10F. Batch analysis, export and high-volume testing

The plan is many runs, in bulk and in parallel, instead of individual controlled runs. Volume only works under these conditions:
- **Every run describes itself.** The app records the context automatically (10A), so no hand-written notes are needed.
- **Bad laps are removed by markers and automatic flags,** not by judgement afterwards.
- **Conditions vary independently of each other.** A fixed order (Push, Tire Save, Fuel Save) mixes mode up with lap number. The random or alternating schedule in 10C lets volume cancel this out.
- **One export per run:** one file with the full raw capture, CSV, events, markers, setup card, tunables and build version.
- **One batch tool** (`tools/analyze_batch.py`, alongside `analyze_log.py`): point it at a folder of runs and it merges everything and produces tables per compound, per race length, per mode and per weather, with flagged laps excluded and the number of laps behind each figure. It also reports each mode against its success measure (10D), re-checks the burn-against-throttle table (1.3) and the coast deceleration figures, and produces the shift report from 11F.
- **Long runs:** the batch tool reads the compressed, multi-part CSV of a run as one run (linked by run ID), reports per-stint tables for races with several stints, and reports log size, battery and temperature per run so the soak run (2.5 rule 10) can be judged.
- **Check early.** Do a few runs and check the data before generating a large volume. If a field is missing from every log, volume will not fix it.


Done when: the tool reads a folder of exports and prints the tables above with lap counts.


### 10G. Settings panel and tunables registry (build this first)

Every other part registers its numbers here, so this is built before the rest of Section 10. Today the settings live in one large `AlertDialog` (`SettingsAndProfilesDialog`, about 400 lines) plus `GameProfileDialog`. Both are replaced by one full-screen **Settings** screen you click into from a gear on the HUD and from the home screen.

**Registry first, screen second.** The screen is generated from the tunables registry (2.2): each entry has key, group, label, unit, type, default, minimum, maximum, step, default label (2.2), "applies" (live, next lap, next session), "safe while driving" and a description. A new tunable added in code appears in the panel, in the backup, in `tuning.json` and in the log snapshot with no extra UI code. Custom widgets exist only where a plain row is not enough (the mode level grid, the controls screen, the clutch timeline).

**Layout (landscape, one thumb)**
- Left rail of categories, search box on top, a "Changed only" filter and a profile switch (EA F1, Forza Motorsport, Forza Horizon, DiRT / WRC / GRID, Generic). Where it makes sense a "this car" scope overrides the game default (clutch timings, shift fallback rpm), keyed by the car ID from telemetry.
- Each row: name, current value, **−** and **+** step buttons (hold to repeat), tap the value to type it, a slider where the range is short, a dot when changed, the default with its label ("community value, unverified"), a reset arrow, and an (i) with the description and which feature uses it. A "suggested from your laps" chip appears when the app has one (2.6).
- Edits apply immediately where the row says "live". Rows marked "next session" say so. Values are clamped to their minimum and maximum, so a slipped thumb cannot enter nonsense.
- **While driving** (game reports race on and speed above a small threshold): controls, binds, transmission mode, input rate, backup and restore are locked ("change this in the pits or paused"). Everything else can be changed and is logged. This stops a mid-lap mistake that would stop the shifter.
- **Undo last change**, **Revert changes since session start**, per-tunable, per-feature and global reset (confirmation-gated, as today).
- **Favourites:** star up to 8 tunables and they appear in a **quick-tune drawer on the HUD** with the same −/+ steps (typically auto-shift rpm offset, clutch release delay, lift distance, mode levels). The drawer never blocks the pedals.
- **Setups:** save the whole set of values as a named setup ("Red Bull Ring dry", "Endurance"), load it by name, export it, optionally assign it to a track ID so the app offers it when that track starts.

**Categories (everything I think you may want to change without a rebuild)**

| Category | What is in it | Why |
|---|---|---|
| Auto-shift | On/off, rpm offset and nudge step, upshift rpm per gear (fallback), which gears may auto-shift, minimum throttle, minimum speed, minimum interval, hold after your downshift, latency override, rev limiter protect, braking-zone check, audit settings (11G), kill switch position | The shift point depends on car, gearbox and conditions. |
| Clutch and macro (Forza) | Transmission mode, preset, all timings in 11D.1, clutch threshold, closed-loop on/off, timeouts, a timeline picture, **Test shift** and **Calibrate** buttons | Clutch hold and release timing is the first thing you will tune. |
| Controls | Button binds (11H) | No rebuild to change a button. |
| Modes and levels | The level grids in 10D.0, level blend time, Target window, suggestions on/off | Your pace and fuel numbers will change as you learn. |
| Fuel | Reserve, finish margin, laps in the pace reference, lift min/max/step, ramp, gap-behind threshold, old Fuel Save cap debug switch | Endurance fuel margins differ from sprint. |
| Tyres | Wear prior, cliff and dead wear per compound, compound code names (editable, "unverified"), temperature range, window sizes (2.5 rule 3) | Priors are placeholders until measured. |
| Race plan | Stops, stint targets, finish margin defaults, safety car handling | Plan card defaults. |
| Safety trims | Brake lock, wheelspin, spin and understeer thresholds per game, confirm times (60 ms), strength | Today these are code constants or partly in the profile dialog. |
| Link and latency | **Mute stream audio** switch (see below), data-age thresholds (150, 400, 100 ms and the 2 s recovery), media diet and bitrate cap, input rate 125/250 Hz, Wi-Fi lock, UDP port and bind IP | Existing settings moved into one place. |
| HUD and voice | Rows shown, text size, units (m/s or km/h, kg or %), fuel and tyre callout thresholds (today 4/2 laps and 3/1 laps), each voice line on/off, volume, haptics, shift light thresholds, keep screen on | Comfort and readability during a long race. |
| Phone health | Battery and temperature warning thresholds, keep-awake | 2.5 rule 9. |
| Markers and test | Lookback options and default, condition schedule, debug switches | 10C. |
| Logging and storage | Raw capture policy and size cap, CSV rate and part length, retention, free-space guard, track names table | 10H. |
| Backup and restore | Backup now, auto-backup rules, restore, reset, folder check | 10H. |
| About | Build version, packet rates, parse status of each F1 packet, "export diagnostics" | Support. |

**Mute stream audio.** A plain switch in Link and latency that mutes the game audio coming through the stream (the same speaker mute the media diet already uses internally) and saves its state. It does not touch the voice bank callouts, which play through their own player. Media diet itself is left as it is for now.

Not a tunable, on purpose: the single-player confirmation and `SessionGuard`. They stay a per-launch confirmation as required by `INSTRUCTIONS.md`.

Implementation notes: the registry and the value store are pure Kotlin (no Android imports, unit tested); saving goes through the existing `saveAsync()` pattern so `drift-input` never touches preferences or files; the loop reads an immutable snapshot of the values (the way `PedalShapingCache` works today), swapped atomically when something changes.

Done when: every Section 10 and 11 tunable is editable in the panel, the panel opens from the HUD in one tap, a changed value takes effect live where it says so and is in the next log snapshot, the favourites drawer works, and unit tests cover bounds, defaults, reset and round trip.

### 10H. The Downloads/StintPilot folder: save, backup, restore

The logs already go to `Downloads/StintPilot/` through `MediaStore`. This part makes that folder the app's home for everything you may want to keep or edit.

**Folder layout**

| Path | Contents |
|---|---|
| `runs/<stamp>_<track>_<mode>/` | One folder per run: events, packets (compressed parts), raw capture, markers, setup card, tunables snapshot, export file. Track name comes from the track names table, seeded from the F1 25 track list in Appendix A (confirmed from the spec) and editable. |
| `backups/` | `stintpilot_backup_<stamp>.json` (see below). |
| `tuning/` | `tuning.json` (every tunable, current value) and `tuning_reference.txt` (one line per key: unit, range, default and its label, description). |
| `setups/` | Named setups from 10G. |
| `learned/` | Learned data per game, car and track: gear ratios and power curves (11A), braking maps (10D), tyre models (10B), mode level measurements. |
| `state/` | The per-lap race checkpoint (2.5 rule 8). |
| `exports/` | Zips made by "Export run". |

Existing flat log files from older versions stay where they are and still work with `analyze_log.py`.

**Backup (`schema` 2)**
- The envelope from Section 8E grows: it keeps assist limits, profile overrides, strategy learning and controller settings, and adds `tunables` (every registry key, so future tunables are backed up automatically), `bindings`, `modeLevels`, `setups`, `favourites`, `trackNames`, `learned`, `racePlans`. Unknown keys are preserved on a round trip. A schema 1 file still restores (migration step, unit tested).
- **Backup now** button; **auto-backup** at app start, at session end and after a settings change (at most once per 30 s); keep the last 10 plus one per day for 14 days (tunable). Written off the input thread, to a temp file and then renamed, so a crash never leaves half a file.
- **Restore** lists the backups in the folder (no file picker needed) or opens the picker for a file from elsewhere. It shows a **preview with a diff**: how many values change, which ones, and which sections are present, then Replace or Merge per section as today. Before any restore or reset the app makes a `pre_restore` backup, so there is an **Undo restore**.
- Logs are not in the backup by default; a checkbox adds the learned data and, separately, the runs.

**tuning.json (edit on the phone or the PC, reload with one tap)**
- The app writes `tuning.json` whenever a value changes. You can edit it in any text editor, then tap **Reload from file**. The app shows the diff, applies what is valid, rejects out-of-range values with the reason, and logs old value, new value and source "file" (2.2).
- If the file is newer than the last in-app change, the app asks which one wins instead of overwriting either.

**Android folder access (documented as supported, with a self-test anyway)**
- Confirmed from the Android documentation (Appendix D): an app can ask the user once for a specific folder with `ACTION_OPEN_DOCUMENT_TREE`, keep the grant with `takePersistableUriPermission`, and then list, read, create and update files in it with `ContentResolver` and `DocumentFile`, including files another app created or edited, on Android 14, 15 and 16. The restriction since Android 11 is only against granting the `Downloads` root itself, so the user picks the `Downloads/StintPilot` folder (the subfolder), never `Downloads`.
- Fallback chain: (1) the persisted folder grant for `Downloads/StintPilot`; (2) `MediaStore` for files the app created itself (as `StintLogSink` does today); (3) the app's own files folder. The app uses the first route that works and tells the user which one is active.
- A **Folder check** button in Logging and storage writes, reads back, renames and lists a test file through each route and shows which ones work on this phone (the log header says Android 16, Xiaomi 23090RA98G). Nothing can be tested locally, so the first run on the phone proves it.

**Storage manager:** sizes per run, sorted, select and delete, "keep last N runs", free-space readout, projected size of the current race (2.5 rule 7), and auto-delete age (10A).

Done when: Backup now writes a file you can see in the folder, Restore previews and applies it with Undo, `tuning.json` round-trips an edit made outside the app, the folder check reports each route, an app restart mid-race resumes from the checkpoint, and unit tests cover schema 1 to 2 migration, merge and replace, bounds rejection and atomic write.

---

## Part 4. Section 11: Auto-shift (upshift only)

Scope: upshifts only. You always handle downshifts. It works like a semi-automatic: it upshifts by itself at the right moment, and your own shift press always wins. F1 first (no clutch), then Forza with its two clutch modes. It goes live from the start (2.3).

### 11A. Data the shifter needs (all learned live, cached per car)
- **Gear and rpm at all times** from the car telemetry (already read), with the rev limit and idle rpm from Car Status (10A).
- **Gear ratios** from telemetry: the ratio between gears is the rpm-per-speed value of each gear (1.7 has the F1 values). Learned as each gear is used, cached per car ID (10A). Until a gear has been used, its ratio is unknown and the shifter does not shift out of the gear below it by calculation: it falls back to the fixed rpm for that gear (below).
- **Power curve:** F1 gives engine power directly (ICE plus MGU-K, 10A); Forza gives power and torque in its telemetry. The app bins power by rpm at full throttle, per car, and keeps the curve with its sample count. The curve is kept separately for each fuel mix and for MGU-K deploying or not, because those change the power the engine makes. A sample is only added when throttle is at full, the car is not braking and wheelspin or lock trims are not active.
- **Fixed-rpm fallback per gear** (a tunable, 2.2): the upshift rpm used when the curve or ratio is not learned. F1 default: about 12,500 rpm, measured from the logs (1.7). Forza default: learned at first use from the car's rev limit, shown as unmeasured until then.

### 11B. When to shift
1. **Crossover rule.** Shift when power at the predicted post-shift rpm is at least the power at the current rpm. Peak power is not the target (1.7). The rpm used is the baseline crossover plus the session offset kept by the self-audit (11G).
2. **Predicted rpm.** Trigger on the rpm expected at the moment the shift takes effect: rpm plus the recent rpm rate times the total delay (telemetry delay plus the press-to-gear-change delay). The press-to-gear-change delay is measured on every shift (press time to the gear change in telemetry) and kept as a running median. A manual override value exists (tunable).
3. **Gate:** auto-upshift only when the throttle is above a set level (tunable, design default 90%, not yet measured), the car is not braking, and speed is above a set minimum. The rev limit is always protected: at the limiter it shifts whatever the throttle.
4. **No shift in the last gear** (max gears from 10A) and none above the highest learned gear.
5. **Hysteresis and lockout:** after any shift, no new auto shift until the telemetry shows the new gear and a minimum interval has passed (tunable). A shift that was sent but not confirmed within a timeout is logged as missed and the lockout ends.
6. **After your downshift:** auto-upshift is held until you are back on throttle and a minimum time has passed (tunable). This stops an immediate re-upshift into a corner.
7. **Optional braking-zone check:** when a learned braking zone (10D) is within a set distance, do not upshift unless rpm is near the limiter.
8. **Live nudge:** "earlier" and "later" controls change a global rpm offset in small steps (tunable step), logged as a tunable change.

### 11C. Overrides, safety and kill switch
- **Your press always wins.** A manual upshift press is passed through at once, in any state: whatever the app is doing, whatever the gate, the lockout or the clutch macro.
- **No double shifts.** If your press and the auto decision fall in the same moment, only one shift is sent, and the lockout starts from it.
- **Kill switch:** a large auto-shift on/off button on the race HUD and in the debug screen. Off means the app sends no shift of its own.
- **Automatic suspension** while telemetry is stale (the existing latency gate, data-age check) or the game is paused, and the app says so on the HUD. It resumes when the data is healthy.
- **Single-player only:** gated by the existing `SessionGuard`.
- **Shift button mapping is required.** The shift-up (and for Forza, clutch and shift-down) buttons are set by you in the Controls screen (11H), with a Learn button and no rebuild. The feature cannot be switched on until they are set, so the app never guesses a button.
- **Manual fallbacks:** fixed rpm per gear, a global rpm offset, a latency override, and the on/off switch (all tunables, 2.2).

### 11D. Forza: manual and manual with clutch
Two Forza transmission modes are supported, selectable in the app (the app does not read the game's setting, so you pick the one you are using).

- **Manual (no clutch):** the app sends the shift-up press at the decision point. Your shift-down press passes straight through.
- **Manual with clutch:** the app runs a macro:
  - **Auto upshift:** press the clutch, wait for the clutch to engage, press the shift button, wait for the gear change, release the clutch.
  - **Your downshift press:** the app intercepts it, presses the clutch first, then sends the shift-down press, then releases the clutch. This delays your downshift by the clutch-press delay (tens of milliseconds, shown in the UI).
- **Closed loop first.** Forza telemetry reports the clutch value and the gear, so the macro waits for them (clutch above a threshold before the shift press, gear change before the release) instead of using fixed times. Fixed times are the fallback if the clutch value is not readable.
- **Fixed-timing presets, selectable in the app:** Race gearbox, Sport, Street (stock). Each preset carries the full timing set in 11D.1 (lead, hold, release delay and more), all editable in the Settings panel.
- **What the research found:** there is **no official or reliably published timing** for clutch press, shift press and clutch release in Forza Motorsport, and no reliable evidence that the needed sequence changes with gearbox upgrades. Community reports suggest about 50-75 ms from clutch press to shift press and about 100-175 ms before releasing the clutch, with a race gearbox needing less. Treat all of it as **unverified starting values**; they may be wrong for your car. The calibration routine and closed loop (clutch value and gear from telemetry) are the primary method, the presets are only a fallback. The official default gamepad layout is **Shift Up = B, Shift Down = X, Clutch = LB**, and the clutch is a digital button (not an analog trigger), so the release ramp (11D.1 item 4) stays 0 unless you map the clutch to a trigger. The Controls screen offers a one-tap "Forza defaults" suggestion but never applies it by itself (11C). The scaling of the Forza `Clutch` byte is not documented, so read its observed range before using it as a percentage.
- **Calibration routine:** a built-in test that runs the macro at decreasing delays on the current car and keeps the shortest delays that reliably give a clean gear change (checked from telemetry), per car. The results fill the preset's tunables.
- **Manual fallbacks:** every timing in 11D.1, the clutch threshold, the button mapping and a "macro off" switch.

### 11D.1 Clutch macro timing (all editable in Settings, all per car if you want)
Where the clutch is held and released is the part most likely to need tuning, so every time is a tunable with a minus and plus step, a timeline picture and a live nudge.

**The macro, in order, with each time**

| # | Tunable | Meaning |
|---|---|---|
| 1 | Clutch lead (ms) | Clutch pressed, then wait this long before the shift press. |
| 2 | Shift hold (ms) | How long the shift button is held down. |
| 3 | Clutch release delay (ms) | From the shift press to releasing the clutch. This is the "clutch hold" time after the shift. |
| 4 | Clutch release ramp (ms) | Only when the clutch is bound to an analog trigger: how long the release takes. 0 for a button (a button cannot ramp). |
| 5 | Downshift clutch lead (ms) | Same as 1 but for your downshift that the app intercepts. Separate because downshifts often need more time. |
| 6 | Throttle lift during upshift (ms and amount) | Optional brief throttle lift while the clutch is down. Off by default. |
| 7 | Closed-loop confirm threshold | Clutch value above which the shift press is allowed, and the gear change that allows the release (11D). |
| 8 | Macro timeout (ms) | After this long with no gear change the macro releases everything and logs "macro failed". |
| 9 | Cooldown after macro (ms) | No new auto shift for this long. |
| 10 | Pass-through while macro runs | Your own presses: always win (11C). |

**Timing resolution.** Times are rounded to the input tick (4 ms at 250 Hz, 8 ms at 125 Hz, from the input rate setting) and the Settings panel shows the rounded value. The shift hold has a lower limit of about two game frames (30 ms) because a press shorter than the game's input poll can be missed; this limit is a tunable too. Stream delay shifts all buttons by about the same time, so the relative timing you set is what the game sees, but stream jitter can blur a very short gap, which is one more reason to use the closed loop first.

**Preset defaults** (community values, unverified, from the reports in 11D; the calibration routine replaces them per car)

| Preset | 1 Clutch lead | 2 Shift hold | 3 Release delay | 5 Downshift lead |
|---|---|---|---|---|
| Race gearbox | 20 ms | 50 ms | 80 ms | 30 ms |
| Sport | 55 ms | 60 ms | 120 ms | 65 ms |
| Street (stock) | 75 ms | 80 ms | 160 ms | 85 ms |

**Tools in the panel**
- **Timeline view:** the five phases drawn to scale with the milliseconds on them; drag a segment edge or use the −/+ buttons.
- **Test shift:** runs the macro once on demand (with the car stationary in neutral or in the pits only, enforced by speed) and logs the clutch value, gear change and delay, so you can try timings without a race.
- **Calibrate** (11D): fills 1 to 3 per car from measured clean shifts.
- **Live nudge** on the HUD: "release earlier / later" moves 3 by a small step (tunable, default 10 ms) and logs it as a tunable change. After a "clutch macro failed" marker (10C) the panel shows the timings used in the last 5 macros next to the failure.

### 11E. Mode integration
- **Push:** shifts at the crossover (11B).
- **Tire Save:** an earlier-upshift offset in low gears (an rpm reduction per gear, tunable) applied only while wheelspin trims are firing, so less torque reaches the rear wheels. This is the plausible tyre benefit; it is tested in the bulk runs, not assumed.
- **Fuel Save:** no short-shift offset by default. In F1, burn at full throttle does not depend on rpm (1.3), so a short shift is unlikely to save fuel there. The offset exists as a tunable so it can be tested at partial throttle, and it is judged from the data.
- Mode offsets are logged with each shift so their effect can be measured.

### 11F. Logging and UI
- **Every upshift is logged:** auto or manual, gear from and to, rpm at the decision, predicted rpm at actuation, rpm at the gear change, press-to-gear-change delay, throttle, speed, the learned crossover rpm used, mode, active offsets, and (Forza) the macro timings and clutch value.
- **Missed or failed shifts** (sent but not confirmed, clutch macro timeouts) are logged as events.
- **Audit events** (11G): one `shift_audit` line per audited shift (gear, shift error, valid or excluded and why) and one `shift_adjust` line per adjustment (pool, median error, old and new offset, reason).
- **UI:** gear and rpm display with a shift indicator on the race HUD, a large auto-shift on/off button, and an auto-shift tuning screen (11A-11E and 11G tunables) with the audit panel (11G). Markers "shift too early / too late / missed / wrong shift" and "clutch macro failed" are in 10C.
- **Shift report in the batch tool (10F):** per gear, decision rpm against the learned crossover, delay statistics, lost-time estimate, manual against auto, missed shifts.

Done when: in a Push race on F1 the app upshifts by itself every gear, your manual press always works, the kill switch stops it, every shift is in the log with the data above, and all settings change without a rebuild, and the self-audit in 11G is running. For Forza: both transmission modes work with the selectable presets and the calibration routine.

### 11G. Self-audit and adaptive shift timing

Goal: keep the shift point right as conditions change during a race (engine wear, ERS and fuel mix state, temperatures), without the shift point wandering from shift to shift. The app checks its own shifts as it goes, collects a few, judges them together, and only then adjusts, by a small bounded amount.

**Two layers**
1. **Baseline (slow):** the learned crossover per gear from the power curve and gear ratios (11A), cached per car. It is updated between sessions from reviewed data, not during a race.
2. **Session offset (bounded):** one global rpm offset applied on top of the baseline. It is changed only by the audit below. Optional small per-gear trims are allowed only once a gear has enough audited shifts (tunable, so normally across sessions, not within a short race).

One global offset is used because wear, ERS and fuel mix change the engine for all gears at once, and because a short race gives too few shifts per gear for per-gear adjustment: about 7 or more upshifts per lap means about 5 per gear in a 5-lap race but about 70 per gear in a 70-lap race. Per-gear trims therefore become usable in long races; the minimum-samples tunable decides when, and the pool size N should be raised for long races (the default scales with laps, see Part 5).

**What is measured for every shift (shift error)**
- Shift error e = (power after - power before) / power before. Power before is the mean total power (F1: ICE plus MGU-K; Forza: the power field) over a short window ending just before the shift press. Power after is the mean over a window starting after the gear change has settled. Both windows are tunables.
- At the ideal shift point power before and after are equal, so e is close to 0. If e is clearly negative the shift was too early. If e is clearly positive it was too late (the old gear was already past the point where the next gear pulls harder).
- Excluded from the audit (logged with the reason): shifts where throttle was not at full in either window, braking, wheelspin or lock trims active, ERS deploy state or fuel mix or DRS changed across the shift, a crash, off-track or ignore-lap marker, safety car, rain, pit lane, and shifts that carried a mode offset (Tire Save short-shift, 11E) unless compared against the expected error for that offset.
- Your own manual shifts count as audit samples too, tagged manual. They also test rpm values the auto-shift would not choose.
- If power is not readable or too noisy, the fallback measure is the ratio of acceleration after to before at similar speed. It is noisier, so it uses a larger pool and a wider dead band (tunables).

**The pool, the check and the adjustment**
- **Pool:** the last N valid shift errors across all gears (N is a tunable). A check happens only when the pool is full and N new valid shifts have come in since the last check. Nothing changes between checks.
- **Check:** take the median shift error of the pool. If it is inside the dead band, change nothing. If it is outside, move the offset one step: later when the median says too early, earlier when it says too late.
- **Step size:** proportional to the median error through a gain, never more than a maximum step per adjustment (tunable), and not before a cooldown has passed.
- **Range:** the total offset can never leave a window around the baseline (tunable range). If it reaches the edge the app stops adjusting, shows "at range limit" and suggests checking the curve and ratios.
- **After an adjustment** the pool is cleared, so the next check uses only shifts made at the new setting.
- **Damping:** if two adjustments in a row go in opposite directions, the gain is halved and the HUD shows "oscillating". Adaptation can be frozen with one tap.

**Curve drift audit (runs in any mode, including when shifts are not valid audit samples)**
- The app keeps a rolling pool of recent full-throttle power samples per rpm band and compares them with the baseline curve. A uniform power loss does not move the crossover, so the audit looks at the shape: the high-rpm band against the mid-rpm band.
- If the high band drifts away from the mid band beyond a tolerance for several checks in a row, and the fuel mix and ERS state have not changed, the crossover is recomputed from the live curve and the difference is fed into the session offset through the same step, range and cooldown limits.
- Engine component wear (10A) is logged with every audit so drift can be matched with wear in the batch tool.
- A pit stop or an engine-damage event triggers a re-check of the baseline.

**Sanity audits**
- Predicted against actual rpm after the shift. A consistent mismatch means a wrong gear ratio, so the ratio is relearned and the shift is flagged.
- Press-to-gear-change delay: the running median is updated and drift is logged.
- Missed-shift rate. Above a tunable limit, adaptation is suspended and the HUD shows a warning.

**Visibility and control**
- Audit panel: current offset and range, the pool contents (the last N shift errors), the last adjustment and its reason, and the state (Learning, Locked, At range limit, Oscillating, Suspended).
- Controls: freeze adaptation, reset offset to baseline, change the range, and the live nudge from 11B (a nudge sets the offset directly and clears the pool).
- Manual fallback: adaptation off, which means fixed baseline plus manual offset.

**Limits to know about**
- It depends on clean power readings. No log has contained the F1 power fields yet, so how noisy they are is unknown. The pool size, dead band, windows, gain and step are tunables, and the first runs after Section 10A will show the real error distribution (the batch tool reports it, 10F) so they can be set from data.
- The shift error is a measure of how close the shift was to the crossover and cannot by itself say how much lap time the shift cost.

Done when: during any race (a 5-lap test and a race of 20 laps or more both) the log shows a `shift_audit` line for every shift (valid or excluded with reason), adjustments occur only after a full pool and outside the dead band, the offset never leaves the range, and freeze, reset and range controls work.


### 11H. Controls screen: button binds without a rebuild
Button numbers are no longer set in code. Binds live in Settings, in the **Controls** screen, per game profile, saved in the profile, the backup and `tuning.json`.

**Two kinds of bind**
1. **What the app presses on the Xbox** (output): shift up, shift down, clutch. You choose one of the Xbox buttons the stream protocol carries: A, B, X, Y, LB, RB, L3, R3, View, Menu, D-pad up, down, left, right. If your clutch is on an analog trigger in the game, the screen has a "clutch is a trigger" option (LT or RT), which also enables the release ramp in 11D.1.
2. **What you press on the controller** (input), so the app knows when you shifted by hand and can intercept your downshift for the clutch macro: manual shift up, shift down, clutch. It is read from the physical pad, not from the game.

**Action binds (optional):** auto-shift on/off, mode next and previous, level + and −, shift earlier and later (the nudge). These are controller shortcuts that only exist while the app is on the HUD, and they never take a button away from the game unless you bind it.

**How you set them**
- **Learn:** tap Learn next to an action, then press the button on the controller. The app captures it from the physical pad and shows its name. Extra buttons that are not standard Xbox ones (paddles on some pads) are captured by their Android key code.
- **Output chips:** for what the app presses, pick the Xbox button from chips (you know which button the game uses).
- **Test press:** sends the output button for 100 ms so you can see the game react (for example in the garage).
- **Conflicts:** the screen warns when two actions use the same button, when an action button is also used by the game for something else you have bound, and refuses the Xbox/Guide button.
- **Required before use (11C):** auto-shift cannot be switched on until shift up (and for the clutch mode, clutch and shift down) are bound, so the app never guesses a button. The panel states which one is missing.

Implementation note: the existing button path ORs the pad's mask into the output; the shifter adds and removes bits in the same mask at the same point in the loop, so it adds no extra work on the input thread. The bind table is a small immutable array swapped atomically, like the other settings.

Done when: every bind above can be set, learned, tested and cleared in the panel, a change takes effect without restarting, conflicts are flagged, binds are in the backup and `tuning.json`, and a unit test covers the bind table, conflict rules and the mask logic.

---

## Part 5. Tunables registry (first list)

Every item is a tunable (2.2). Defaults are labelled as measured, game data, community or design default.

| Feature | Tunable | Default and its source |
|---|---|---|
| All | Per-feature on/off | On/off per feature, set by you |
| 10C | Marker lookback options (5, 10, 30 s) and default | 10 s, design default |
| 10B | Wear prior per compound and race length, cliff and dead wear, race-length scaling | Seeded from public figures and logs, labelled "learning" until measured |
| 10D.1 | Reserve | 3% (F1, from game data) |
| 10D.1 | Pace budget per mode level (share of reference lap) | Design defaults in 10D.0, not yet measured |
| 10D.1 | Laps in the pace reference (X) | 5 clean laps, design default |
| 10D.1 | Lift distance min, max and step, ramp time, gap-behind threshold | Design defaults, not yet measured |
| 10D.2 | Exit shaping gains (steering, rear slip), temperature range per compound, brake release smoothing, steering smoothing | Existing Tire Save values for the current behaviour, new ones design defaults |
| 11A | Upshift rpm per gear (fallback) | F1: about 12,500, measured from logs. Forza: learned at first use |
| 11B | Latency override (ms) | Measured per run, override optional |
| 11B | Minimum throttle for auto-shift | 90%, design default |
| 11B | Minimum speed, minimum interval between shifts, hold after a manual downshift | Design defaults, not yet measured |
| 11B | Global rpm offset and nudge step | 0 and a small step, design default |
| 11C | Shift-up, shift-down and clutch buttons | Required, set by you in the Controls screen (11H), no default |
| 11D | Transmission mode (manual, manual with clutch) | Set by you |
| 11D | Clutch threshold, macro timings per preset (full list in 11D.1) | Community values, unverified, replaced by the calibration |
| 11E | Per-gear short-shift offset in Tire Save and Fuel Save | Tire Save: design default, Fuel Save: 0 |
| 11G | Audit pool size N, dead band, shift error windows (before and after), minimum throttle for a valid sample | Design defaults, not yet measured. To be set from the first runs with power logged |
| 11G | Gain, maximum step per adjustment, cooldown, offset range | Design defaults, not yet measured |
| 11G | Curve drift tolerance and number of consecutive checks, missed-shift limit | Design defaults, not yet measured |
| 11G | Adaptation on/off, freeze, per-gear trims minimum samples | On, off, design default |
| 10A | Raw capture on/off, size cap, auto-delete age | On, design defaults |
| 10G | Favourites list, quick-tune step sizes, lock-while-driving speed threshold | Empty, design defaults |
| 10H | Auto-backup rules (count, daily keep), CSV part length (30 min or pit stop), raw capture policy (full, windowed, parsed only), full capture limit (20 min), window length around markers (30 s), free-space warning | Design defaults, not yet measured |
| 2.5 | Learner window (N clean laps, 8), finish margin (0.3 lap), phone battery and temperature warning levels, race checkpoint on/off | Design defaults, not yet measured |
| 10D.0 | Level tables for Fuel Save, Tire Save and Push (all cells), level blend time (1.0 s), Target window (− to ++), Target step rule (1 step per lap after 2 laps) | Design defaults, Tire Save base measured from 2 laps |
| 10D.0 | Balanced, Cruise and Target settings | Design defaults, not yet measured |
| 11D.1 | Clutch lead, shift hold, release delay, release ramp, downshift lead, throttle lift, timeout, cooldown, shortest allowed hold (30 ms), nudge step (10 ms) | Community values, unverified, replaced by the calibration |
| 11H | Every bind (outputs, inputs, action binds, clutch as trigger) | Required for shifting, set by you in the app |
| 11G | Audit pool size N for long races | Scales with race laps, design default, not yet measured |

---

## Part 6. Open items and how the code must treat them

Nothing here blocks the build. Each item says what the code does until it is settled.

**Confirmed (2026-12-12 research pass plus the capture)**
- Track ID 17 = Red Bull Ring; the full F1 25 track list is in Appendix A.
- F1 25 compound codes (actual and visual), Car Status power in watts, Car Telemetry clutch and gear, Car Damage engine wear offsets, Tyre Sets layout and the Event code list: Appendix A.
- F1 25 `sessionLength` is at byte 700, and its name does not map reliably to laps (1.6). Use `totalLaps`.
- Forza Motorsport Data Out has no total-laps field; default Xbox layout B / X / LB with a digital clutch; Android folder access via a persisted folder grant: Appendix B to D.

**Unverified: the code must not depend on these**
- **Live fuel mix change from the controller in F1 25:** treat fuel mix and ERS mode as read-only logged data (10D.1 already says this). ERS overtake can be bound to a controller button in the game, but the app does not press it.
- **No refuelling in F1 25 races** (medium confidence): the forecast must still work if a refuel is detected, using the existing refuel detection.
- **A universal tyre grip cliff:** stays a placeholder prior, replaced by measured laps (10B).
- **Forza clutch timings and gearbox dependence:** calibration and closed loop first, community presets as fallback (11D.1).
- **Session length enum to laps mapping and the enum value 6 (Long):** log the raw value, never map it.
- **Engine component wear offsets in the Car Damage packet:** the spec gives them (Appendix A) but every value in the capture was zero, so parse and log them with the plausibility check and mark them unverified in the log until a non-zero value is seen.
- **Restricted telemetry:** other drivers' Car Status, Car Damage and Tyre Sets values can be zeroed by their privacy setting. Do not treat every zero for another car as a measurement. The player's own car is not affected, and gaps come from Lap Data.

**Still needed from the driver, in the app (not from the coder)**
- Race lengths you plan to run, so the first long soak run (2.5 rule 10) uses a real one.
- Which Xbox button your F1 shift up is on in the game (set it in the Controls screen).
- The one-time folder grant for `Downloads/StintPilot` when the app first asks for it.
- A Forza test: car and transmission mode, so the clutch calibration has a known starting point.

---

## Appendix A. F1 25 UDP reference (everything the coder needs)

Source: the EA F1 25 Data Output specification (2025 format, packets little-endian and packed, no padding), cross-checked against a real capture from 2026-12-11. Always dispatch on packet format (2025), packet ID and packet version, and check the packet size before indexing. Header is 29 bytes: `0 u16 packetFormat, 2 u8 gameYear, 3 u8 major, 4 u8 minor, 5 u8 packetVersion, 6 u8 packetId, 7 u64 sessionUID, 15 f32 sessionTime, 19 u32 frameIdentifier, 23 u32 overallFrameIdentifier, 27 u8 playerCarIndex, 28 u8 secondaryPlayerCarIndex`.

**Packet sizes (captured, all matched):** Motion (0) 1349, Session (1) 753, Lap Data (2) 1285, Event (3) 45, Participants (4) 1284, Car Setups (5) 1133, Car Telemetry (6) 1352, Car Status (7) 1239, Final Classification (8), Lobby Info (9), Car Damage (10) 1041, Session History (11) 1460, Tyre Sets (12) 231, Motion Ex (13) 273, Time Trial (14), Lap Positions (15) 1131. The receiver currently drops IDs outside `{0,1,2,6,7,10,13}`; 10A must let IDs 3, 11, 12 and 15 through for parsing and capture.

**Session packet (ID 1), absolute byte offsets.** Verified against the capture means the value was read from a real packet and was sensible.

| Offset | Field | Capture value / note |
|---|---|---|
| 29 | weather u8 | 1 |
| 30 | track temperature i8 (C) | 31 |
| 31 | air temperature i8 (C) | 22 |
| 32 | **totalLaps u8** | 5 (verified) |
| 33 | trackLength u16 (m) | 4323 (verified) |
| 35 | sessionType u8 | 15 = race (verified) |
| 36 | **trackId i8** | 17 (verified) |
| 37 | formula u8 | 0 |
| 38 | sessionTimeLeft u16 (s) | 7197 |
| 40 | sessionDuration u16 (s) | 7200 |
| 42 | pitSpeedLimit u8 (km/h) | 80 |
| 43 to 47 | gamePaused, isSpectating, spectatorCarIndex, sliProNativeSupport, numMarshalZones | |
| 48 | marshalZones[21], 5 bytes each (f32 lap fraction + i8 flag) | ends at 153 |
| 153 | safetyCarStatus u8 | 0 |
| 154 | networkGame u8 | 0 (used by the single-player guard, already in the repo) |
| 155 | numWeatherForecastSamples u8 | 3 |
| 156 | weatherForecastSamples[64], 8 bytes each | ends at 668 |
| 668 to 684 | forecastAccuracy, aiDifficulty, season / weekend / session link IDs (u32 each), pitStopWindowIdealLap, pitStopWindowLatestLap, pitStopRejoinPosition | |
| 685 to 693 | steeringAssist, brakingAssist, gearboxAssist, pitAssist, pitReleaseAssist, ERSAssist, DRSAssist, dynamicRacingLine, dynamicRacingLineType | raw bytes in the capture: 0 0 1 0 0 0 0 1 1; log raw, do not interpret until the spec enum is confirmed |
| 694 | gameMode u8 | 4 |
| 695 | ruleSet u8 | 1 |
| 696 | timeOfDay u32 (minutes since midnight) | 900 |
| 700 | **sessionLength u8** | 3 (verified; do not map to a name or distance) |
| 701 to 732 | speed and temperature units, numSafetyCarPeriods, numVirtualSafetyCarPeriods, numRedFlagPeriods, equalCarPerformance, recoveryMode, flashbackLimit, surfaceType, lowFuelMode, raceStarts, tyreTemperature, pitLaneTyreSim, carDamage, carDamageRate, collisions, collisionsOffForFirstLapOnly, mpUnsafePitRelease, mpOffForGriefing, cornerCuttingStringency, parcFermeRules, pitStopExperience, safetyCar, safetyCarExperience, formationLap, formationLapExperience, redFlags, affectsLicenceLevelSolo, affectsLicenceLevelMP, and the tyre-sim settings | log the raw bytes 701 to 744 as one block; the published list for this region has a duplicated index and cannot be trusted field by field |
| 745 | sector2LapDistanceStart f32 (m) | 1203.96 (verified, plausible) |
| 749 | sector3LapDistanceStart f32 (m) | 2934.93 (verified, plausible) |

Note: the published list puts the two sector floats at 746 and 750, which would run past the 753-byte packet. The capture shows they are at **745 and 749**. Therefore read fields up to 700 at the offsets above, read the last two floats at 745 and 749, and treat the region 701 to 744 as raw bytes. Plausibility checks (size, ranges) stay on.

**Car Status (ID 7).** 55 bytes per car, base = `29 + 55*i`. Relative: `+2 u8 fuelMix` (0 lean, 1 standard, 2 rich, 3 max), `+5 f32 fuelInTank` (kg), `+9 f32 fuelCapacity` (kg), `+13 f32 fuelRemainingLaps`, `+17 u16 maxRPM`, `+19 u16 idleRPM`, `+21 u8 maxGears`, `+25 u8 actualTyreCompound`, `+26 u8 visualTyreCompound`, `+27 u8 tyresAgeLaps`, `+29 f32 enginePowerICE` (**watts**), `+33 f32 enginePowerMGUK` (**watts**), `+37 f32 ersStoreEnergy` (J), `+41 u8 ersDeployMode` (0 none, 1 medium, 2 hotlap, 3 overtake), `+42 f32 ersHarvestedMGUK`, `+46 f32 ersHarvestedMGUH`, `+50 f32 ersDeployedThisLap`. Capture (player index 19): fuel 11.04 kg of 110, ICE 472,001.75 W, MGU-K 0, fuel mix 1, ERS mode 1, compound 16 / 16.

**Car Telemetry (ID 6).** 60 bytes per car, base = `29 + 60*i`: `+0 u16 speed (km/h)`, `+2 f32 throttle`, `+6 f32 steer`, `+10 f32 brake`, `+14 u8 clutch (0 to 100)`, `+15 i8 gear (1 to 8, 0 neutral, -1 reverse)`, `+16 u16 engineRPM`, `+18 DRS`, `+19 revLightsPercent`, `+22 brake temps`, `+30 tyre surface temps`, `+34 tyre inner temps`, `+38 engine temp`, `+40 tyre pressures`. Capture: gear 1, rpm 9448, clutch 0.

**Car Damage (ID 10).** 46 bytes per car, base = `29 + 46*i`: per-wheel wear, damage and body damage first, then `+36 gearboxDamage`, `+37 engineDamage`, `+38 engineMGUHWear`, `+39 engineESWear`, `+40 engineCEWear`, `+41 engineICEWear`, `+42 engineMGUKWear`, `+43 engineTCWear` (all u8 %), `+44 engineBlown u8`, `+45 engineSeized u8`. All zero in the capture (new car).

**Tyre Sets (ID 12).** 231 bytes: `+29 u8 carIdx`, 20 records of 10 bytes from byte 30 (`+0 actualCompound, +1 visualCompound, +2 wear %, +3 available, +4 recommendedSession, +5 lifeSpan laps remaining, +6 usableLife, +7 i16 lapDeltaTime ms, +9 fitted`), then `+230 u8 fittedIdx`. 13 dry sets then 7 wet. Capture: fittedIdx 8, set 8 has fitted = 1, compound 16 / 16, wear 0. Sent at 20 Hz cycling through cars, so only the record for the player car index is used.

**Lap Data (ID 2).** 57 bytes per car from byte 29 (field list in 1.6).

**Event (ID 3).** 45 bytes, 4-character code at byte 29. Codes: SSTA session started, SEND session ended, FTLP fastest lap, RTMT retirement, DRSE DRS enabled, DRSD DRS disabled, TMPT teammate in pits, CHQF chequered flag, RCWN race winner, PENA penalty, SPTP speed trap, STLG start lights, LGOT lights out, DTSV drive-through served, SGSV stop-go served, FLBK flashback, BUTN button status, RDFL red flag, OVTK overtake, SCAR safety car, COLL collision. Each code has its own payload layout: decode the matching one, never a generic payload.

**Compound codes.** Actual compound (F1 modern): 16 C5, 17 C4, 18 C3, 19 C2, 20 C1, 21 C0, 22 C6, 7 intermediate, 8 wet. Visual compound (F1 modern): 16 soft, 17 medium, 18 hard, 7 intermediate, 8 wet. F2 actual: 11 super soft, 12 soft, 13 medium, 14 hard, 15 wet; F2 visual: 19 super soft, 20 soft, 21 medium, 22 hard, 15 wet. Classic F1 actual: 9 dry, 10 wet. Never decode actual with the visual table. The compound names in the tyre tables are editable in Settings (10G) and shown as "from spec".

**Session length enum (raw, do not use for logic):** 0 none, 2 very short, 3 short, 4 medium, 5 medium long, 6 long, 7 full. Use `totalLaps`.

**Track IDs (F1 25, from the spec):** 0 Melbourne, 2 Shanghai, 3 Sakhir, 4 Catalunya, 5 Monaco, 6 Montreal, 7 Silverstone, 9 Hungaroring, 10 Spa, 11 Monza, 12 Singapore, 13 Suzuka, 14 Abu Dhabi, 15 Texas (COTA), 16 Brazil, **17 Austria (Red Bull Ring)**, 19 Mexico, 20 Baku, 26 Zandvoort, 27 Imola, 29 Jeddah, 30 Miami, 31 Las Vegas, 32 Losail, 39 Silverstone reverse, 40 Austria reverse, 41 Zandvoort reverse. IDs not in this list are kept as "Track N (unnamed)", never assumed sequential.

**Test fixture values for unit tests (from the real capture):** format 2025, packet ID 1, size 753, player car index 19, weather 1, track temp 31, air temp 22, totalLaps 5, trackLength 4323, sessionType 15, trackId 17, sessionTimeLeft 7197, sessionDuration 7200, pitSpeedLimit 80, numForecastSamples 3, gameMode 4, ruleSet 1, timeOfDay 900, sessionLength 3, sector2 1203.96, sector3 2934.93; Car Status fuel 11.0395 kg, ICE 472,001.75 W, fuel mix 1, ERS mode 1, compound 16 / 16; Car Telemetry speed 80 km/h, gear 1, rpm 9448, clutch 0; Tyre Sets fittedIdx 8. Build the fixtures by constructing packets with these values at the offsets above.

## Appendix B. Forza Motorsport (2023) Data Out

Two formats exist: Sled and Dash (Dash contains everything in Sled plus more), UDP one-way at 60 packets per second. Dash includes `CurrentLap`, `CurrentRaceTime`, `LapNumber` (u16), `RacePosition`, `Accel`, `Brake`, `Clutch`, `HandBrake`, `Gear` (u8 each), `Power` (f32 watts) and `Torque` (f32 N m); speed is m/s. **There is no total-laps or race-length field.** Do not confuse `LapNumber` with the race length. Clutch scaling is not documented: observe its range before mapping it to a percentage. Default gamepad layout in Manual with Clutch: Shift Up B, Shift Down X, Clutch LB (digital).

## Appendix C. Tyre wear and fuel, what is and is not known

No official per-track, per-compound wear table or universal grip cliff exists. Community telemetry medians (F1Laps) are directional only. Wear percent is not grip: loss of performance is found from the driver's own fuel-corrected lap times and the understeer share (10B, 10E). No mid-race refuelling in F1 races (medium confidence, handled by the existing refuel detection if it ever occurs).

## Appendix D. Android storage

Use `ACTION_OPEN_DOCUMENT_TREE`, let the user pick the `Downloads/StintPilot` folder (never the Downloads root, which Android 11 and later refuse), call `takePersistableUriPermission` with read and write flags, store the URI, and use `ContentResolver` and `DocumentFile` (or `DocumentsContract`) to list, read, create, update and rename files. Check at every app start that the persisted permission is still held, and fall back through the chain in 10H if not. All file work runs off the input thread. Write each file to a temporary name and rename it when complete.

## Appendix E. Where things live in the repo (for the coder)

- Input loop: `input/DriftInputLoop.kt` (reads `PhysicalPad.buttonMask` into `mergedState.buttons`, then pedal engine, then `InputChannel.submitAndPump`). Button bits: `GamepadButtons` in `input/GamepadState.kt` (MENU, VIEW, A, B, X, Y, D-pad, LB, RB, L3, R3, XBOX). Physical key mapping: `PhysicalPad.onKeyEvent`.
- Settings and presets: `settings/DriftSettings.kt` (`DriftTuning`, presets, `SharedPreferences`), `settings/ProfilePrefs.kt` (`GameProfileStore` persistence, `saveAsync()`), `assist/AssistTuning.kt` (contains the existing `pushBrakePeak`, `tireSaveBrakePeak`, `tireSaveThrottlePeak`, `tireSaveThrottleRamp`, `fuelSave*` fields that become the base mode level).
- Profiles and detection: `strategy/GameProfile.kt` (`GameProfiles.forKind`), `telemetry/ForzaPacket.kt` (`GameKind`: 1 Horizon, 2 Motorsport, 3 F1, 4 DiRT; F1 parsing is size-gated and plausibility-checked). The engine already resolves the profile from the detected game.
- Strategy: `strategy/StrategyMode.kt` (enum with fixed multipliers to be replaced by the level tables), `StintTracker`, `StintForecast`, `ModeMultiplierLearner`, `StintHub` (immutable snapshots), `HudModel`, `ProfileBackup` (schema 1).
- Logging: `util/StintLogSink.kt` (`MediaStore` Downloads/StintPilot, fallback app folder), `strategy/StintSessionLog.kt` (preallocated rings, `log_version=3`, hex capture of the first 3 packets per F1 ID), `telemetry/TelemetryReceiver.kt` (drain, ID filtering, hex capture hook).
- UI: `ui/StintControls.kt` (existing dialogs, `SettingsAndProfilesDialog`, `GameProfileDialog`, voice builder), `ui/RaceHud.kt`, `ui/DriftActivity.kt`, `ui/HomeScreen.kt`. Stream audio: `stream/PeerManager.kt` (already has a speaker mute used by the media diet).
- Tools: `tools/analyze_log.py`. Test resources: `app/src/test/resources/replay_2026121*_excerpt.csv`.
- Baseline numbers from the test logs (log v3, one row per accepted packet, about 45 rows per second, about 510 bytes per row, packet receive rate median 312 per second, F1 laps about 70 to 71 s, fuel about 1.26 to 1.31 percent per lap, soft wear 5 percent per lap) are in Part 1.

---
## Implementation Status
All Section 10 (10A–10H) and Section 11 (11A–11H) items have been implemented, unit-tested, and documented. See `PROGRESS.md` for the per-part checklist.
