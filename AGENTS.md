# tML Pocket Launcher

Before adding, moving or changing code or tests, read [the source placement skill](skills/project-source-placement/SKILL.md). Identify the owning module and matching test directory before creating files. Follow [the quality checklist](skills/tml-pocket-code-quality/SKILL.md) for the affected layers.

- For C# changes, read [managed compatibility](skills/managed-game-patch-compatibility/SKILL.md). Check the owning assembly and its tests. For work in `external/tML-Pocket-Patches`, also read that checkout's `AGENTS.md` and patch placement skill. Inspect each Git status separately and run `scripts/checks/verify.ps1`.
- Keep Android UI events in the appropriate launcher action handler and background work in its request handler or owning feature. Preserve the lifecycle, scheduling and cancellation boundaries.
- Use English for source code, comments, diagnostics and default UI text. Keep Chinese in localization resources and language-specific fixture data, including for tests, scripts and native code. Preserve explicit language selections and the opt-in system setting. Never hide source text with Unicode escapes. Run `python scripts/checks/check_source_language.py` for both checkouts.
- For visible strings, apply [the multilingual checks](skills/multilingual-ui-assets/SKILL.md). For replacements or removals, apply [legacy cleanup](skills/legacy-code-cleanup/SKILL.md).
- Run `scripts/checks/check-layout.ps1` and the affected tests. Check new, staged and unstaged files. Report any checks that failed or could not run.
