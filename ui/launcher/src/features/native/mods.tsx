import { Select } from '../../components/form-controls';
import { ItemGrid } from '../../components/item-grid';
import { useEffect, useRef, useState } from 'react';
import { NativePacks } from './packs';
import { DownloadedTextures } from './downloaded-textures';
import { NativeWorkshopCatalog } from './workshop';
import {
  Badge,
  Button,
  EmptyState,
  Icon,
  IconButton,
  Switch,
  WorkspaceTabs,
} from '../../components/ui';
import { useTranslation } from '../../i18n';
import { useLauncher } from '../../state/launcher';
import { nativeRequest } from '../../native/bridge';
import type { NativeMod } from '../../native/models';
import { DependencyList, ModDependencies } from './mod-dependencies';
import { WorkshopDownloadButton } from './workshop-download-button';
import { ModSortSelect, compareInstalledMods } from '../mod-sort';

export function NativeModsPage() {
  const { nativeState } = useLauncher();
  return <InstalledMods key={JSON.stringify([nativeState?.activeInstance, nativeState?.tml])} />;
}

type UpdateMatch = { id: string; version: string; update: boolean };

function InstalledMods() {
  const { t, locale } = useTranslation();
  const { state, update, nativeState, openDialog, closeDialog, notify } = useLauncher();
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState('all');
  const [icons, setIcons] = useState<Record<string, string>>({});
  const requestedIcons = useRef(new Set<string>());
  const iconKey = (mod: NativeMod) =>
    JSON.stringify([nativeState?.activeInstance, mod.id, mod.version, mod.size, mod.changed]);
  const mods = nativeState?.mods || [];
  const [matches, setMatches] = useState<Record<string, UpdateMatch | null>>({});
  const [checking, setChecking] = useState(false);
  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  async function checkUpdates() {
    const candidates = mods.filter((mod) => !mod.error && !mod.builtin);
    setChecking(true);
    setMatches({});
    let updates = 0, unknown = 0;
    try {
      for (let i = 0; i < candidates.length && mounted.current; i += 8) {
        const batch = candidates.slice(i, i + 8);
        const result = await nativeRequest<Record<string, UpdateMatch | null>>('workshop.checkMods', {
          mods: batch.map(({ id, version, loaderVersion }) => ({ id, version, loader: nativeState?.tml || loaderVersion })),
        });
        if (!mounted.current) return;
        const entries = batch.map((mod) => {
          const match = result[mod.id];
          if (!match) unknown++;
          else if (match.update) updates++;
          return [iconKey(mod), match ?? null];
        });
        setMatches((previous) => ({ ...previous, ...Object.fromEntries(entries) }));
      }
      if (mounted.current) notify(t('检查完成：{updates} 个可更新，{unknown} 个无法确认。', { updates, unknown }));
    } catch (error) {
      if (mounted.current) notify(error instanceof Error ? t(error.message) : t('检查更新失败'));
    } finally {
      if (mounted.current) setChecking(false);
    }
  }
  const normalizedQuery = query.trim().toLocaleLowerCase(locale);
  const filteredMods = mods
    .filter(
      (mod) =>
        `${mod.title} ${mod.author || ''} ${mod.id}`
          .toLocaleLowerCase(locale)
          .includes(normalizedQuery) &&
        (filter === 'all' || (filter === 'enabled' ? mod.enabled : !mod.enabled)),
    )
    .sort(compareInstalledMods(state.localSort, locale));
  useEffect(() => {
    const pending = filteredMods
      .filter((mod) => !mod.error && !requestedIcons.current.has(iconKey(mod)))
      .slice(0, 24);
    if (!pending.length) return;
    pending.forEach((mod) => requestedIcons.current.add(iconKey(mod)));
    void nativeRequest<Record<string, string>>('mods.icons', {
      ids: pending.map((mod) => mod.id),
    })
      .then((loaded) => {
        setIcons((current) => ({
          ...current,
          ...Object.fromEntries(
            pending.filter((mod) => loaded[mod.id]).map((mod) => [iconKey(mod), loaded[mod.id]]),
          ),
        }));
      })
      .catch(() => {
        pending.forEach((mod) => requestedIcons.current.delete(iconKey(mod)));
      });
  }, [filteredMods, nativeState?.busy]);
  const run = (method: string, params: object = {}) =>
    void nativeRequest(method, params).catch((error: Error) =>
      openDialog({ title: t('操作未完成'), description: t(error.message) }),
    );
  const setEnabled = async (ids: string[], enabled: boolean) => {
    try {
      const result = await nativeRequest<true | { missingDependencies: Record<string, string> }>(
        'mods.enable', { ids, enabled },
      );
      if (result === true) return;
      openDialog({
        title: t('缺少必需模组'),
        description: t('下载以下依赖后，再次启用模组。'),
        body: <DependencyList dependencies={Object.entries(result.missingDependencies).map(
          ([name, requiredVersion]) => ({
            name, title: name, requiredVersion, installedVersion: '', optional: false, status: 'missing',
          }),
        )} />,
      });
    } catch (error) {
      openDialog({ title: t('操作未完成'), description: t((error as Error).message) });
    }
  };
  const confirmDelete = (id: string, title: string) =>
    openDialog({
      title: t('删除 {name}', { name: title }),
      description: t('模组文件将从当前目录删除，依赖它的模组会一并停用；存档保留。'),
      actions: (
        <>
          <Button onClick={() => closeDialog()}>{t('取消')}</Button>
          <Button
            variant="primary"
            onClick={() => {
              closeDialog();
              run('mods.delete', { id });
            }}
          >
            {t('删除模组')}
          </Button>
        </>
      ),
    });
  const [kind, setKind] = useState<'mods' | 'assets'>('mods');
  const [assetQuery, setAssetQuery] = useState('');
  const managingMods = kind === 'mods';
  const installed = (
    <>
      <div className="native-mod-tools management-tools">
        <div className="management-search">
          <div className="filter-group" role="group" aria-label={t('管理')}>
            {(['mods', 'assets'] as const).map((value) => (
              <Button key={value} className={`filter ${kind === value ? 'active' : ''}`} aria-pressed={kind === value} onClick={() => setKind(value)}>
                {t(value === 'mods' ? '模组' : '资源')}
              </Button>
            ))}
          </div>
        <label className="search-field">
          <Icon name="search" />
          <input
            type="search"
            aria-label={t(managingMods ? '搜索已安装模组' : '搜索本地资源')}
            placeholder={t('搜索名称或作者')}
            value={managingMods ? query : assetQuery}
            onChange={(event) => (managingMods ? setQuery : setAssetQuery)(event.target.value)}
          />
        </label>
        </div>
        {managingMods && <>
        <Select
          label={t('筛选模组')}
          action="manage-mod-status"
          value={filter}
          onChange={setFilter}
          options={[
            ['all', t('全部')],
            ['enabled', t('已启用')],
            ['disabled', t('已停用')],
          ]}
        />
        <ModSortSelect />
        <Button disabled={checking || nativeState?.busy || !mods.some((mod) => !mod.error && !mod.builtin)}
          onClick={() => void checkUpdates()}>
          {checking && <span className="steam-spinner workshop-progress" />}
          {t(checking ? '正在检查' : '检查更新')}
        </Button>
        <IconButton
          symbol="sliders"
          label={t('模组批量操作')}
          disabled={nativeState?.busy || !mods.some((mod) => !mod.error && !mod.builtin)}
          onClick={() =>
            openDialog({
              title: t('批量管理'),
              description: t('作用于全部可管理模组。停用时会联动停用依赖项，下次启动生效。'),
              body: (
                <div className="pack-options">
                  {[true, false].map((enabled) => (
                    <Button
                      key={String(enabled)}
                      onClick={() => {
                        closeDialog();
                        void setEnabled(
                          mods
                            .filter((mod) => !mod.error && !mod.builtin)
                            .map((mod) => mod.id),
                          enabled,
                        );
                      }}
                    >
                      {t(enabled ? '全部启用' : '全部停用')}
                    </Button>
                  ))}
                </div>
              ),
            })
          }
        />
        </>}
      </div>
      {!managingMods ? <DownloadedTextures query={assetQuery} clearSearch={() => setAssetQuery('')} /> : !mods.length ? (
        <EmptyState
          symbol="mod"
          title={t('还没有模组')}
          description={t('使用右上角「导入」添加本地模组。')}
        />
      ) : !filteredMods.length ? (
        <EmptyState
          symbol="search"
          title={t('没有匹配的模组')}
          description={t('试试其他关键词或清除筛选。')}
        >
          <Button
            onClick={() => {
              setQuery('');
              setFilter('all');
            }}
          >
            {t('清除筛选')}
          </Button>
        </EmptyState>
      ) : (
        <section className="panel native-mod-list" aria-label={t('已安装模组')}>
          <ItemGrid
            items={filteredMods}
            key={JSON.stringify([query, filter, state.localSort])}
            columns={2}
          >
            {(mod) => (
              <div className="resource-row native-mod-row" key={mod.id}>
                <span className="resource-icon">
                  {icons[iconKey(mod)] ? (
                    <img src={icons[iconKey(mod)]} alt="" />
                  ) : (
                    <Icon name="mod" />
                  )}
                </span>
                <div className="resource-copy">
                  <h3>
                    {mod.title} <Badge>{mod.version || t('无法读取')}</Badge>{' '}
                    {mod.builtin && <Badge tone="green">{t('内置触控')}</Badge>}
                  </h3>
                  <p>
                    {mod.author || mod.id} · {(mod.size / 1048576).toFixed(1)} MB
                  </p>
                  {mod.error && <p>{t(mod.error)}</p>}
                  {matches[iconKey(mod)] === null && <p>{t('未找到可确认的工坊版本')}</p>}
                  {matches[iconKey(mod)]?.update === false && <p>{t('已是最新兼容版本')}</p>}
                </div>
                <div className="native-mod-actions">
                  {matches[iconKey(mod)]?.update && (
                    <WorkshopDownloadButton appId={1281930} id={matches[iconKey(mod)]!.id}
                      title={mod.title} expectedMod={mod.id} version={matches[iconKey(mod)]!.version} disabled={checking} />
                  )}
                  {!mod.error && (
                    <Button
                      aria-label={t('查看 {name} 的依赖', { name: mod.title })}
                      onClick={() =>
                        openDialog({
                          title: t('{name} · 模组依赖', { name: mod.title }),
                          description: t('根据已安装模组和启用状态检查。'),
                          body: <ModDependencies mod={mod} />,
                        })
                      }
                    >
                      {t('依赖')}
                    </Button>
                  )}
                  {!mod.builtin && (
                    <>
                      <Switch
                        disabled={nativeState?.busy || !!mod.error}
                        label={t('启用{name}', { name: mod.title })}
                        checked={mod.enabled}
                        onChange={(enabled) => void setEnabled([mod.id], enabled)}
                      />
                      <Button
                        disabled={nativeState?.busy}
                        onClick={() => confirmDelete(mod.id, mod.title)}
                      >
                        {t('删除')}
                      </Button>
                    </>
                  )}
                </div>
              </div>
            )}
          </ItemGrid>
        </section>
      )}
    </>
  );
  return (
    <div className="native-mods-workspace">
      <WorkspaceTabs
        value={state.modTab === 'versions' ? 'installed' : state.modTab}
        onChange={(modTab) => update((current) => ({ ...current, modTab }))}
        className="reference-mod-tabs"
        label={t('模组分类')}
        items={[
          { value: 'installed', label: t('管理'), content: installed },
          { value: 'browse', label: t('模组'), content: <NativeWorkshopCatalog appId={1281930} /> },
          { value: 'assets', label: t('资源'), content: <NativeWorkshopCatalog appId={105600} /> },
          {
            value: 'packs',
            label: t('模组包'),
            count: nativeState?.packs.length || 0,
            content: <NativePacks />,
          },
        ]}
      />
    </div>
  );
}
