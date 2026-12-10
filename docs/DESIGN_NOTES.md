# Design notes: where the build differs from the brief, and why

1. **Online flag.** Forza's Data Out packet has no online/offline field (only `IsRaceOn`), so telemetry alone
   cannot prove a session is offline. `SessionGuard` therefore needs your explicit "single-player" confirmation
   (off every launch) AND the game not reporting online (EA F1 does, parsed in Section 2). The state is logged.
2. **Quadratic tire model instead of a straight line.** Games wear tires faster late in a stint; a linear
   extrapolation is too optimistic about the cliff lap (covered by a unit test).
3. **Worst tire, not average.** The most worn tire sets the cliff.
4. **Clean-lap filtering.** Pit laps, partial first laps and restarts are excluded from rates.
5. **Forecasts re-anchor to the live wear reading** every call.
6. **Log folder.** The existing logger already writes to `Downloads/StintPilot/` through MediaStore; it only runs
   while recording is on. Section 2 makes it always-on per session.
7. **Threading.** The tracker currently updates on the input thread and has no UI reader yet. Section 2 adds an
   immutable snapshot hand-off so the UI never reads half-updated state.
