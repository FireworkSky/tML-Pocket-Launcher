import { Button, Icon } from '../../components/ui';
import { useTranslation } from '../../i18n';
import { useLauncher } from '../../state/launcher';
import { useDownloads } from './download-state';

type WorkshopTarget =
  | { id: string; expectedMod?: string; version?: string; minimumVersion?: never }
  | { id?: never; expectedMod: string; version?: never; minimumVersion?: string };

export function WorkshopDownloadButton({ id, title, appId, compact, disabled, expectedMod, version, minimumVersion }: WorkshopTarget & {
  title: string; appId: number; compact?: boolean; disabled?: boolean;
}) {
  const { t } = useTranslation();
  const { nativeState } = useLauncher();
  const downloads = useDownloads();
  const task = downloads.tasks.find((entry) => {
    const params = entry.params as { appId?: number; id?: string; expectedMod?: string } | undefined;
    return entry.method === 'workshop.download' && params?.appId === appId &&
      (id ? params.id === id : params.expectedMod === expectedMod) &&
      (entry.status === 'queued' || entry.status === 'running');
  });
  const text = version ? t('更新至 {version}', { version }) : t(id ? '下载并安装' : '下载');
  const size = task?.message.match(/\d+(?:\.\d+)?(?:\/\d+(?:\.\d+)?)? MB\b/)?.[0];
  const progressText = task && (size || (task.progress >= 0 ? task.progress + '%' : t('下载中')));
  return (
    <Button className={compact ? 'workshop-download' : undefined} title={task?.message || text}
      aria-label={(progressText || text) + ' · ' + title} aria-busy={!!task}
      disabled={disabled || nativeState?.busy || downloads.activeCount > 0}
      onClick={() => downloads.start({
        method: 'workshop.download', params: { appId, id, title, expectedMod, expectedVersion: version, minimumVersion },
        name: title, source: t('{game} 创意工坊', { game: appId === 1281930 ? 'tModLoader' : 'Terraria' }),
      })}>
      {task ? <span className="steam-spinner workshop-progress" aria-hidden="true" /> : <Icon name="download" />}
      {task ? <span>{progressText}</span> : !compact && text}
    </Button>
  );
}
