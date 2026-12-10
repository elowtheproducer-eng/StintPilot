# Project brief (read this first when continuing in a new chat)

Everything needed to continue is in this repo zip. Keep this file, README.md, PROGRESS.md and docs/*.md current
after EVERY section, and ship the updated zip after every section.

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
- Strictly single-player, never online. Online/offline state goes in the logs (see docs/DESIGN_NOTES.md item 1).
- Log everything to Downloads/StintPilot/.
- Build in sections. After each: updated repo ZIP, updated .md files, a build that works. Track done/remaining in chat
  and in PROGRESS.md.
- Do not just obey: if something can be engineered better, do it and explain what changed and why.
- Builds happen on GitHub Actions; the owner brings failures back to be fixed. The assistant has no Android SDK, so
  Android/Compose code is only verified by CI. Pure Kotlin is verified locally with kotlinc + a JUnit stand-in.

## Game facts used so far
Forza Data Out: sled block identical across titles; dash block shifted +12 bytes in Horizon; Forza Motorsport 2023 is
331 bytes and adds tire wear (4 floats at 311) and track ordinal at 327. Forza sends no online flag. EA F1 session
packet does (networkGame), not parsed yet.

## Stint reset and voice bank (owner instruction)
- Prominent manual Reset for tire falloff and fuel calculators: clears stint baselines and restarts from the current live frame.
- Voice Builder: generates every spoken word/phrase/sentence the app uses (e.g. "tire falloff window" when telemetry shows it).
  TTS provider (Speechify etc.) and API key are chosen/entered in the UI at runtime; never needs a rebuild.
- Build Voice Bank and Rebuild Voice Bank buttons; audio saved locally.
- Bank lives in a user-selected folder, independent of app version/package storage (a v1 bank works in v9).
  On select/load, scan against this version's manifest and offer to generate only missing lines.
- No drift recorder: this app is not for drifting.
- Ship only new and changed files, in a zip that pastes over the repo.
- Label every zip by section: StintPilot-section<N>.zip (the stint reset and voice bank delivery is section 3).
