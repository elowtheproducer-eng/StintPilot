# Strategy engine (Section 1)

Package `com.stintpilot.strategy`. Pure Kotlin, unit tested, no Android imports.

## Inputs
`ForzaTelemetry` (one per UDP packet): `game`, `raceOn`, `lapNumber`, `distance`, `curLapS`, `fuel` (0..1),
`wearFL..RR`. Wear of the engine is the **worst** of the four tires.

## Lap bookkeeping
- A lap is clean for fuel if we saw its start (lap clock < 2 s on first sight, or the previous lap ended
  under our watch), no refuel happened, and it covered at least 60 % of the known lap length.
- Fuel rising by more than 3 % between packets = refuel. Wear dropping by more than 15 % = fresh tires, which
  starts a new tire baseline.
- Lap counter going backwards or the odometer jumping back = restart, everything resets.

## Fuel
Burn per lap = recency-weighted average of clean laps (weight 0.45 on the newest). Before the first clean lap a live
estimate from the current lap is used and confidence is low. Fuel-out lap = current lap + floor(progress + laps left),
keeping a per-game reserve.

## Tires
After k laps since the baseline, wear = a*k + b*k^2. `a, b` come from a least-squares fit; with fewer than three laps
`b` comes from the game profile prior and is blended towards the fit as laps accumulate. The remaining laps to
the cliff are solved from the live wear reading using the local slope, so a harder-than-average lap shows up
immediately. Cliff and dead-tire wear are per game.

## Modes
`StrategyMode` multipliers scale burn and wear for what-ifs (Tire Save 0.82x wear, Fuel Save 0.88x burn).
They are estimates. Section 4 replaces them with values learned from your logs.

## Starting values to verify
| Game | Wear scale | Cliff | Dead | Curve prior | Fuel |
|------|-----------|-------|------|-------------|------|
| Forza Motorsport | 0..1 | 0.65 | 0.90 | 0.04 | yes |
| Forza Horizon | none | - | - | - | off |
| F1 | percent | 0.70 | 0.85 | 0.07 | yes (parsing in Section 2) |
