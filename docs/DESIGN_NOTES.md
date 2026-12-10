# Design notes: where the build differs from the brief, and why

1. **Online flag.** Forza's Data Out packet has no online/offline field (only `IsRaceOn`), so telemetry alone
   cannot prove a session is offline. `SessionGuard` therefore needs your explicit "single-player" confirmation
   (off every launch) AND the game not reporting online (EA F1 does, parsed in Section 2). The state is logged.
2. **Quadratic tire model instead of a straight line.** Games wear tires faster late in a stint; a linear
   extrapolation is too optimistic about the cliff lap (covered by a unit test).
3. **Worst tire, not average.** The most worn tire sets the cliff.
4. **Clean-lap filtering.** Pit laps, partial first laps and restarts are excluded from rates.
5. **Forecasts re-anchor to the live wear reading** every call.
6. **Log folder.** Section 2 added an always-on session log in `Downloads/StintPilot/` (two files per session:
   packets CSV and events log). The older drift CSV recorder still exists and only runs while its toggle is on.
7. **Threading.** The input thread owns the tracker. The UI reads only the immutable `StintForecast` from
   `StintHub` (published at 10 Hz). The log writer runs on its own thread behind a bounded queue and never blocks
   the input loop: packets are dropped and counted if it falls behind, events wait up to 20 ms.
8. **Single-player flag is never persisted**: it is false after every launch by design.
   immutable snapshot hand-off so the UI never reads half-updated state.
