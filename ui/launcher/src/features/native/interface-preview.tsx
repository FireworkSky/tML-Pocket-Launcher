import type { ReactNode } from 'react';
import { useTranslation } from '../../i18n';
import type { ControlArtworkMap } from './control-artwork';
import './interface-preview.css';

export type InterfaceStyle = 'calamity' | 'player';
export type PreviewScene = 'outside' | 'inventory' | 'title';
export const scenes: Record<PreviewScene, string> = {
  outside: '背包外',
  inventory: '背包内',
  title: '游戏主界面',
};
export const inventoryPages: Record<string, string> = {
  Equipment: '装备区',
  Crafting: '制作区',
  Housing: '住房',
  Pvp: '队伍与 PvP',
  Container: '容器',
  Shop: '商店',
  Reforge: '重铸',
  StackSplit: '拆分堆叠',
  InventoryTools: '整理工具',
  InfoToggles: '信息饰品',
  Guide: '向导制作查询',
};
export const titleEntries = [
  ['TitleSinglePlayer', '单人游戏'],
  ['TitleMultiplayer', '多人游戏'],
  ['TitleAchievements', '成就'],
  ['TitleWorkshop', '创意工坊'],
  ['TitleSettings', '设置'],
  ['TitleCredits', '制作人员'],
  ['TitleExit', '退出游戏'],
].map(([id, label], index) => ({ id, label, x: 450, y: 158 + 42 * index, w: 380, h: 38 }));
export const menuEntries = [
  { id: 'CharacterSelect', label: '选择角色', x: 366, y: 24, w: 548, h: 518, scene: 'title' },
  { id: 'WorldSelect', label: '选择世界', x: 366, y: 24, w: 548, h: 518, scene: 'title' },
  {
    id: 'MultiplayerBrowser',
    label: '多人游戏大厅',
    x: 366,
    y: 24,
    w: 548,
    h: 548,
    scene: 'title',
  },
  { id: 'CharacterCreate', label: '创建角色', x: 366, y: 146, w: 548, h: 348, scene: 'title' },
  { id: 'WorldCreate', label: '创建世界', x: 366, y: 110, w: 548, h: 398, scene: 'title' },
  { id: 'SettingsMenu', label: '设置菜单', x: 372, y: 30, w: 536, h: 508, scene: 'title' },
  { id: 'PauseMenu', label: '暂停菜单', x: 472, y: 70, w: 336, h: 408, scene: 'outside' },
  { id: 'NpcDialog', label: 'NPC 对话', x: 365, y: 136, w: 550, h: 184, scene: 'outside' },
];
const hud = [
  'Hotbar',
  'Life',
  'Mana',
  'Buffs',
  'Minimap',
  'InfoDisplays',
  'PerformanceHud',
  'Chat',
  'Emotes',
];
export function visibleRegion(
  id: string,
  scene: PreviewScene,
  page: string,
  overlay: string,
  titlePage: string,
) {
  if (id.startsWith('Title')) return scene === 'title' && titlePage === 'main';
  const menu = menuEntries.find((entry) => entry.id === id);
  if (menu) return scene === menu.scene && id === (scene === 'title' ? titlePage : overlay);
  if (hud.includes(id)) {
    if (scene !== 'outside' || overlay === 'PauseMenu') return false;
    if (id === 'PerformanceHud') return overlay === 'none';
    return (
      !['Chat', 'Emotes'].includes(id) || overlay === id || (id === 'Chat' && overlay === 'Emotes')
    );
  }
  if (scene !== 'inventory') return false;
  const leftPage = page === 'Housing' || page === 'Pvp';
  if (id === 'InventoryItems' || id === 'CoinAmmo') return !leftPage;
  if (id === 'InventoryActions') return true;
  if (id === 'CalamityDifficulty') return page === 'Equipment';
  if (id === 'Crafting' && page === 'Guide') return true;
  return id === page || (id === 'Equipment' && (leftPage || ['StackSplit', 'InventoryTools', 'InfoToggles'].includes(page)));
}

// Representative item silhouettes for profiles viewed without installed game textures.
const glyphs = {
  sword: ['#cad9dd', 'M19 2h3v4L10 18l-2-2 11-14ZM5 13l7 7-2 2-3-3-4 4-2-2 4-4-2-2Z'],
  pick: ['#b4c1cf', 'M4 4h8l5 3 4 6-7-3-8 12-3-2L12 8Z'],
  torch: ['#f6ac41', 'm12 1 4 5 1 5-3 4-1 8h-4l1-9-4-4 2-7 2 4Z'],
  wood: ['#bc8550', 'm2 14 13-12 7 4-1 7L8 23l-6-3Zm4 2 3 3 1-2-3-3Z'],
  potion: ['#e57077', 'M9 2h7v3h-1v5l5 6v5l-3 2H7l-3-3v-5l6-6V5H9Z'],
  coin: ['#edc855', 'M7 2h10l4 5v10l-4 5H7l-4-5V7Zm3 4v12h3V6Z'],
  heart: ['#f16b73', 'M1 5h3V3h5l3 4 3-4h5v2h3v7L12 23 1 12Z'],
  star: ['#78a7f7', 'm12 1 3 7 8 1-6 6 1 8-6-4-7 4 1-8-6-6 9-1Z'],
  head: ['#d9ae78', 'M4 7 8 2h10l3 5v6h-2v5l-4 4H9l-4-4v-5H3V8Zm4 3v3h2v-3Zm7 0v3h2v-3Z'],
  shield: ['#82c7ae', 'm12 1 9 4v9l-4 6-5 3-5-3-4-6V5Z'],
  arrow: ['#b5d79b', 'M18 2h4v7l-3-1-9 10v3H6l-3 2 1-4-2-2h4L17 6Z'],
  face: [
    '#e8c36a',
    'M7 2h10l5 5v10l-5 5H7l-5-5V7Zm0 6v3h2V8Zm8 0v3h2V8ZM7 14l3 3h4l3-3h-2l-2 1h-2l-2-1Z',
  ],
  bag: ['#b68863', 'M7 2h10v4h3l2 5v11H2V11l2-5h3Zm3 2v3h4V4Zm-4 9v6h12v-6Z'],
  helmet: ['#a4b4c8', 'm2 10 5-7h9l6 7v10h-7v-6H9v6H2Z'],
} as const;
export type GlyphName = keyof typeof glyphs;
const items: GlyphName[] = ['sword', 'pick', 'torch', 'wood', 'potion', 'arrow', 'coin', 'shield'];
export function ItemGlyph({
  name,
  x = 0,
  y = 0,
  size = 24,
}: {
  name: GlyphName;
  x?: number;
  y?: number;
  size?: number;
}) {
  const [color, path] = glyphs[name];
  return (
    <svg x={x} y={y} width={size} height={size} viewBox="0 0 24 24" aria-hidden="true">
      <path
        d={path}
        fill={color}
        fillRule="evenodd"
        stroke="#252834"
        strokeWidth=".9"
        strokeLinejoin="round"
      />
    </svg>
  );
}
const repeat = (count: number, draw: (index: number) => ReactNode) =>
  Array.from({ length: count }, (_, i) => draw(i));
const frame = (w: number, h: number, children: ReactNode) => (
  <svg
    className="interface-scene-art"
    viewBox={`0 0 ${w} ${h}`}
    preserveAspectRatio="none"
    aria-hidden="true"
  >
    {children}
  </svg>
);
const panel = (x: number, y: number, w: number, h: number, active = false) => (
  <rect
    className={active ? 'interface-selected-frame' : 'interface-frame'}
    x={x + 1}
    y={y + 1}
    width={w - 2}
    height={h - 2}
    rx={3}
  />
);
const caption = (x: number, y: number, value: string, size = 18) => (
  <text
    x={x}
    y={y}
    className="interface-caption"
    fontSize={size}
    dominantBaseline="central"
    textAnchor="middle"
  >
    {value}
  </text>
);

function MenuPanel({ menu }: { menu: (typeof menuEntries)[number] }) {
  const { t } = useTranslation();
  const { id, w, h } = menu;
  const button = (
    x: number,
    y: number,
    width: number,
    height: number,
    label: string,
    active = false,
  ) => (
    <g key={x + ',' + y}>
      {panel(x, y, width, height, active)}
      {caption(x + width / 2, y + height / 2, t(label))}
    </g>
  );
  const header = button((w - 280) / 2, 0, 280, 44, menu.label, true);
  const back = button(13, h - 58, 162, 46, '返回');
  let content: ReactNode;
  switch (id) {
    case 'PauseMenu':
      content = ['继续游戏', '游戏控制', '设置', '成就', '怪物图鉴', '保存并退出'].map((label, i) =>
        button(12, 40 + i * 60, 312, 54, label),
      );
      break;
    case 'NpcDialog':
      content = (
        <>
          <ItemGlyph name="head" x={18} y={54} size={62} />
          {caption(276, 75, t('欢迎来到泰拉瑞亚。'))}
          {button(18, 131, 134, 40, '帮助')}
          {button(164, 131, 134, 40, '制作')}
          {button(395, 131, 134, 40, '关闭')}
        </>
      );
      break;
    case 'CharacterSelect':
    case 'WorldSelect':
      content = (
        <>
          {panel(13, 52, 522, 148)}
          <ItemGlyph x={26} y={68} size={62} name={id === 'CharacterSelect' ? 'head' : 'wood'} />
          {caption(210, 85, id === 'CharacterSelect' ? 'Terrarian' : 'Terraria')}
          {caption(210, 119, id === 'CharacterSelect' ? '100 ♥    20 ★' : t('经典世界'))}
          {button(339, 146, 186, 44, '开始游戏', true)}
          {back}
          {button(349, h - 58, 186, 46, '新建')}
        </>
      );
      break;
    case 'MultiplayerBrowser':
      content = (
        <>
          {button(100, 52, 174, 46, '加入', true)}
          {button(274, 52, 174, 46, '创建主机')}
          {button(3, 118, 542, 44, '本地服务器')}
          {button(3, 222, 542, 44, '远程服务器')}
          {button(13, 460, 184, 46, '返回')}
          {button(349, 460, 186, 46, '添加服务器')}
        </>
      );
      break;
    case 'CharacterCreate':
    case 'WorldCreate': {
      const character = id === 'CharacterCreate';
      content = (
        <>
          {character ? (
            repeat(8, (i) => (
              <g key={i}>
                {panel(18 + i * 64, 52, 62, 46, i === 0)}
                <ItemGlyph x={34 + i * 64} y={58} size={32} name={i < 4 ? 'head' : 'helmet'} />
              </g>
            ))
          ) : (
            <>
              {button(102, 52, 170, 44, '常规', true)}
              {button(274, 52, 170, 44, '种子')}
            </>
          )}
          {panel(13, 118, 151, 153)}
          <ItemGlyph name={character ? 'head' : 'wood'} x={52} y={153} size={76} />
          {(character ? ['角色名称', '难度'] : ['世界大小', '难度', '邪恶类型']).map((label, i) =>
            button(176, 118 + i * 53, 358, 46, label),
          )}
          {!character && button(13, 275, 520, 46, '世界名称')}
          {back}
          {button(190, h - 58, 168, 46, '随机')}
          {button(367, h - 58, 168, 46, '创建', true)}
        </>
      );
      break;
    }
    case 'SettingsMenu':
      content = (
        <>
          {repeat(8, (i) => (
            <g key={i}>
              {panel(20 + i * 62, 52, 60, 46, i === 0)}
              <ItemGlyph name={items[i]} x={33 + i * 62} y={59} size={32} />
            </g>
          ))}
          {['游戏控制', '界面', '视频', '音量'].map((label, i) =>
            button(12, 112 + i * 52, 502, 46, label),
          )}
          {back}
        </>
      );
      break;
  }
  return frame(
    w,
    h,
    <>
      {panel(0, 28, w, h - 28)}
      {header}
      {content}
    </>,
  );
}

export function InterfaceSceneArt({
  id,
  textures,
}: {
  id: string;
  textures: ControlArtworkMap;
}) {
  const { t } = useTranslation();
  const slot = (
    x: number,
    y: number,
    size: number,
    glyph?: GlyphName,
    texture?: string,
    selected = false,
    material = 'Slot',
  ) => {
    const bg = textures['MobileInventory/' + (selected ? 'SlotSelected' : material)];
    const image = texture && textures['MobileInventory/' + texture];
    return (
      <g key={x + ',' + y}>
        {!bg && panel(x, y, size, size, selected)}
        {bg && (
          <image
            className="interface-native-frame"
            href={bg}
            x={x}
            y={y}
            width={size}
            height={size}
          />
        )}
        {image ? (
          <image
            href={image}
            x={x + size * 0.16}
            y={y + size * 0.16}
            width={size * 0.68}
            height={size * 0.68}
          />
        ) : (
          glyph && (
            <ItemGlyph name={glyph} x={x + size * 0.18} y={y + size * 0.18} size={size * 0.64} />
          )
        )}
      </g>
    );
  };
  const title = titleEntries.find((entry) => entry.id === id);
  if (title)
    return frame(
      title.w,
      title.h,
      <>
        {panel(0, 0, title.w, title.h)}
        {caption(title.w / 2, title.h / 2, t(title.label), 24)}
      </>,
    );
  const menu = menuEntries.find((entry) => entry.id === id);
  if (menu) return <MenuPanel menu={menu} />;
  switch (id) {
    case 'PerformanceHud':
      return frame(
        230,
        36,
        <>
          {panel(0, 0, 230, 36)}
          {caption(115, 18, '60 FPS · RAM 1,024 MiB', 18)}
        </>,
      );
    case 'Life':
      return frame(
        260,
        66,
        <>
          {caption(130, 14, t('生命值') + ' 200/200')}
          {repeat(10, (i) => (
            <ItemGlyph key={i} name="heart" x={i * 26} y={28} size={25} />
          ))}
        </>,
      );
    case 'Mana':
      return frame(
        32,
        280,
        repeat(10, (i) => <ItemGlyph key={i} name="star" x={2} y={i * 28} size={26} />),
      );
    case 'Buffs':
      return frame(
        380,
        100,
        <>
          {(['shield', 'torch', 'heart'] as GlyphName[]).map((glyph, i) =>
            slot(i * 42, 0, 36, glyph),
          )}
          {['4:26', '2:18', '0:45'].map((time, i) => (
            <g key={time}>{caption(18 + i * 42, 46, time, 12)}</g>
          ))}
        </>,
      );
    case 'Minimap':
      return frame(
        160,
        160,
        <>
          {panel(0, 0, 160, 160)}
          <svg x="5" y="5" width="150" height="150" viewBox="0 0 150 150">
            <rect width="150" height="150" fill="#697f91" />
            <path
              d="M0 66 18 66 18 62 32 62 32 68 55 68 55 70 88 70 88 65 112 65 112 60 138 60 138 64 150 64V150H0Z"
              fill="#715444"
              stroke="#76a654"
              strokeWidth="3"
            />
            <path
              d="m19 91 20-7 16 8 17-4 11 15-7 17-20 8-16-3 14-9 10-12-11-7-17 2ZM106 112l16-14 20 3v12l-18 7-13 16-11-3Z"
              fill="#322f36"
            />
            <path
              d="M60 69V53h18v16M56 53l13-9 13 9"
              fill="#aa8257"
              stroke="#493e37"
              strokeWidth="2"
            />
            <circle cx="72" cy="66" r="3" fill="#ffe18a" />
          </svg>
        </>,
      );
    case 'InfoDisplays':
      return frame(
        240,
        100,
        <>
          {caption(126, 14, '7:30 AM')}
          {caption(128, 42, '240′ ' + t('地表'))}
        </>,
      );
    case 'Chat':
      return frame(
        364,
        220,
        <>
          {panel(0, 0, 364, 220)}
          {caption(100, 32, t('向导已到达。'), 17)}
          {panel(7, 167, 350, 45)}
          {caption(66, 189, t('输入消息'), 17)}
          {caption(333, 189, '➤')}
        </>,
      );
    case 'Emotes':
      return frame(
        580,
        364,
        <>
          {panel(0, 30, 580, 334)}
          {panel(90, 0, 400, 48, true)}
          {caption(290, 24, t('表情'), 24)}
          {repeat(7, (i) => slot(105 + i * 52, 57, 45, items[i]))}
          {repeat(30, (i) =>
            slot(
              18 + (i % 10) * 54,
              124 + Math.floor(i / 10) * 54,
              50,
              i % 4 === 0 ? 'face' : items[i % 8],
            ),
          )}
          {caption(103, 324, t('关闭'))}
        </>,
      );
    default:
      return null;
  }
}
