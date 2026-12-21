---
name: managed-game-patch-compatibility
description: Review managed tModLoader hosting, MonoMod patches, gameplay adapters, and version compatibility in tML Pocket Launcher. Use for C# patch, bootstrap, hook, game-thread, save integration, or tML version changes.
---

# Managed game and patch compatibility

Keep launcher-owned adapters compatible with the selected precompiled tModLoader release while preserving the boundary around external upstream sources.

## Scope

- `managed/MobileLauncher.Bootstrap/`
- `managed/MobileLauncher.Host/`
- `managed/MobileLauncher.Gameplay/`
- `managed/MobileLauncher.Stores/`, `managed/MobileLauncher.SaveCore/` and `managed/MobileLauncher.Saves/`
- `managed/Directory.Build.props`
- `external/tML-Pocket-Patches/`
- `scripts/checks/ControlLayers/`

## Workflow

1. Read [C# ownership](../project-source-placement/SKILL.md) and inspect both Git worktrees. For patch work read `external/tML-Pocket-Patches/AGENTS.md` and its assembly placement skill. Identify the target tModLoader versions, assembly MVID checks, managed reference source, and patch initialization order.
2. Confirm required adapters initialize once per game process and detach on unload or failure.
3. Check game-thread access, hook signatures, reflection names, input state, rendering callbacks, and CoreCLR startup together.
4. Preserve client fallback behavior for unsupported versions. Do not broaden compatibility by removing a version guard.
5. Keep external source layout and license text intact. Do not compile tModLoader or Terraria source into the launcher.
6. Check that optional patches retain their documented defaults and that patch state cannot leave a partially modified installation.

## Required checks

```powershell
.\scripts\checks\verify.ps1
```

Check non-solution sources with `python scripts/checks/check_managed_format.py`. Run the following command to reproduce the release build with shared launcher properties. The patch project also supplies its own fallback framework when built directly.

```powershell
$props = (Resolve-Path managed/Directory.Build.props).Path
dotnet build MobileLauncher.slnx -c Release "-p:DirectoryBuildPropsPath=$props"
```

Run focused regression projects under `scripts/checks` and the external patch tests when their inputs are available. Report missing precompiled game references separately from code failures.

## Completion report

Report supported tModLoader versions, hook and lifecycle checks, managed build and regression results, and behavior on unsupported versions.
