import { rankTitles } from '../../domain/title-search';
import { ItemGrid } from '../../components/item-grid';
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Badge, Button, EmptyState, Icon } from '../../components/ui';
import { LabeledSelect } from '../../components/form-controls';
import { nativeRequest } from '../../native/bridge';
import { useLauncher } from '../../state/launcher';
import { useSteam } from './steam/state';
import { WorkshopDownloadButton } from './workshop-download-button';
import { useTranslation } from '../../i18n';

type WorkshopApp = 105600 | 1281930;
type SortMode =
  | 'popular'
  | 'highestRated'
  | 'newest'
  | 'updated'
  | 'subscriptions'
  | 'playtimeTrend'
  | 'averagePlaytimeTrend'
  | 'totalPlaytime'
  | 'averagePlaytime'
  | 'sessionsTrend'
  | 'totalSessions';
interface WorkshopItem {
  appId: WorkshopApp;
  id: string;
  title: string;
  description: string;
  creator: string;
  previewUrl: string;
  subscriptions: number;
  votesUp: number;
  votesDown: number;
  tags: string[];
  keyValues: Record<string, string>;
  dependencyIds?: string[];
}
interface WorkshopPage {
  items: WorkshopItem[];
  total: number;
}

const WORKSHOP_COLUMNS = 3;
let modFrontPage: { scope: string; expires: number; value: WorkshopPage } | undefined;

function WorkshopPreview({ item }: { item: WorkshopItem }) {
  const [failedUrl, setFailedUrl] = useState<string>();
  return item.previewUrl && failedUrl !== item.previewUrl ? (
    <img
      src={item.previewUrl}
      alt=""
      loading="lazy"
      onError={() => setFailedUrl(item.previewUrl)}
    />
  ) : (
    <Icon name={item.appId === 1281930 ? 'mod' : 'wallpaper'} />
  );
}

const SORTS: readonly { id: SortMode; label: string }[] = [
  { id: 'popular', label: '最热门' },
  { id: 'highestRated', label: '最受好评（发布至今）' },
  { id: 'newest', label: '最近发行' },
  { id: 'updated', label: '最新更新' },
  { id: 'subscriptions', label: '不重复订阅者总计' },
  { id: 'playtimeTrend', label: '近期游戏时间' },
  { id: 'averagePlaytimeTrend', label: '近期平均游戏时间' },
  { id: 'totalPlaytime', label: '总计游戏时间' },
  { id: 'averagePlaytime', label: '总计平均游戏时间' },
  { id: 'sessionsTrend', label: '游戏会话数' },
  { id: 'totalSessions', label: '总计游戏会话数' },
];
const DAY_RANGES = [
  [1, '今天'],
  [7, '1 周'],
  [30, '30 天'],
  [90, '3 个月'],
  [180, '6 个月'],
  [365, '1 年'],
  [0, '发布至今'],
] as const;
const TERRARIA_WORLD_CATEGORIES = [
  ['Adventure Worlds', 'Adventure'],
  ['Golf Worlds', 'Golf'],
  ['All Items Worlds', 'All Items'],
  ['Starter Worlds', 'Starter'],
  ['Journey Worlds', 'Journey'],
  ['Classic Worlds', 'Classic'],
  ['Expert Worlds', 'Expert'],
  ['Master Worlds', 'Master'],
  ['Challenge Worlds', 'Challenge'],
  ['Corruption Worlds', 'Corruption'],
  ['Crimson Worlds', 'Crimson'],
  ['Small Worlds', 'Small'],
  ['Medium Worlds', 'Medium'],
  ['Large Worlds', 'Large'],
  ['Other Worlds', 'Other Worlds'],
] as const;
const TERRARIA_PACK_CATEGORIES = [
  ['From Terraria Mods', 'From Terraria Mods'],
  ['Popular Culture', 'Popular Culture'],
  ['Fun/Silly', 'Fun/Silly'],
  ['High Resolution', 'High Resolution'],
  ['Music', 'Music'],
  ['Language/Translations', 'Language/Translations'],
  ['Overhaul', 'Overhaul'],
  ['Tweaks', 'Tweaks'],
  ['Other Packs', 'Other Packs'],
] as const;
const TML_CATEGORIES = [
  'New Content',
  'Utilities',
  'Library',
  'Translation',
  'Quality of Life',
  'Gameplay Tweaks',
  'Audio Tweaks',
  'Visual Tweaks',
  'Custom World Gen',
];
const TML_VERSIONS = ['1.3', '1.4.3', '1.4.4', '1.4.4-Transitive'];
const TML_LANGUAGES = [
  'English',
  'German',
  'Italian',
  'French',
  'Spanish',
  'Russian',
  'Chinese',
  'Portuguese',
  'Polish',
];

export function NativeWorkshopCatalog({ appId }: { appId: WorkshopApp }) {
  // Changing app or Steam account starts a fresh catalog and invalidates in-flight responses.
  const { account } = useSteam();
  const scope = account ? JSON.stringify([account.phase, account.account]) : undefined;
  return <WorkshopCatalog key={JSON.stringify([appId, scope])} appId={appId} scope={scope} />;
}

function WorkshopCatalog({ appId, scope }: { appId: WorkshopApp; scope?: string }) {
  const { t, locale } = useTranslation();
  const launcher = useLauncher();
  const { nativeState, notify } = launcher;
  const opened = useRef(false);
  const [query, setQuery] = useState('');
  const [filtersOpen, setFiltersOpen] = useState(true);
  const filtersId = `workshop-filters-${appId}`;
  const [sort, setSort] = useState<SortMode>('popular');
  const [days, setDays] = useState(90);
  const [category, setCategory] = useState('');
  const [resourceType, setResourceType] = useState<'worlds' | 'packs'>('packs');
  const [version, setVersion] = useState('');
  const [language, setLanguage] = useState('');
  const [page, setPage] = useState(1);
  const [result, setResult] = useState<WorkshopPage | null>(null);
  const [hasMore, setHasMore] = useState(false);
  const [detail, setDetail] = useState<WorkshopItem | null>(null);
  const [loading, setLoading] = useState(false);
  const detailCard = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    const card = detailCard.current;
    const viewport = card?.closest<HTMLElement>('.page-scroll');
    if (appId !== 105600 || !card || !viewport) return;
    const results = card.parentElement!;
    const note = results.querySelector<HTMLElement>('.resource-browser-note');
    const resize = () => {
      const gap = parseFloat(getComputedStyle(results).rowGap) || 0;
      card.style.minHeight = `${Math.max(210, viewport.clientHeight - (note?.offsetHeight ?? 0) - gap)}px`;
    };
    resize();
    const observer = new ResizeObserver(resize);
    observer.observe(viewport);
    if (note) observer.observe(note);
    card.scrollIntoView({ block: 'start', behavior: 'instant' });
    return () => observer.disconnect();
  }, [appId, detail?.id, loading]);
  const [failure, setFailure] = useState<Error | string>();
  const failureMessage = failure instanceof Error ? t(failure.message) : failure && t(failure);
  const [loadingMore, setLoadingMore] = useState(false);
  const generation = useRef(0);
  const activeQuery = useRef<{
    appId: WorkshopApp;
    search: string;
    sort: SortMode;
    days: number;
    category?: string;
    version?: string;
    language?: string;
  }>(null);
  useEffect(
    () => () => {
      generation.current++;
    },
    [],
  );

  const title = t(appId === 1281930 ? 'tModLoader 模组' : 'Terraria 资源');
  const categoryLabel = t(
    appId === 1281930 ? '模组分类' : resourceType === 'worlds' ? '世界分类' : '资源包分类',
  );

  const search = useCallback(
    async (nextPage = 1, sortOverride = sort, daysOverride = days, useCache = false,
      typeOverride = resourceType, categoryOverride = category, versionOverride = version, languageOverride = language) => {
      if (nextPage > 1 && (loading || loadingMore)) return;
      const pageSize = WORKSHOP_COLUMNS * 7;
      const append = nextPage > 1;
      const filters = append
        ? activeQuery.current
        : {
            appId,
            search: query.trim(),
            sort: sortOverride,
            days: daysOverride,
            category: categoryOverride || (appId === 105600 ? (typeOverride === 'packs' ? '@terraria-packs' : '@terraria-worlds') : undefined),
            version: versionOverride || undefined,
            language: languageOverride || undefined,
          };
      if (!filters) return;
      const token = ++generation.current;
      const setPending = append ? setLoadingMore : setLoading;
      setPending(true);
      setFailure(undefined);
      if (!append) {
        setLoadingMore(false);
        setDetail(null);
        setResult(null);
        activeQuery.current = null;
        setHasMore(false);
      }
      try {
        const frontPage = !append && filters.appId === 1281930 && !filters.search &&
          !filters.category && !filters.version && !filters.language && filters.sort === 'popular' && filters.days === 90;
        const cached = useCache && frontPage && scope && modFrontPage?.scope === scope &&
          modFrontPage.expires > Date.now() ? modFrontPage.value : undefined;
        const value = cached ?? await nativeRequest<WorkshopPage>('workshop.query', {
          ...filters,
          page: nextPage,
          pageSize: pageSize,
        });
        if (token !== generation.current) return;
        if (frontPage && scope && !cached) {
          modFrontPage = { scope, expires: Date.now() + 5 * 60_000, value };
        }
        if (token === generation.current) {
          activeQuery.current = filters;
          setResult((previous) => {
            const items = append ? [...(previous?.items ?? [])] : [];
            const seen = new Set(items.map((item) => item.id));
            for (const item of value.items) {
              if (seen.has(item.id)) continue;
              seen.add(item.id);
              items.push(item);
            }
            return { items: rankTitles(items, filters.search, item => item.title || ''), total: value.total };
          });
          setHasMore(value.items.length > 0 && nextPage * pageSize < value.total);
          setPage(nextPage);
        }
      } catch (error) {
        if (token === generation.current)
          setFailure(error instanceof Error ? error : '工坊目录读取失败，请重试。');
      } finally {
        if (token === generation.current) setPending(false);
      }
    },
    [
      appId,
      category,
      days,
      language,
      loading,
      loadingMore,
      query,
      resourceType,
      scope,
      sort,
      version,
    ],
  );

  useEffect(() => {
    if (opened.current) return;
    const timer = window.setTimeout(() => {
      opened.current = true;
      void search(1, 'popular', 90, true);
    }, 0);
    return () => window.clearTimeout(timer);
  }, [appId, search]);

  const openDetail = async (item: WorkshopItem) => {
    if (loading || loadingMore) return;
    const token = ++generation.current;
    setDetail(item);
    setFailure(undefined);
    try {
      const value = await nativeRequest<WorkshopItem>('workshop.details', {
        appId: item.appId,
        id: item.id,
      });
      if (token === generation.current && value.appId === item.appId && value.id === item.id)
        setDetail(value);
    } catch (error) {
      if (token === generation.current)
        setFailure(error instanceof Error ? error : '工坊项目读取失败，请重试。');
    }
  };

  const lookup = async (id: string) => {
    if (!/^[0-9]{1,20}$/.test(id) || loading || loadingMore) return;
    const token = ++generation.current;
    setLoading(true);
    setFailure(undefined);
    try {
      const item = await nativeRequest<WorkshopItem>('workshop.details', { appId, id });
      if (token !== generation.current) return;
      if (item.appId !== appId || item.id !== id) setFailure('Steam 返回的项目与所选工坊不匹配');
      else setDetail(item);
    } catch (error) {
      if (token === generation.current)
        setFailure(error instanceof Error ? error : '工坊项目读取失败，请重试。');
    } finally {
      if (token === generation.current) setLoading(false);
    }
  };

  const declaredReferences = Object.entries(detail?.keyValues ?? {}).find(
    ([name]) => name.toLowerCase() === 'modreferences',
  )?.[1];
  const dependencyNames = [
    ...new Set(
      declaredReferences
        ?.split(',')
        .map((name) => name.trim())
        .filter(Boolean),
    ),
  ];
  const dependencyIds = detail?.dependencyIds ?? [];
  const isLoading = loading || loadingMore;
  const categoryOptions =
    appId === 1281930
      ? TML_CATEGORIES.map((item) => [item, item] as const)
      : resourceType === 'worlds'
        ? TERRARIA_WORLD_CATEGORIES
        : TERRARIA_PACK_CATEGORIES;

  const sortControls = (
    <>
          <LabeledSelect
            label={t('排序顺序')}
            value={sort}
            disabled={isLoading}
            onChange={(selection) => {
              const value = selection as SortMode;
              setSort(value);
              void search(1, value);
            }}
            options={SORTS.map((item) => [item.id, t(item.label)])}
          />
          <LabeledSelect
            label={t('时间范围')}
            value={String(days)}
            disabled={isLoading}
            onChange={(selection) => {
              const value = Number(selection);
              setDays(value);
              void search(1, sort, value);
            }}
            options={DAY_RANGES.map(([value, label]) => [String(value), t(label)])}
          />
    </>
  );

  const filters = (
    <>
      <div className="workshop-five-filters" style={appId === 105600 ? { gridTemplateColumns: 'repeat(4, minmax(0, 1fr))' } : undefined}>
        {sortControls}
        {appId === 105600 && (
          <LabeledSelect
            className="workshop-category-filter"
            label={t('资源类型')}
            value={resourceType}
            disabled={loadingMore}
            onChange={(value) => {
              const nextType = value as 'worlds' | 'packs';
              setResourceType(nextType);
              setCategory('');
              void search(1, sort, days, false, nextType, '');
            }}
            options={[
              ['worlds', t('世界')],
              ['packs', t('资源包')],
            ]}
          />
        )}
        <LabeledSelect
          className="workshop-category-filter"
          label={categoryLabel}
          value={category}
          onChange={value => { setCategory(value); void search(1, sort, days, false, resourceType, value); }}
          options={[['', t('全部内容')], ...categoryOptions]}
        />
        {appId === 1281930 && (
          <>
            <LabeledSelect
              className="workshop-category-filter"
              label={t('tModLoader 版本')}
              value={version}
              onChange={value => { setVersion(value); void search(1, sort, days, false, resourceType, category, value); }}
              options={[['', t('全部版本')], ...TML_VERSIONS.map((item) => [item, item] as const)]}
            />
            <LabeledSelect
              className="workshop-category-filter"
              label={t('模组语言')}
              value={language}
              onChange={value => { setLanguage(value); void search(1, sort, days, false, resourceType, category, version, value); }}
              options={[['', t('全部语言')], ...TML_LANGUAGES.map((item) => [item, item] as const)]}
            />
          </>
        )}
      </div>
    </>
  );

  return (
    <section className="workshop-pinned-catalog" aria-label={title}>
      <header className="workshop-pinned-header">
        <div className="workshop-pinned-top">
          <h2>{title} <small role="status">{detail ? t('找到 {count} 个项目', { count: 1 }) : result ? t('找到 {count} 个项目', { count: result.total.toLocaleString(locale) }) : loading ? t('正在读取…') : ''}</small></h2>
          <span className="workshop-app-id">{t('工坊编号')} {appId}</span>
          <div className="workshop-search-actions">
          <form className="workshop-unified-search" onSubmit={(event) => {
            event.preventDefault();
            const term = query.trim();
            if (/^[0-9]{1,20}$/.test(term)) void lookup(term);
            else void search();
          }}>
            <input type="search" aria-label={t('搜索名称或项目编号')} placeholder={t('搜索名称或项目编号')} value={query} onChange={event => setQuery(event.target.value)} />
            <Button type="submit" disabled={isLoading} aria-label={t('搜索工坊')}><Icon name="search" /></Button>
          </form>
          <Button className="workshop-filters-toggle" aria-controls={filtersId} aria-expanded={filtersOpen}
            aria-label={t(filtersOpen ? '收起筛选' : '展开筛选')} title={t(filtersOpen ? '收起筛选' : '展开筛选')}
            onClick={() => setFiltersOpen(open => !open)}>
            <Icon name="sliders" />
            <Icon name="chevron" />
          </Button>
          </div>
        </div>
        <div className="catalog-fold" id={filtersId} data-open={filtersOpen} inert={!filtersOpen} aria-hidden={!filtersOpen}>
          <div className="catalog-fold-clip">{filters}</div>
        </div>
      </header>
      <section className="resource-browser-results" aria-label={title}>
      {failureMessage && (!result || detail) && (
        <div className="resource-catalog-error" role="alert">
          {failureMessage}
        </div>
      )}
      {loading && (
        <div className="resource-loading" role="status">
          <span />
          {t('正在读取 Steam 创意工坊…')}
        </div>
      )}
      {detail && !loading && (
        <article ref={detailCard} className="resource-catalog-card resource-workshop-card">
          <span className="resource-cover">
            <WorkshopPreview item={detail} />
          </span>
          <div className="resource-card-copy">
            <span className="resource-provider">
              {detail.appId === 1281930 ? 'tModLoader' : 'Terraria'} Workshop
            </span>
            <h3>{detail.title || t('工坊项目 {id}', { id: detail.id })}</h3>
            <p>
              {t('创作者：{creator} · 项目编号 {id}', {
                creator: detail.creator || t('未知'),
                id: detail.id,
              })}
            </p>
            <p className="resource-workshop-description">
              {detail.description?.slice(0, 2400) || t('此项目未提供简介。')}
            </p>
            <div className="resource-card-meta">
              <strong>★ {detail.votesUp.toLocaleString(locale)}</strong>
              <span>
                {t('{count} 人订阅', { count: detail.subscriptions.toLocaleString(locale) })}
              </span>
              {detail.tags.map((tag) => (
                <Badge key={tag}>{tag}</Badge>
              ))}
            </div>
            {detail.appId === 1281930 && (
              <details className="download-mod-dependencies">
                <summary>{t('查看工坊依赖')}</summary>
                {dependencyNames.length === 0 && dependencyIds.length === 0 && (
                  <p>{t('工坊未列出依赖。')}</p>
                )}
                <ul className="mod-dependency-list">
                  {dependencyNames.map((name) => {
                    const local = nativeState?.mods.find((mod) => mod.id === name && !mod.error);
                    return (
                      <li key={name}>
                        <strong>{local?.title || name}</strong>
                        <Badge>{t(local ? '已安装' : '未安装')}</Badge>
                      </li>
                    );
                  })}
                </ul>
                {dependencyIds.length > 0 && (
                  <div className="resource-pack-actions">
                    {dependencyIds.map((id) => (
                      <Button
                        key={id}
                        onClick={() =>
                          void nativeRequest('openExternal', {
                            url: `https://steamcommunity.com/sharedfiles/filedetails/?id=${id}`,
                          }).catch((error: Error) => notify(t(error.message)))
                        }
                      >
                        {t('工坊项目 {id}', { id })}
                      </Button>
                    ))}
                  </div>
                )}
              </details>
            )}
          </div>
          <div className="resource-pack-actions workshop-detail-actions">
            {result && (
              <Button
                onClick={() => {
                  generation.current++;
                  setDetail(null);
                  setFailure(undefined);
                }}
              >
                {t('返回列表')}
              </Button>
            )}
            <Button
              onClick={() =>
                void nativeRequest('openExternal', {
                  url: `https://steamcommunity.com/sharedfiles/filedetails/?id=${detail.id}`,
                }).catch((error: Error) => notify(t(error.message)))
              }
            >
              {t('查看 Steam 页面')}
            </Button>
            <WorkshopDownloadButton {...detail} title={detail.title || detail.id} />
          </div>
        </article>
      )}
      {!detail && !loading && result && (
        <div className="workshop-results-grid">
          <ItemGrid items={hasMore ? result.items.slice(0, result.items.length - result.items.length % WORKSHOP_COLUMNS) : result.items} minWidth={230} columns={WORKSHOP_COLUMNS}>
            {(item) => {
              const name = item.title || t('工坊项目 {id}', { id: item.id });
              return (
                <div className="workshop-result" key={`${item.appId}:${item.id}`}>
                  <button
                    className="workshop-item"
                    onClick={() => void openDetail(item)}
                    disabled={loadingMore}
                  >
                    <span className="workshop-item-image">
                      <WorkshopPreview item={item} />
                    </span>
                    <span className="workshop-item-copy">
                      <strong>{name}</strong>
                      {item.tags.length > 0 && (
                        <span className="workshop-item-tags">{item.tags.slice(0, 3).join(' · ')}</span>
                      )}
                      <span>
                        ★ {item.votesUp.toLocaleString(locale)}　
                        {t('{count} 人订阅', {
                          count: item.subscriptions.toLocaleString(locale),
                        })}
                      </span>
                    </span>
                  </button>
                  {item.appId === 1281930 && (
                    <WorkshopDownloadButton {...item} title={name} compact disabled={isLoading} />
                  )}
                </div>
              );
            }}
          </ItemGrid>
          {result.items.length === 0 && (
            <EmptyState
              symbol="search"
              title={t('没有找到项目')}
              description={t('试试其他关键词或分类。')}
            />
          )}
          {failureMessage && (
            <div className="resource-catalog-error" role="alert">
              {failureMessage}
            </div>
          )}
          {result.items.length > 0 && hasMore && (
            <Button
              className="resource-load-more"
              disabled={isLoading}
              onClick={() => void search(page + 1)}
            >
              {t(loadingMore ? '正在加载…' : '加载更多')}
            </Button>
          )}
        </div>
      )}
      {failureMessage && !detail && !result && !loading && (
        <Button disabled={isLoading} onClick={() => void search()}>{t('重试')}</Button>
      )}
      <div className="resource-browser-note">
        <Icon name="info" />
        <p>
          {t(
            '模组、世界与资源包会先下载到暂存区，再按工坊内容类型校验并安装。匿名访问受 Steam 项目权限限制。',
          )}
        </p>
      </div>
    </section>
    </section>
  );
}
