import { ItemGrid } from '../../components/item-grid';
import { useState } from 'react';
import { Badge, Button, EmptyState, Icon } from '../../components/ui';
import { useTranslation } from '../../i18n';
import { nativeRequest } from '../../native/bridge';
import { useLauncher } from '../../state/launcher';
import { useNativeActions } from './actions';
import { NativeField } from './controls';
import { useDownloads } from './download-state';
import { useNativeFileBrowser } from './files';
import { decodeModpackShareCode, encodeModpackShareCode, type SharedModpack } from './modpack-share';
import { encodeQrMatrix, qrMatrixToSvgPath } from './qr-svg';
import {
  ResourceBrowserLayout,
  ResourceSearch,
  ResourceSelect,
  ResourceReset,
} from './resource-layout';

function ModpackShareDialogBody({ code }: { code: string }) {
  const { t } = useTranslation();
  const matrix = encodeQrMatrix(code);
  const viewBoxSize = matrix ? matrix.size + 8 : 0;
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 12, alignItems: 'center' }}>
      {matrix ? (
        <svg
          width={196}
          height={196}
          viewBox={`0 0 ${viewBoxSize} ${viewBoxSize}`}
          role="img"
          aria-label={t('模组包分享二维码')}
          style={{ background: '#ffffff', borderRadius: 10, padding: 6 }}
        >
          <path d={qrMatrixToSvgPath(matrix)} fill="#111111" />
        </svg>
      ) : (
        <p style={{ margin: 0, fontSize: 12, opacity: 0.8 }}>
          {t('模组数量较多，二维码容量不足，请直接复制下方分享码发送给好友。')}
        </p>
      )}
      <pre
        tabIndex={0}
        style={{
          margin: 0,
          width: '100%',
          maxHeight: 96,
          overflow: 'auto',
          padding: '8px 10px',
          borderRadius: 8,
          fontSize: 11,
          wordBreak: 'break-all',
          whiteSpace: 'pre-wrap',
          userSelect: 'text',
          background: 'rgba(127, 127, 127, 0.14)',
        }}
      >
        {code}
      </pre>
    </div>
  );
}

function ModpackImportDialog({
  installedIds,
  onImport,
  onClose,
}: {
  installedIds: Set<string>;
  onImport: (pack: SharedModpack, missing: string[]) => Promise<void>;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [raw, setRaw] = useState('');
  const [busy, setBusy] = useState(false);

  let parsed: SharedModpack | null = null;
  let error: string | null = null;
  if (raw.trim()) {
    try {
      parsed = decodeModpackShareCode(raw);
    } catch (e) {
      error = e instanceof Error ? e.message : t('分享码格式无效或已损坏');
    }
  }
  const missing = parsed
    ? parsed.mods.filter((id) => !installedIds.has(id.toLowerCase()))
    : [];

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
      <NativeField
        label="分享码或 JSON"
        value={raw}
        onChange={setRaw}
        placeholder="粘贴 TMLP1:... 分享码"
      />
      {error && <p style={{ margin: 0, fontSize: 12, color: 'var(--danger, #f25c54)' }}>{t(error)}</p>}
      {parsed && (
        <div style={{ fontSize: 12, lineHeight: 1.5 }}>
          <div>
            <strong>{parsed.name}</strong> · {t('{count} 个模组', { count: parsed.mods.length })}
          </div>
          {missing.length > 0 ? (
            <p style={{ margin: '4px 0 0', opacity: 0.9 }}>
              {t('缺少 {count} 个模组，导入后将自动加入工坊下载队列：', { count: missing.length })}
              {missing.slice(0, 8).join(', ')}
              {missing.length > 8 ? ` (+${missing.length - 8})` : ''}
            </p>
          ) : (
            <p style={{ margin: '4px 0 0', opacity: 0.9 }}>
              {t('全部模组已安装，导入后将立即启用该联机清单。')}
            </p>
          )}
        </div>
      )}
      <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end', marginTop: 4 }}>
        <Button onClick={onClose}>{t('取消')}</Button>
        <Button
          variant="primary"
          disabled={!parsed || busy}
          onClick={async () => {
            if (!parsed) return;
            setBusy(true);
            try {
              await onImport(parsed, missing);
              onClose();
            } finally {
              setBusy(false);
            }
          }}
        >
          {missing.length > 0 ? t('保存并下载缺失模组') : t('导入并立即启用')}
        </Button>
      </div>
    </div>
  );
}

export function NativePacks({ catalog = false }: { catalog?: boolean }) {
  const { t } = useTranslation();
  const launcher = useLauncher();
  const { nativeState, openDialog, closeDialog, notify } = launcher;
  const { importInfo } = useNativeActions(launcher);
  const { exportJson } = useNativeFileBrowser();
  const downloads = useDownloads();
  const [name, setName] = useState('');
  const [query, setQuery] = useState('');
  const [sort, setSort] = useState('name');
  const packs = nativeState?.packs || [];
  const enabledModIds = (nativeState?.mods || [])
    .filter((mod) => mod.enabled && !mod.builtin && !mod.error)
    .map((mod) => mod.id);
  const installedIds = new Set(
    (nativeState?.mods || []).filter((mod) => !mod.error).map((mod) => mod.id.toLowerCase()),
  );

  const openShareDialog = (packName: string, mods: string[]) => {
    try {
      const code = encodeModpackShareCode({ name: packName, mods });
      openDialog({
        title: t('分享模组包 · {name}', { name: packName }),
        description: t('好友粘贴分享码或扫码即可一键下载并同步相同模组清单'),
        body: <ModpackShareDialogBody code={code} />,
        actions: (
          <>
            <Button onClick={() => closeDialog()}>{t('关闭')}</Button>
            <Button
              variant="primary"
              onClick={async () => {
                try {
                  await navigator.clipboard.writeText(code);
                  notify(t('已复制模组包分享码'));
                } catch {
                  notify(t('无法复制到剪贴板，请手动选中复制'));
                }
              }}
            >
              {t('复制分享码')}
            </Button>
          </>
        ),
      });
    } catch (error) {
      openDialog({
        title: t('无法生成分享码'),
        description: t(error instanceof Error ? error.message : '模组包名称或清单无效'),
      });
    }
  };

  const openImportCodeDialog = () => {
    openDialog({
      title: t('输入联机模组包分享码'),
      description: t('粘贴好友发送的 TMLP1: 分享码，自动保存预设并下载缺失的工坊模组'),
      body: (
        <ModpackImportDialog
          installedIds={installedIds}
          onClose={() => closeDialog()}
          onImport={async (pack, missing) => {
            try {
              await nativeRequest('packs.save', { name: pack.name, mods: pack.mods });
              if (missing.length === 0) {
                await nativeRequest('packs.apply', { name: pack.name });
                notify(t('已导入并启用模组包 {name}', { name: pack.name }));
              } else {
                for (const modId of missing) {
                  downloads.start({
                    method: 'workshop.download',
                    params: { appId: 1281930, expectedMod: modId, title: modId },
                    name: modId,
                    source: t('tModLoader 创意工坊'),
                  });
                }
                notify(
                  t('已保存 {name}，正在下载 {count} 个缺失模组，完成后点击应用即可', {
                    name: pack.name,
                    count: missing.length,
                  }),
                );
              }
            } catch (error) {
              notify(t(error instanceof Error ? error.message : '操作未完成'));
            }
          }}
        />
      ),
    });
  };
  const visible = packs
    .filter((pack) => pack.name.toLowerCase().includes(query.trim().toLowerCase()))
    .sort((a, b) =>
      sort === 'size'
        ? b.mods.length - a.mods.length || a.name.localeCompare(b.name)
        : a.name.localeCompare(b.name),
    );
  const run = (method: string, params: object) =>
    void nativeRequest(method, params).catch((error: Error) =>
      openDialog({ title: t('操作未完成'), description: t(error.message) }),
    );
  const tools = (
    <>
      <NativeField
        label="模组包名称"
        value={name}
        onChange={setName}
        placeholder="保存当前启用清单"
      />
      <Button
        disabled={!name.trim() || nativeState?.busy}
        onClick={() => run('packs.save', { name: name.trim() })}
      >
        {t('保存模组包')}
      </Button>
      <Button
        disabled={enabledModIds.length === 0 || nativeState?.busy}
        onClick={() => openShareDialog(name.trim() || 'Multiplayer Pack', enabledModIds)}
      >
        {t('分享当前模组')}
      </Button>
      <Button disabled={nativeState?.busy} onClick={openImportCodeDialog}>
        {t('输入分享码')}
      </Button>
      {catalog && <Button onClick={() => importInfo('pack')}>{t('导入 JSON')}</Button>}
    </>
  );
  const list = !visible.length ? (
    <EmptyState
      symbol="folder"
      title={packs.length ? t('没有匹配的模组包') : t('还没有模组包')}
      description={
        packs.length
          ? t('试试其他关键词，或重置筛选。')
          : t('把当前启用的模组清单保存为预设，可导出分享。')
      }
    >
      {!!packs.length && (
        <ResourceReset
          onClick={() => {
            setQuery('');
            setSort('name');
          }}
        />
      )}
    </EmptyState>
  ) : (
    <div className={catalog ? 'resource-pack-list' : 'panel'}>
      <ItemGrid items={visible} key={JSON.stringify([query, sort])}>
        {(pack) => (
          <article
            className={catalog ? 'resource-catalog-card resource-pack-card' : 'resource-row'}
            key={pack.name}
          >
            <span className={catalog ? 'resource-cover' : 'resource-icon'}>
              <Icon name="folder" />
            </span>
            <div className={catalog ? 'resource-card-copy' : 'resource-copy'}>
              <h3>{pack.name}</h3>
              <p>{t('{count} 个模组 · 启用清单预设', { count: pack.mods.length })}</p>
              {catalog && <Badge>{t('本地模组包')}</Badge>}
            </div>
            <div className="resource-pack-actions">
              <Button
                disabled={nativeState?.busy}
                onClick={() =>
                  openDialog({
                    title: t('应用 {name}', { name: pack.name }),
                    description: t('将替换当前启用清单并检查依赖；缺失模组时保留原清单。'),
                    actions: (
                      <>
                        <Button onClick={() => closeDialog()}>{t('取消')}</Button>
                        <Button
                          onClick={() => {
                            closeDialog();
                            run('packs.apply', { name: pack.name });
                          }}
                        >
                          {t('应用')}
                        </Button>
                      </>
                    ),
                  })
                }
              >
                {t('应用')}
              </Button>
              <Button
                disabled={nativeState?.busy || pack.mods.length === 0}
                onClick={() => openShareDialog(pack.name, pack.mods)}
              >
                {t('分享码')}
              </Button>
              <Button
                disabled={nativeState?.busy}
                onClick={() => exportJson(pack.name, JSON.stringify(pack.mods, null, 2))}
              >
                {t('导出')}
              </Button>
              <Button
                disabled={nativeState?.busy}
                onClick={() =>
                  openDialog({
                    title: t('删除模组包 {name}', { name: pack.name }),
                    description: t('仅删除此预设清单，已安装模组和存档保留。'),
                    actions: (
                      <>
                        <Button onClick={() => closeDialog()}>{t('取消')}</Button>
                        <Button
                          onClick={() => {
                            closeDialog();
                            run('packs.delete', { name: pack.name });
                          }}
                        >
                          {t('删除清单')}
                        </Button>
                      </>
                    ),
                  })
                }
              >
                {t('删除')}
              </Button>
            </div>
          </article>
        )}
      </ItemGrid>
    </div>
  );
  if (!catalog)
    return (
      <>
        <div className="native-toolbar">{tools}</div>
        {list}
      </>
    );
  return (
    <ResourceBrowserLayout
      title={t('模组包')}
      summary={t('{visible} 个匹配 · 共 {total} 个本地预设', {
        visible: visible.length,
        total: packs.length,
      })}
      filters={
        <>
          <ResourceSearch
            label={t('搜索模组包')}
            placeholder={t('搜索名称')}
            value={query}
            onChange={setQuery}
          />
          <ResourceSelect
            label={t('模组包排序')}
            value={sort}
            onChange={setSort}
            options={[
              ['name', t('名称')],
              ['size', t('模组数量')],
            ]}
          />
          <div className="resource-filter-tools">{tools}</div>
          <div className="resource-source">
            <span>{t('模组包来源')}</span>
            <Badge>{t('本地 JSON 清单')}</Badge>
            <p>{t('模组包保存模组名称与启用清单；应用前会检查已安装的模组和依赖。')}</p>
          </div>
          <ResourceReset
            onClick={() => {
              setQuery('');
              setSort('name');
            }}
          />
        </>
      }
    >
      {list}
    </ResourceBrowserLayout>
  );
}
