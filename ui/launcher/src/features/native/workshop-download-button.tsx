import { useState } from 'react';
import { nativeRequest } from '../../native/bridge';
import { useLauncher } from '../../state/launcher';
import { Button, Icon } from '../../components/ui';
import { useTranslation } from '../../i18n';
import { useDownloads } from './download-state';

type WorkshopTarget =
  | { id: string; expectedMod?: string; version?: string; minimumVersion?: never }
  | { id?: never; expectedMod: string; version?: never; minimumVersion?: string };

export function WorkshopDownloadButton({ id, title, appId, compact, disabled, expectedMod, version, minimumVersion }: WorkshopTarget & {
  title: string; appId: number; compact?: boolean; disabled?: boolean;
}) {
  const { t } = useTranslation();
  const downloads = useDownloads();
  const { nativeState, openDialog, closeDialog } = useLauncher();
  const [checking, setChecking] = useState(false);
  const task = downloads.tasks.find((entry) => {
    const params = entry.params as { appId?: number; id?: string; expectedMod?: string } | undefined;
    return entry.method === 'workshop.download' && params?.appId === appId &&
      (id ? params.id === id : params.expectedMod === expectedMod) &&
      (entry.status === 'queued' || entry.status === 'running');
  });
  const text = version ? t('更新至 {version}', { version }) : t(id ? '下载并安装' : '下载');
  const size = task?.message.match(/\d+(?:\.\d+)?(?:\/\d+(?:\.\d+)?)? MB\b/)?.[0];
  const progressText = task && (task.status === 'queued' ? t('排队中') : size || (task.progress >= 0 ? task.progress + '%' : t('下载中')));
  const enqueue = () => downloads.start({
    method: 'workshop.download', params: { appId, id, title, expectedMod, expectedVersion: version, minimumVersion },
    name: title, source: t('{game} 创意工坊', { game: appId === 1281930 ? 'tModLoader' : 'Terraria' }),
  });
  type Details = { title: string; dependencyIds?: string[]; keyValues?: Record<string, string> };
  async function checkAndDownload() {
    if (!id || appId !== 1281930) { enqueue(); return; }
    setChecking(true);
    try {
      const getDetails = (itemId: string) => nativeRequest<Details>('workshop.details', { appId, id: itemId });
      const info = await getDetails(id);
      const tag = (item: Details, key: string) => Object.entries(item.keyValues ?? {}).find(([k]) => k.toLowerCase() === key)?.[1];
      const required = new Map<string, { id?: string; name: string; internal?: string }>();
      const has = (name: string) => nativeState?.mods.some(mod => !mod.error && mod.id.toLowerCase() === name.toLowerCase());
      for (const childId of new Set(info.dependencyIds ?? [])) {
        if (childId === id) continue;
        const child = await getDetails(childId).catch(() => undefined);
        const internal = child && tag(child, 'name');
        if (internal && has(internal)) continue;
        required.set((internal || childId).toLowerCase(), { id: childId, name: child?.title || childId, internal });
      }
      for (const raw of (tag(info, 'modreferences') || '').split(',')) {
        const name = raw.trim();
        if (name && !has(name) && !required.has(name.toLowerCase())) required.set(name.toLowerCase(), { name, internal: name });
      }
      if (!required.size) { enqueue(); return; }
      const entries = [...required.values()];
      openDialog({ title: t('下载必需前置模组'), description: t('{name} 声明了以下工坊前置。', { name: title }),
        body: <ul className="mod-dependency-list">{entries.map(dep => <li key={dep.id || dep.internal}>{dep.name}</li>)}</ul>,
        actions: <><Button onClick={() => { closeDialog(false); enqueue(); }}>{t('仅下载当前模组')}</Button>
          <Button variant="primary" onClick={() => {
            closeDialog(false);
            for (const dep of entries) downloads.start({ method: 'workshop.download', params: { appId, id: dep.id, expectedMod: dep.internal, title: dep.name }, name: dep.name, source: t('tModLoader 创意工坊') });
            enqueue();
          }}>{t('一键下载')}</Button></>,
      });
    } catch (error) {
      openDialog({ title: t('前置模组检查失败'), description: error instanceof Error ? error.message : t('读取工坊详情失败'),
        actions: <><Button onClick={() => { closeDialog(false); void checkAndDownload(); }}>{t('重试')}</Button>
          <Button onClick={() => { closeDialog(false); enqueue(); }}>{t('仅下载当前模组')}</Button></>,
      });
    } finally { setChecking(false); }
  }
  return (
    <Button className={compact ? 'workshop-download' : undefined} title={task?.message || text}
      aria-label={(progressText || text) + ' · ' + title} aria-busy={!!task || checking}
      disabled={disabled || !!task || checking} onClick={() => void checkAndDownload()}>
      {task ? <span className="steam-spinner workshop-progress" aria-hidden="true" /> : <Icon name="download" />}
      {task ? <span>{progressText}</span> : !compact && text}
    </Button>
  );
}
