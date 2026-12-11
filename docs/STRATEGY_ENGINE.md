# Strategy & Pedal Engine (Sections 1, 3, 4, 7)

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
  - Tracks `arrivalMs - gameMs` against its session minimum (`queueGrowthMs`), resetting on packet gaps (>1 s), `raceOn == 0`, or stalled `gameTimeMs` (>250 ms), and absorbing slow clock drift (<0.5 ms/s) while keeping >=80 ms queue growth visible; ignores <40 ms bounce taps and resyncs after unechoed edges.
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
