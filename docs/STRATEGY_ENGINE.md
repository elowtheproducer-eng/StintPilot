# Strategy & Pedal Engine (Sections 1, 3, 4, 7, 8, 9)

Packages `com.stintpilot.strategy` (pure Kotlin, unit tested, no Android imports) and `com.stintpilot.assist` (`PedalEngine`).

## Inputs
`ForzaTelemetry` (one per UDP packet): `game`, `raceOn`, `lapNumber`, `distance`, `curLapS`, `fuel` (0..1),
`wearFL..RR`, `ratioFL..RR`, `wheelSpeedFL..RR`, `combinedFL..RR`, `slipFL..RR`, `vx`, `vz`, `angVelY`, `accX`, `steer`.
Wear of the strategy engine is the **worst** of the four tires.

## Lap bookkeeping
- A lap is clean for fuel if we saw its start (lap clock < 2 s on first sight, or the previous lap ended
  under our watch), no refuel happened, and it covered at least 60 % of the known lap length.
- Fuel rising by more than 3 % between packets = refuel. Wear dropping by more than 15 % = fresh tires, which
  starts a new tire baseline.
- Lap counter going backwards or the odometer jumping back = restart, everything resets.
- `LapSummary` also records `wearDeltaPct` (wear gained during the lap) for mode multiplier learning.

## Fuel
Burn per lap = recency-weighted average of clean laps (weight 0.45 on the newest). Before the first clean lap a live
estimate from the current lap is used and confidence is low. Fuel-out lap = current lap + floor(progress + laps left),
keeping a per-game reserve.

## Tires
After k laps since the baseline, wear = a*k + b*k^2. `a, b` come from a least-squares fit; with fewer than three laps
`b` comes from the game profile prior and is blended towards the fit as laps accumulate. The remaining laps to
the cliff are solved from the live wear reading using the local slope, so a harder-than-average lap shows up
immediately. Cliff and dead-tire wear are per game.

## Pedal Engine (Section 3)
`assist/PedalEngine.kt` runs on the `drift-input` thread, zero allocation per tick (using pre-allocated `PedalShaping` constants) and executes immediately before `submitAndPump`, gated by `SessionGuard.assistsAllowed`
and `AssistTuning.pedalAssistEnabled`:
- **Brake-lock prevention:** monitors `ratioFL..RR` (negative = lock) and `wheelSpeedFL..RR` vs `speed` above 5 m/s;
  modulates `brakeOut` smoothly rather than cutting to zero.
- **Trail-brake aware:** tightens lock threshold (`-0.11` vs `-0.16`) and watches front combined slip when steering or
  pulling lateral G.
- **Throttle traction:** monitors rear `ratioRL/RR` and `combinedRL/RR` to cap wheelspin smoothly.
- **Spin detection:** tracks `beta = atan2(vx, vz)`, filtered `betaDot`, and `angVelY`; caps throttle progressively while
  the slide is growing (`beta * betaDot > 0`) and releases smoothly once the catch takes hold.
- **Understeer detection:** compares front vs rear slip angles and `combinedFL/FR` under steering; trims excess throttle
  or trail-brake pressure to restore front bite.

## Modes, Profile Overrides & Learned Multipliers (Section 4)
- `StrategyMode` defines forecast starting multipliers plus `PedalShaping` (`brakePeakMult`, `throttleRampPerSec`,
  `throttlePeakMult`):
  - `PUSH`: `1.00x` brake, instant throttle, `1.00x` throttle peak.
  - `TIRE_SAVE`: `0.92x` brake peak, `3.5/s` upward throttle ramp, `0.96x` throttle peak.
  - `FUEL_SAVE`: `0.95x` brake peak, `2.8/s` upward throttle ramp, `0.88x` throttle peak.
  - Lifting off throttle is always instant.
- `GameProfileStore` (persisted via `settings/ProfilePrefs.kt`) stores per-game overrides (`tireCliffWear`, `tireDeadWear`,
  `tireCurvePrior`, `fuelReserve`) editable in the `Profiles` dialog.
- `ModeMultiplierLearner` learns per-game `TIRE_SAVE` / `FUEL_SAVE` burn & wear multipliers relative to the `PUSH`
  baseline via EWMA once at least 2 clean laps are recorded in that mode.

## Starting values to verify
| Game | Wear scale | Cliff | Dead | Curve prior | Fuel |
|------|-----------|-------|------|-------------|------|
| Forza Motorsport | 0..1 | 0.65 | 0.90 | 0.04 | yes |
| Forza Horizon | none | - | - | - | off |
| F1 | percent | 0.70 | 0.85 | 0.07 | yes (F1 25 size-gated) |

## Race HUD model (Section 5)
`strategy/HudModel.kt` turns one `StintForecast` into a `HudReadout`. Thresholds (also used by the voice callouts):

| Signal | WATCH (amber) | CRITICAL (red) |
|--------|---------------|----------------|
| Fuel laps left | <= 4.0 | <= 2.0 (`fuel_low`) |
| Laps to tire cliff | <= 3.0 | <= 1.0 (`tire_falloff_window`) |
| Pit-by lap | 1 lap away | reached (`box_this_lap`) |

Headline priority: box this lap, fuel low, tires at the cliff, watch fuel, watch tires, pit window next lap, stint ok.
Unknown or unsupported values show a dash and stay neutral grey, never red.

## Log-driven tuning (`tools/analyze_log.py`)
Run `python tools/analyze_log.py stintpilot_packets_<stamp>.csv [stintpilot_events_<stamp>.log]` to inspect per-lap fuel burn, worst-tire wear, brake-lock / rear-spin rates, and suggested `GameProfile` overrides.

## Section 7: Data Age, Predictive Brake Ceiling & Grip Envelope
- **Data-age stand-down (`assist/LatencyEstimator.kt`):**
  - Keeps a 750-slot ring of sent `(monoNs, outLt, outRt)` (~3 s at 250 Hz) for `sentBrakeAt()` and correlates 20 ms-bin sent vs echoed pedal history across `0..8000 ms` incrementally (`<= 40` candidate lags per `updateDataAge` tick, `100 ms` sweep rate limit, updating only when pedals moved and preserving higher lag on ambiguous repeating patterns).
  - Tracks `arrivalMs - gameMs` against its session minimum (`queueGrowthMs`), resetting on packet gaps (>1 s), `raceOn == 0`, or stalled `gameTimeMs` (>250 ms), and absorbing simulation-clock pacing (<125 ms/s) and re-anchoring after 2 s of steady live arrivals following a race-start hitch while keeping >=80 ms queue growth visible; ignores <40 ms bounce taps and resyncs after unechoed edges.
  - `dataAgeOk` turns `false` when `latencyMs > 150` or `queueGrowthMs > 150`, and recovers only after staying `< 100 ms` for 2 s.
  - When `dataAgeOk` is `false` and `max(latencyMs, queueGrowthMs) > 400` (or unknown), `PedalEngine` passes pedals through unchanged (and `HudModel` displays `max(latencyMs, queueGrowthMs)` in `TELEMETRY LATE x.x s`). In degraded `150..400 ms` mode, `BrakeCeiling` still applies and spin catch stays active with a `0.60` throttle floor.
- **Predictive brake ceiling (`assist/BrakeCeiling.kt`):**
  - 16 speed bins (`0..100 m/s`), per `(gameKind, CarCategory)`, starting at `1.0` (bounds `0.35..1.0`).
  - Requires **3 consecutive fresh packets** of lock (`minWheelSpd < 0.7 * speed` or `minRatio < lockThresh`, `speed > 10 m/s`) before clamping or learning (using speed and time recorded on the **first** lock packet, gated on known `latencyMs >= 0`) down to `brakeAtLockStart - 0.04` (read from `LatencyEstimator` at `lockStartNs - latencyMs`); saves run via `BrakeCeilingSaveGate` even with logging off.
  - Learns up by `+0.01` after `2.0 s` of clean braking above `0.9 * cap`. `FORMULA` and `PROTOTYPE` curves stay monotone non-decreasing with speed.
  - `brakeAssistScale`: `0` = off, `1.0` = at learned cap, `1.5` = `0.04` below cap. Pure Kotlin (`GameProfileStore` handles JSON persistence, `ProfilePrefs.saveAsync()` writes off-thread).
- **Lateral grip envelope (`assist/GripEnvelope.kt`):**
  - 16 speed bins (`0..100 m/s`), per-bin `learned` flag, EMA (`tau = 0.20 s`), dwell `>= 0.3 s` above `8.0 m/s^2` floor on fresh data with `!spinDetected` and `speed >= 3 m/s`, `0.2%/s` decay on learned bins only.
  - `PedalEngine` gates `latDemand` on `isLearned(speed)` (unlearned bins return `0f` instead of dividing by the `8.0` floor), engaging combined-slip caps only above `1.08`.
- **F1 25 strategy & pit signals:**
  - `GameProfile.F1` sets `hasPitSignals = true`: `StintTracker` triggers new-tire resets on `pitStops` increase or `tyreAgeLaps == 0`, and refuel on fuel rise while `pitStatus != 0` when live F1 25 pit/lap-packet signals are present, falling back to fuel/wear jump detection on older F1 formats.

## Section 8: Static Assist Limits, Per-Game Isolation & F1 25 Baseline
`BrakeCeiling` and `GripEnvelope` learning are removed in Section 8A (strategy learning in `ModeMultiplierLearner` remains). Assists now use static, per-game and per-`CarCategory` limits in `assist/AssistLimits.kt` (`AssistLimitTable`), with every trim tagged by `TrimCause`.

### F1 25 Settled Baseline (2026-12-11 session log, v2)
- Session: 415 s, 53,351 rows; `data_age_ok = 1` in 38% (`latency_ms` median 1140, p90 4980); unassisted from t = 145 s.
- Rear slip: p99 = 0.194 -> F1 wheelspin threshold `0.20` (confirmed over `60 ms` game time).
- Brake lock: wheel-speed lock `< 0.70 * speed` confirmed over `60 ms` game time (`t.timestampMs`).
- Spin catch: `beta > 0.15 rad`, `|angVelY| > 0.5 rad/s` (active in degraded `150..400 ms` band with `0.60` throttle floor).
- Lateral acceleration p99.5 by speed band (10–30 m/s: `25`, 30–50 m/s: `38`, 50–70 m/s: `37–42 m/s^2`); defaults `27 / 41 / 45 m/s^2`, lateral limiter off by default.
- Rewinds recorded (same `sessionUID`): #1 (2.9 s silence, `sessionTime` 100.584 -> 85.983, frame 6474 -> 5591, lap 2 -> 2, dist 5728.7 -> 4778.7), #2 (2.6 s silence, 88.725 -> 85.983, frame 5755 -> 5586, lap 2 -> 2, dist 4867.7 -> 4778.7), #3 (6.6 s silence, 297.086 -> 291.150, frame 18453 -> 18093, lap 5 -> 4, lap_time 3.149 -> 66.225, dist 17555.3 -> 17099.5). Normal UDP reorder max `-17 ms`.
- `input_health` baseline: `ticks` median 218/s (p5 = 201); `max_gap_ms` median 18 (91% < 30, p99 = 42, max = 60).

### Per-Game Isolation (8B)
- `AssistLimitTable` is keyed strictly by `(GameKind, CarCategory)`. `GameKind.UNKNOWN` passes pedals through unchanged.
- F1 never falls back to Forza or DiRT defaults; missing F1 wheel data passes through. Switching `latest.game` resets `PedalEngine`, `LatencyEstimator`, `AssistController`, `StickShaper`, and trim counters.

## Section 9: Surgical F1 Modulation & Load-Aware Mode Shaping
- **F1 proportional lock & spin catch:** `tickF1` scales brake relief (`0.25..1.0`) by `(lockWheelSpeedRatio - wheelRatio) / lockWheelSpeedRatio` (full relief below 20% wheel ratio or 2 m/s) and scales spin-catch throttle cuts (`0.25..1.0`) by `beta` excess and `betaDot`, with `8.0/s` brake release and `6.0/s` (`14.0/s` straight-line) throttle release.
- **F1 trail-brake & understeer:** Uses F1 `slipFL..RR`, `accX`, and `steer` to emit `BRAKE_UNDERSTEER` (5%–18% bleed) and `THR_UNDERSTEER` (5%–22% lift) on front washout.
- **Load-aware `TIRE_SAVE`:** Allows `1.00x` throttle on clean straights (`|accX| < 3.5`, `|steer| < 0.12`, no spin/understeer, rear slip `< 0.08`), keeping `0.96x` peak in corners, and blends `brakePeakMult` toward `1.00x` above `55 m/s` for `FORMULA`/`PROTOTYPE` downforce.

## Section 10: Tyre & Plan Model, 6 Modes with Levels, Fuel-Target Lift & Tunables
- **Tyre & Plan (`strategy/TyreAndPlanModel.kt`):**
  - `TyreSetModel`: compound priors (`F1Reference`), wet compound resets to unknown, damped calibration (<3 laps), fuel-corrected lap time & live cliff detection (2 consecutive slow laps after 3+ baseline laps).
  - `StintPlanner` & `RacePlan`: finish-line fuel margin (`fuelMarginFinishLaps`), required wear/lap, and one-tap `ModeSuggestion` on the HUD.
  - `TargetModeController`: auto-steps `ModeLevel` (`-2..+2`) with hysteresis and driver Freeze toggle (`targetModeFrozen`).
- **Modes & Levels (`StrategyMode` + `ModeLevel`):** 6 modes (`PUSH`, `TIRE_SAVE`, `FUEL_SAVE`, `BALANCED`, `CRUISE`, `TARGET`) with `−/+` levels (`BASE`, `PLUS_1`, `PLUS_2`, `MINUS_1`, `MINUS_2`) blended over `modes.level_blend_s`. Removed the hardcoded `0.88x` Fuel Save throttle cap.
- **Fuel-Target Lift & Coast (`assist/FuelSaveController.kt`):** Zero-alloc per-track braking map by `lapDistanceM`, speed-ranked lift zones, pace-budget allocator, defending/wet/SC/turning safety gates, and smooth lift ramp.
- **Tire Save Shaping (`assist/PedalEngine.kt`):** Exit shaping (`absSteer + rearSlip`), temp-aware scaling, entry brake-release smoothing, optional steering smoothing, and Push threshold scaling (`trimThresholdScale`).
- **Mode Multiplier Learner (`strategy/ModeMultiplierLearner.kt`):** Sliding window (`tyres.learner_window_laps`), `minPushSamples = 2`, keyed by `(gameId, mode, level)`, skips lap 1/partial/special/marker-excluded laps, returns `Float.NaN` when unmeasured.
- **Tunables (`strategy/TunablesRegistry.kt`, `TuningJsonCodec.kt`):** Single source of truth for all tunables with `DefaultSource`, `AppliesWhen`, `safeWhileDriving`, car scope, favourites (max 8), undo/revert, and `tuning.json` sync.

## Section 11: Upshift-Only Auto-Shifter, Forza Clutch Macro & Self-Audit
- **`assist/ShiftLearner.kt`:** Per-car gear ratios (`rpm/speed`), power curves per `(fuelMix, ersDeploying)`, crossover RPM, Forza auto-learned fallback RPM, and running median press-to-gear delay.
- **`assist/AutoShifter.kt`:** Upshift-only auto-shifter with throttle/speed/limiter/braking-zone/lockout/downshift-hold gates (manual press always wins), 5-phase Forza Manual-with-Clutch macro (`CLUTCH_LEAD`, `SHIFT_HOLD`, `WAIT_RELEASE`, `CLUTCH_RELEASE_RAMP`, `COOLDOWN`), manual downshift clutch intercept, calibration, stationary/pit test shift, Tire/Fuel Save RPM offsets, and **11G Self-Audit** (`shift_error = (P_after - P_before)/P_before`, pool N, dead band, bounded step/cooldown/range, oscillation damping, missed-shift suspend).
- **`input/BindTable.kt` & `ui/ControlsScreen.kt`:** Driver inputs + Xbox output bindings (`applyOutputMask`, `missingForAutoShift`, `findConflicts`, `forzaDefaults`), PhysicalPad Learn capture, and 100ms Test press.
