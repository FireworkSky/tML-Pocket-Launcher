# tML Pocket Launcher v0.2.1.5 + 0.3.5 增量合并说明

本源码包基于官方 GitHub 仓库 [FireworkSky/tML-Pocket-Launcher](https://github.com/FireworkSky/tML-Pocket-Launcher) 的 **v0.2.1.5**（提交 `c5c0decf`）官方源码，完整保留 0.2.1.5 原有特性与修复（含视频壁纸、Radial 触控绘图、`tML-Pocket-Patches` `661336d` 修复等），并仅将 **0.3.5-ultra-perf-fix3** 中 0.2.1.5 缺失的内容按官方源码规范合入：

## 1. 极致性能模式与自定义性能配置（官方源码）
- `android/app/src/main/java/app/com/tmlpocket/feature/launcher/PerfCustomConfig.kt`：新增自定义性能维度解析与校验（CPU 调度、ADPF 帧目标、温控策略、GC 预算四维度独立配置）。
- `android/app/src/main/java/app/com/tmlpocket/feature/launcher/LauncherSettings.kt`：扩展性能模式支持 `ultra` 与 `custom` 及自定义偏好项。
- `android/app/src/main/java/app/com/tmlpocket/core/runtime/GameRuntime.kt`：接入 `ultra` / `custom` 性能解析、`TML_CPU_PROFILE` 独立调度环境变量、`TML_SHADER_WARMUP="0"`、Ultra GC 99% 高内存阈值与最高 32 MiB Gen0 下限、Vulkan MAILBOX 及 GPU 高频控制。
- `android/app/src/main/java/app/com/tmlpocket/core/platform/AndroidBridge.kt`：分离 `thermalProfile` 并新增 `ultra` 温控策略（仅保留系统硬件紧急保护）。
- `android/app/src/main/java/app/com/tmlpocket/feature/launcher/EngineEffectsConfig.kt` & `ui/EngineEffectsSettings.kt`：新增 `ultra` 极致特效预设（`MaxActiveDustBudget=250`、`LightingUpdateBudget=3`、`RenderTargetCadence=4` 等）。
- `android/app/src/main/java/app/com/tmlpocket/feature/launcher/ui/MainActivity.kt`、`RustSettingsPacker.kt`、`RustSettingsState.kt`：新增极致性能卡片与自定义性能展开面板交互。
- `android/app/src/test/java/app/com/tmlpocket/feature/launcher/PerfCustomConfigTest.kt`：新增自定义性能维度隔离与回退单元测试。
- `android/native/perf-rs/crates/perf-core/src/adpf.rs`：新增 `ultra` 模式 78% ADPF 帧耗时预算比例。
- `android/native/perf-rs/crates/perf-core/src/cpu_scheduling.rs`：支持 `TML_CPU_PROFILE` 独立读取、`ultra` 模式 `nice = -6` 提权及重启稳态重置。
- `android/app/build.gradle.kts`：版本号调整为 `0.2.1.5-ultra-perf`（`versionCode = 1040435`）。

## 2. 新增触控布局包
- `android/app/src/main/assets/control-layouts/compact-small-screen.zip`：小屏护手紧凑布局。
- `android/app/src/main/assets/control-layouts/low-end-boss-combat.zip`：极简流畅战斗布局。
（保留 0.2.1.5 原有 `calamity-mobile.zip`、`player-mobile.zip`、`svg-dual-stick.zip`）

## 3. .NET 10 运行时 GC / PGO 优化配置
- `managed/MobileLauncher.Host/runtimeconfig.template.json`：新增 `System.GC.Server=false`、`System.GC.Concurrent=true`、`System.GC.DynamicAdaptationMode=1`（DATAS 动态内存）、`System.Runtime.TieredCompilation=true`、`System.Runtime.TieredPGO=true`。

## 4. 补丁清单兼容与描述更新
- `plugins/BossEffects/package.py` 及 `Calamity.tmlpatch`、`Fargo.tmlpatch`、`Wrath.tmlpatch`：清空 `targetModVersions` 版本强绑定，兼容更多模组版本。
- `external/tML-Pocket-Patches/Game/manifest.json`：更新 `mobile-perf` 版本为 `0.3.5` 及优化说明。
- `external/tML-Pocket-Patches/Mods/NoxusBoss/manifest.json`：移除 `targetModVersion` 限制并默认启用（`defaultEnabled: true`）。

## 5. 五语本地化词条补全
- `android/app/src/main/assets/launcher-strings.xz`：在 0.2.1.5 原有 2814 条词条基础上，补入 55 条 0.3.5 与极致/自定义性能相关多语言词条（总计 2869 条，覆盖中/英/俄/西/葡五语）。

## 6. 解除非 Adreno 设备自定义 Vulkan 驱动限制
- `android/app/src/main/java/app/com/tmlpocket/feature/renderers/TurnipDriver.kt`：解除 `compatible` 仅限 Adreno GPU 的限制，允许所有 ARM64（4 KiB / 16 KiB 页）设备在「设置 → 游戏渲染」中显示并导入自定义 Vulkan 驱动（如 PanVK 等 ZIP 驱动包）及切换「Turnip 系统内存渲染（实验）」。
