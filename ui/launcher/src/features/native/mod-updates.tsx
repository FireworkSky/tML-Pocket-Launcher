import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from '../../i18n';
import { nativeRequest } from '../../native/bridge';
import { useLauncher } from '../../state/launcher';

type UpdateMatch = { id: string; version: string; update: boolean };
type UpdateMatches = Record<string, UpdateMatch | null>;

const ModUpdateContext = createContext({
  matches: {} as UpdateMatches,
  checking: false,
  canCheck: false,
  check: () => {},
});

export const useModUpdates = () => useContext(ModUpdateContext);

export function ModUpdateProvider({ children }: { children: ReactNode }) {
  const { nativeState, nativeMode, notify } = useLauncher();
  const { t } = useTranslation();
  const loader = nativeState?.tml;
  const candidates = (nativeState?.mods ?? [])
    .filter((mod) => !mod.error && !mod.builtin && mod.version)
    .map(({ id, version, loaderVersion, size, changed }) => ({ id, version, loaderVersion, size, changed }))
    .sort((left, right) => left.id.localeCompare(right.id));
  const key = nativeMode && candidates.length
    ? JSON.stringify([nativeState?.activeInstance, loader, candidates])
    : null;
  const canCheck = key !== null;
  const currentKey = useRef(key);
  useEffect(() => { currentKey.current = key; }, [key]);
  const lastRequested = useRef<string | null>(null);
  const running = useRef(false);
  const [checking, setChecking] = useState(false);
  const [result, setResult] = useState<{ key: string; matches: UpdateMatches }>();

  const check = useCallback(async (manual: boolean) => {
    if (!key || !canCheck || running.current) return;
    running.current = true;
    lastRequested.current = key;
    setChecking(true);
    const [, targetLoader, installed] = JSON.parse(key) as [string, string | null, typeof candidates];
    const matches: UpdateMatches = {};
    let updates = 0;
    let unknown = 0;
    try {
      for (let i = 0; i < installed.length; i += 8) {
        const batch = installed.slice(i, i + 8);
        const found = await nativeRequest<UpdateMatches>('workshop.checkMods', {
          mods: batch.map(({ id, version, loaderVersion }) => ({ id, version, loader: targetLoader || loaderVersion })),
        });
        if (currentKey.current !== key) return;
        for (const { id } of batch) {
          const match = found[id] ?? null;
          matches[id] = match;
          if (!match) unknown++;
          else if (match.update) updates++;
        }
        setResult({ key, matches: { ...matches } });
      }
      if (manual) notify(t('检查完成：{updates} 个可更新，{unknown} 个无法确认。', { updates, unknown }));
      else if (updates > 0) notify(t('有 {updates} 个模组可更新，可在「已安装」中查看。', { updates }));
    } catch (error) {
      if (manual && currentKey.current === key) {
        notify(error instanceof Error ? t(error.message) : t('检查更新失败'));
      }
    } finally {
      running.current = false;
      setChecking(false);
    }
  }, [canCheck, key, notify, t]);

  useEffect(() => {
    if (key && canCheck && !checking && lastRequested.current !== key) void check(false);
  }, [canCheck, check, checking, key]);

  return (
    <ModUpdateContext.Provider value={{
      matches: result && result.key === key ? result.matches : {},
      canCheck,
      checking,
      check: () => void check(true),
    }}>
      {children}
    </ModUpdateContext.Provider>
  );
}
