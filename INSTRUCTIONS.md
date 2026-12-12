# StintPilot LLM & Contributor Instructions

Read this file first before making any changes to the repository.

## 1. Build, Compile, and Test Execution Rule

> CRITICAL RULE:
> DO write and update unit tests as needed for the features we are building.
> NEVER execute any build, compile, or test-runner commands in the terminal (e.g., ./gradlew, kotlinc, mvn).
> Do not attempt to verify your code locally. Once you finish writing the code and test files, stop immediately. I will push to GitHub Actions to run the build and paste the CI logs back to you if anything fails.

## 2. Documentation Maintenance Rule

- **Always update and maintain ALL `.md` files in the repo after every section** (`INSTRUCTIONS.md`, `PROJECT_BRIEF.md`, `PROGRESS.md`, `README.md`, `docs/STRATEGY_ENGINE.md`, `docs/DESIGN_NOTES.md`, `docs/LOG_FORMAT.md`).
- Keep `PROGRESS.md` accurate with what is done vs. remaining.
- Do not modify historical files under `docs/legacy-driftmode/`.

## 3. Deliverable Zip Packaging Rule

- **Ship ONLY new and edited files** in the output zip—never the entire repository.
- Preserve relative paths so the zip pastes directly over the repo.
- Label every zip by section: `StintPilot-section<N>.zip`.

## 4. Architecture & Engineering Rules

- **Single-player only:** Assists that modify throttle, brake, or steering must remain strictly gated by `SessionGuard.assistsAllowed(...)` (requires explicit per-launch single-player confirmation AND game not reporting online).
- **Critical input path priority:** On `drift-input`, reading physical inputs, running `PedalEngine` + steering, and `InputChannel.submitAndPump(...)` must always execute first—before any audio triggers, strategy updates, UI snapshots, preferences I/O, or logging.
- **Real-time input loop (`DriftInputLoop`):** Strategy and assist classes (`com.stintpilot.strategy`, `com.stintpilot.assist`, including `LatencyEstimator`, `AssistLimits`, `ProfileBackup`, and `PedalShapingCache`) must be pure Kotlin, zero Android imports, deterministic, and zero-allocation per tick on the input thread. `StintSessionLog` uses a preallocated ring of slots (`logPacket`).
- **Surgical feel:** The owner is fast and normally drives with assists off; assists must feel surgical and non-intrusive, never like training wheels.
- **No drift recorder or steering assist:** This app is not for drifting; legacy DriftMode hold-wheel, counter-steer (`AssistController`/`StickShaper` removed from `DriftInputLoop` in Section 9), and drift-recorder paths are retired.
- **Voice Bank independence:** Voice bank audio lives in a user-selected SAF folder independent of app version/package storage.
- **Engineer proactively:** Do not just obey—if something can be engineered better, do it and explain what changed and why.
- **HUD reads snapshots only:** UI code reads `StintHub.forecast` (immutable) and writes only `StintHub.mode`, `singlePlayerConfirmed` and the reset / reload request flags. All display text, thresholds and urgency live in `strategy/HudModel.kt` so they stay unit tested and shared with the voice callouts.

- **Section 10 & 11 Pure-Kotlin & Zero-Alloc Rules:** `com.stintpilot.strategy.*` (including `TunablesRegistry`, `TuningJsonCodec`, `F1Reference`, `TyreAndPlanModel`, `MarkerStore`, `ProfileBackup`), `com.stintpilot.assist.*` (including `FuelSaveController`, `ShiftLearner`, `AutoShifter`), and `BindTable` must remain pure Kotlin with zero Android imports and zero per-tick heap allocations on `drift-input`. All tunables belong in `TunablesRegistry` and `tuning.json`; unmeasured mode multipliers must return `Float.NaN`.
