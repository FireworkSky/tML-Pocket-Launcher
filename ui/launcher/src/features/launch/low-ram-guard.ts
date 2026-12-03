import type { NativeSnapshot } from '../../native/models';

const LOW_RAM_THRESHOLD_MIB = 4608; // Covers nominal 2 GB, 3 GB, and 4 GB Android devices.
const HEAVY_MOD_COUNT_THRESHOLD = 8;

const HEAVY_MOD_IDS = new Set([
  'calamitymod',
  'calamitymodmusic',
  'thoriummod',
  'fargowiltassouls',
  'starsabove',
  'noxusboss',
  'catalystmod',
  'spiritmod',
  'redemption',
  'sots',
  'infernummode',
]);

export interface LowRamWarning {
  ramGb: string;
  enabledCount: number;
  heavyMods: string[];
}

export function evaluateLowRamGuard(snapshot: NativeSnapshot | null | undefined): LowRamWarning | null {
  if (!snapshot) return null;
  const totalMiB = snapshot.deviceTotalRamMiB ?? 0;
  if (totalMiB <= 0 || totalMiB > LOW_RAM_THRESHOLD_MIB) return null;

  const renderer = snapshot.preferences.rendererPlugin ?? 'native';
  if (renderer !== 'native' && renderer !== 'vulkan') return null;
  if (snapshot.preferences.textureMemorySaving === true) return null;

  const enabledMods = snapshot.mods.filter((m) => m.enabled && !m.builtin);
  if (enabledMods.length === 0) return null;

  const heavyMods = enabledMods
    .filter((m) => HEAVY_MOD_IDS.has(m.id.toLowerCase()))
    .map((m) => m.title || m.id);

  if (heavyMods.length === 0 && enabledMods.length < HEAVY_MOD_COUNT_THRESHOLD) return null;

  const ramGb = Math.max(1, Math.round((totalMiB / 1024) * 10) / 10).toFixed(1);
  return { ramGb, enabledCount: enabledMods.length, heavyMods };
}
