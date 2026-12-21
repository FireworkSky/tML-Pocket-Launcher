---
name: tml-pocket-code-quality
description: Review and improve tML Pocket Launcher changes with a release-oriented quality gate. Use this whenever a task changes Android Kotlin runtime settings, performance profiles, Rust native scheduling or ADPF code, launcher settings UI, or asks for a code review, refactor, commit readiness check, or quality guarantee in this repository.
---

# tML Pocket Launcher code quality

Use this workflow for changes that cross the Android launcher, Kotlin runtime, Rust native layer, and settings UI. The goal is to catch mismatched configuration paths before a build reaches a device.

## Review the change set

1. Read the current diff and the parent implementation before editing.
2. Keep unrelated worktree changes intact. Do not copy a whole source archive over the repository.
3. Identify the data path from the settings action to persisted preferences, Kotlin effective values, native environment variables, and Rust consumers.
4. Report findings with severity, file and line, a reproducible input, the observed result, and the smallest safe fix.

## Performance profile invariants

When a change touches performance profiles, check all of these paths together.

- CPU scheduling, ADPF, thermal policy, and managed GC are independent dimensions in custom mode.
- Each dimension has one effective-value resolver with a safe fallback for missing or invalid values.
- A custom CPU choice reaches Rust through a CPU-specific environment variable. ADPF selection must not overwrite it.
- A custom GC choice drives every GC-dependent value, including high-memory thresholds, Gen0 floors, and diagnostic logging.
- Explicit `adpfEnabled=false` wins over a custom ADPF selection. The UI must expose a clear way to re-enable it.
- Base profiles preserve their existing behavior. `high`, `max`, and `ultra` must be checked separately.
- Legacy variables remain a fallback for older launch paths, while new variables have explicit precedence.
- Warnings in the settings UI describe the behavior that the runtime actually applies.

Avoid using the raw `performanceProfile` value in a function that needs an individual effective dimension. Pass a value named for the dimension, such as `cpuProfile` or `gcProfile`.

## Required tests

Add or update tests with the feature. Pure resolver logic belongs in JVM unit tests. Native mapping and fallback logic belongs in Rust tests.

At minimum, cover these cases.

- Custom CPU `high` with ADPF `balanced` still requests performance CPU scheduling.
- Custom ADPF `off` disables ADPF.
- `adpfEnabled=false` overrides a stored custom ADPF profile.
- Invalid custom values normalize to a safe profile.
- Custom thermal and GC values are independent of CPU and ADPF.
- Base profiles keep their expected environment values.
- A new game thread clears stale steady-FPS state.

## Verification gate

Run the checks that the local environment supports.

```powershell
git diff --check
git status --short
Push-Location android
try {
    .\gradlew.bat :app:testDebugUnitTest --no-daemon
} finally {
    Pop-Location
}
Push-Location android/native/perf-rs
try {
    cargo fmt --all -- --check
    cargo test --workspace
} finally {
    Pop-Location
}
```

For an Android build, prefer the project's configured Android target. A Windows host build can fail on Android-only layout assertions even when the touched Rust code is valid. A Gradle loopback or JDK failure is an environment blocker and must be reported as such. Never describe a blocked build as passing.

Review the changed Kotlin and Rust files for formatting separately when the repository-wide formatter reports unrelated legacy differences. Do not reformat unrelated files only to make the gate green.

## Completion report

Use this structure in the final review.

```text
Summary
- Overall quality and release recommendation.

Findings
- Severity. File:line. Reproduction, impact, and fix.

Verification
- Commands that passed.
- Commands blocked by the environment and the exact reason.

Remaining risk
- Untested device, renderer, thermal, or memory scenarios.
```

A quality gate improves confidence and makes failures visible. It cannot guarantee behavior on every Android device, so device-specific thermal, scheduler, renderer, and memory behavior should remain explicit in the remaining-risk section.

Do not push or send changes externally unless the user explicitly asks for that action.
