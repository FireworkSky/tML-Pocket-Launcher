import { rankTitles } from '../../domain/title-search';
import { useEffect, useState } from 'react';
import { ItemGrid } from '../../components/item-grid';
import { Badge, Button, EmptyState, Icon, Switch } from '../../components/ui';
import { useTranslation } from '../../i18n';
import { nativeRequest } from '../../native/bridge';
import { useLauncher } from '../../state/launcher';

type Texture = { icon: string; size: number | null; file: string; title: string; author: string; version: string; description: string; archived: boolean; valid: boolean };
type Action = 'archive' | 'restore' | 'delete';

type SearchProps = { query: string; clearSearch: () => void };

type WorkshopInfo = { creator: string; previewUrl: string };
const workshopInfo = new Map<string, WorkshopInfo>();

export function DownloadedTextures({ query, clearSearch }: SearchProps) {
  const { nativeState } = useLauncher();
  const instance = nativeState?.activeInstance;
  return instance ? <TextureList key={instance} instance={instance} query={query} clearSearch={clearSearch} /> : null;
}

function workshopId(file: string) {
  return /\[(\d{1,20})\](?:\.zip)?$/i.exec(file)?.[1] ?? '';
}

function TextureList({ instance, query, clearSearch }: SearchProps & { instance: string }) {
  const { t } = useTranslation();
  const { openDialog, closeDialog, nativeState, notify } = useLauncher();
  const [items, setItems] = useState<Texture[]>([]);
  const [revision, setRevision] = useState(0);
  const [loading, setLoading] = useState(true);
  const [working, setWorking] = useState(false);
  const [error, setError] = useState('');
  const [details, setDetails] = useState(() => new Map(workshopInfo));
  useEffect(() => {
    let active = true;
    async function loadDetails() {
      for (const item of items) {
        const id = workshopId(item.file);
        if (!active) break;
        if (!id || workshopInfo.has(id)) continue;
        try {
          const value = await nativeRequest<WorkshopInfo>('workshop.details', { appId: 105600, id });
          if (!active) break;
          workshopInfo.set(id, { creator: value.creator, previewUrl: value.previewUrl });
          setDetails(new Map(workshopInfo));
        } catch { /* Local pack metadata remains available offline. */ }
      }
    }
    void loadDetails();
    return () => { active = false; };
  }, [items]);
  const refresh = () => setRevision(n => n + 1);
  useEffect(() => {
    window.addEventListener('launcher-textures-imported', refresh);
    return () => window.removeEventListener('launcher-textures-imported', refresh);
  }, []);
  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError('');
    nativeRequest<Texture[]>('textures.list', { instance })
      .then(list => { if (!cancelled) setItems(list); })
      .catch((reason: Error) => { if (!cancelled) setError(reason.message); })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [instance, revision]);

  async function manage(item: Texture, action: Action) {
    setWorking(true);
    try {
      await nativeRequest('textures.manage', { instance, file: item.file, archived: item.archived, action });
      refresh();
    } catch (reason) {
      notify(t((reason as Error).message));
    } finally {
      setWorking(false);
    }
  }
  function remove(item: Texture) {
    openDialog({
      title: t('删除 {name}', { name: item.title }),
      description: t('此材质包的本地文件将被永久删除。'),
      actions: <><Button onClick={() => closeDialog()}>{t('取消')}</Button>
        <Button variant="primary" onClick={() => { closeDialog(); void manage(item, 'delete'); }}>{t('删除')}</Button></>,
    });
  }
  const visible = rankTitles(items, query, item => item.title, item => `${item.author} ${item.file}`);
  const locked = working || loading || nativeState?.busy;
  if (error) return <div role="alert">{t(error)} <Button onClick={refresh}>{t('重试')}</Button></div>;
  if (loading) return <p role="status">{t('正在读取…')}</p>;
  if (!items.length) return (
    <EmptyState symbol="wallpaper" title={t('还没有资源')} description={t('在资源工坊下载材质包后，可在这里查看。')} />
  );
  if (!visible.length) return (
    <EmptyState symbol="search" title={t('没有匹配的资源')} description={t('试试其他关键词或清除筛选。')}>
      <Button onClick={clearSearch}>{t('清除筛选')}</Button>
    </EmptyState>
  );
  return (
    <section className="native-mod-list local-resource-cards" aria-label={t('本地资源')}>
      <ItemGrid items={visible} minWidth={360}>
        {item => {
          const id = workshopId(item.file);
          const detail = details.get(id);
          const image = item.icon || detail?.previewUrl;
          const size = item.size == null ? t('大小未知') : item.size < 1000000
            ? `${(item.size / 1000).toFixed(1)} KB` : `${(item.size / 1000000).toFixed(1)} MB`;
          return (
          <div className="resource-row native-mod-row" key={`${item.archived}/${item.file}`}>
            <div className="native-mod-summary">
              <span className="resource-icon">{image ? <img src={image} alt="" loading="lazy" /> : <Icon name="wallpaper" />}</span>
              <div className="resource-copy">
                <h3>{item.title}</h3>
                {item.version && <div className="native-mod-badges"><Badge>{item.version}</Badge></div>}
                <p>{item.author || detail?.creator || t('未知')} · {size}</p>
                {!item.valid && <p>{t('无法读取材质包清单')}</p>}
              </div>
            </div>
            <div className="native-mod-actions">
              <Button onClick={() => openDialog({
                title: item.title,
                description: item.description || t('暂无描述'),
                body: <div>
                  <p>{item.file}</p>
                  {item.author && <p>{t('作者')} · {item.author}</p>}
                  <p>{id ? `${t('上传者')} · ${detail?.creator || t('未知')}` : t('本地资源')}</p>
                  <p>{size} · {item.archived ? t('已收起') : t('在游戏目录中')}</p>
                </div>,
              })}>{t('详情')}</Button>
              <Switch checked={!item.archived} disabled={locked}
                label={`${t('在游戏目录中')} · ${item.title}`}
                onChange={inGame => void manage(item, inGame ? 'restore' : 'archive')} />
              <Button disabled={locked} onClick={() => remove(item)}>{t('删除')}</Button>
            </div>
          </div>
        ); }}
      </ItemGrid>
    </section>
  );
}
