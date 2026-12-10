# Project brief (read this first when continuing in a new chat)

Everything needed to continue is in this repo zip.

## Mandatory Repo Rules

> **CRITICAL RULE:**
> DO write and update unit tests as needed for the features we are building.
> NEVER execute any build, compile, or test-runner commands in the terminal (e.g., `./gradlew`, `kotlinc`, `mvn`).
> Do not attempt to verify your code locally. Once you finish writing the code and test files, stop immediately. I will push to GitHub Actions to run the build and paste the CI logs back to you if anything fails.

- **LLM instructions:** See `INSTRUCTIONS.md` for all consolidated repo rules.
- **Documentation maintenance rule:** **All `.md` files in the repo (`INSTRUCTIONS.md`, `PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/*.md`) must always be updated and maintained after every section.**
- **Zip rule:** Ship **only new and edited files** in `StintPilot-section<N>.zip`.

## What the owner wants
A personal, single-player Android app that reuses the former DriftMode repo's Xbox Remote Play streaming,
low-latency input loop and UDP telemetry, repurposed from drifting into a driving assist + stint/race strategy engine.

- Tire falloff lap and fuel-out lap predictions from live usage rates and per-game profiles (games differ in tire
  curves and fuel reporting).
- Telemetry-driven assists beyond a crude throttle cut: prevent brake lock; prevent throttle-induced spin-outs;
  detect a spin that has started and is not stopping and adjust throttle; smarter braking/throttle than the games' own aids.
- The owner is fast and normally drives with assists off: assists must feel surgical, non-intrusive, tailored to
  pace, never like training wheels.
- Only meaningful toggles. Selectable modes/profiles (Tire Save, Fuel Save, other practical ones) that change braking
  and throttle behaviour, switchable mid-race from large easy-to-hit cards.
- Strictly single-player, never online. Online/offline state goes in the logs (see `docs/DESIGN_NOTES.md` item 1).
- Log everything to `Downloads/StintPilot/`.
- Build in sections. After each: updated repo ZIP, updated `.md` files, and unit tests. Track done/remaining in chat
  and in `PROGRESS.md`.
- Do not just obey: if something can be engineered better, do it and explain what changed and why.
- Builds and tests run on GitHub Actions (`.github/workflows/build.yml`); the owner brings CI failure logs back to be fixed.

## Game facts used so far
- Forza Data Out: sled block identical across titles; dash block shifted +12 bytes in Horizon (324 bytes, FH6 single fixed 324-byte format); Forza Motorsport 2023 is 331 bytes and adds tire wear (4 floats at 311) and track ordinal at 327. Forza sends no online flag.
- EA F1 (2019–2025 base & 2026 Season Pack): 29-byte header (`packetFormat` 2025 vs 2026), session packet carries `networkGame` (status/damage/lap/session parsing deferred).
- TTS APIs for Voice Bank: Speechify (`/v1/audio/speech`), ElevenLabs (`/v1/text-to-speech/{voice_id}`), OpenAI (`/v1/audio/speech`).

## Stint reset and voice bank (Section 3)
- Prominent manual Reset (`RESET STINT`) for tire falloff and fuel calculators: clears stint baselines and restarts from the current live frame.
- Voice Builder: generates every spoken word/phrase/sentence the app uses (e.g. `"Tire falloff window."` when telemetry shows it).
  TTS provider (Speechify, ElevenLabs, OpenAI) and API key are chosen/entered in the UI at runtime; never needs a rebuild.
- `Build Voice Bank (missing only)` and `Rebuild Voice Bank (all)` buttons; audio saved locally via SAF.
- Bank lives in a user-selected folder, independent of app version/package storage (a v1 bank works in v9).
  On select/load, scan against this version's manifest (`VoiceLines`) and offer to generate only missing lines.
- No drift recorder: this app is not for drifting.
- Label every zip by section: `StintPilot-section<N>.zip` (Sections 3, 4 and 5 are complete; Section 6 is next).

## Race HUD (Section 5)
- `RaceHud` (top-left forecast card, top-right single-player switch and Pedal assist toggle, bottom three large mode cards).
- Mode cards write `StintHub.mode`; the confirm switch writes `StintHub.singlePlayerConfirmed` (never persisted, asks for confirmation).
  When the game reports online the switch is locked off.
- All text and urgency colours come from `strategy/HudModel.kt`, which is pure Kotlin and unit tested (`HudModelTest`).
- Layout could only be written blind (no local builds): placement against the old drift overlay needs a device check.

## Input priority & zero-lag hardening
- Throttle, brake, steering, and `InputChannel.submitAndPump(...)` always run first on `drift-input` (`THREAD_PRIORITY_URGENT_AUDIO`) with zero allocations, zero locks, zero `SharedPreferences` I/O, and zero audio Binder IPC.
- Voice callouts (`VoicePlayer`) run on a background thread (`stint-voice-audio`) so they never stall `dispatchGenericMotionEvent` on the UI thread, and `CenterClickAudio` runs `AudioTrack` IPC on `stint-click-audio`.
