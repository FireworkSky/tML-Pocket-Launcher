import { ItemGlyph, type GlyphName } from './interface-preview';
import type { ControlArtworkMap } from './control-artwork';

export type ElementPosition = { CenterX: number; CenterY: number; Scale: number };
export type InventoryPart = {
  id: string;
  label: string;
  number?: string | number;
  x: number;
  y: number;
  w: number;
  h: number;
  tint?: string;
  frame: string;
  slot?: boolean;
  icon?: string;
  item?: GlyphName;
  caption?: string;
};

const samples: GlyphName[] = [
  'sword',
  'pick',
  'torch',
  'wood',
  'potion',
  'arrow',
  'coin',
  'shield',
];

// Coordinates are local to the runtime region. InventoryActions spans the entire safe width.
export function inventoryParts(
  group: string,
  page: string,
  safeWidth: number,
  horizontal: boolean,
  categories: boolean,
) {
  const parts: InventoryPart[] = [];
  function slot(
    id: string,
    label: string,
    number: number | string | undefined,
    x: number,
    y: number,
    size: number,
    frame: string,
    icon?: string,
    item?: GlyphName,
  ) {
    parts.push({ id, label, number, x, y, w: size, h: size, frame, icon, item, slot: true });
  }
  function button(
    id: string,
    label: string,
    x: number,
    y: number,
    size: number,
    icon?: string,
    frame = 'Tool',
    caption?: string,
    w = size,
    h = size,
  ) {
    parts.push({ id, label, x, y, w, h, frame, icon, caption });
  }
  switch (group) {
    case 'InventoryItems':
      for (let i = 0; i < 50; i++) {
        const col = horizontal ? i % 10 : Math.floor(i / 5);
        const row = horizontal ? Math.floor(i / 10) : i % 5;
        slot(
          'Inventory' + i,
          '背包格 {number}',
          i + 1,
          col * 50,
          row * 50,
          48,
          i === 0 ? 'SlotSelected' : i < 5 ? 'SlotOccupied' : 'Slot',
          undefined,
          i < 5 ? samples[i] : undefined,
        );
      }
      break;
    case 'CoinAmmo':
      for (let i = 0; i < 8; i++)
        slot(
          'CoinAmmo' + (i + 50),
          i < 4 ? '钱币格 {number}' : '弹药格 {number}',
          (i % 4) + 1,
          i < 4 ? 0 : 46,
          (i % 4) * 50,
          44,
          'Slot',
          i < 4 ? 'EmptyCoin' : 'EmptyAmmo',
        );
      break;
    case 'Equipment':
      for (let col = 0; col < 8; col++) {
        for (let row = 0; row < 5; row++) {
          const icon = [0, 2, 5].includes(col)
            ? 'EmptyDye'
            : col === 1
              ? ['EmptyPet', 'EmptyLightPet', 'EmptyMinecart', 'EmptyMount', 'EmptyGrapple'][row]
              : col === 6 && row < 3
                ? ['EmptyVanityHead', 'EmptyVanityBody', 'EmptyVanityLegs'][row]
                : col === 7 && row < 3
                  ? ['EmptyHead', 'EmptyBody', 'EmptyLegs'][row]
                  : col === 3 || col === 6
                    ? 'EmptyVanityAccessory'
                    : 'EmptyAccessory';
          slot(
            'Gear' + col + '_' + row,
            '装备格 {number}',
            col + 1 + ' · ' + (row + 1),
            8 + col * 50,
            4 + row * 50,
            48,
            [1, 4, 7].includes(col) ? 'SlotGreen' : 'SlotTeal',
            icon,
          );
        }
      }
      button('ModEquipment', '装备分页', 36, 260, 44, 'Grid');
      button('Loadout', '装备配置', 86, 260, 44, 'Loadout', 'SlotGreen');
      button('Defense', '防御', 136, 260, 44, 'Defense', '');
      break;
    case 'InventoryActions':
      ['Bag', 'House', 'Pvp'].forEach((icon, i) => {
        const active = page === 'Housing' ? 1 : page === 'Pvp' ? 2 : 0;
        button(
          'LeftTab' + i,
          ['背包', '住房', '队伍与 PvP'][i],
          0,
          i * 50,
          50,
          icon,
          active === i ? 'TabSelected' : 'Slot',
        );
      });
      if (!['Shop', 'Reforge', 'Guide'].includes(page))
        (page === 'Container' ? ['Craft', 'Equipment', 'Bag'] : ['Craft', 'Equipment']).forEach(
          (icon, i) =>
            button(
              'RightTab' + i,
              ['制作', '装备', '容器'][i],
              safeWidth - 50,
              i * 50,
              50,
              icon,
              ['Crafting', 'Equipment', 'Container'][i] === page ? 'TabSelected' : 'Slot',
            ),
        );
      if (page === 'InventoryTools')
        ['Ruler', 'BlockSwapOn', 'QuickStackNearby'].forEach((icon, i) =>
          button(
            'InventoryTool' + i,
            ['标尺', '开启方块替换', '堆叠到附近容器'][i],
            408 + 50 * i,
            208,
            44,
            icon,
          ),
        );
      if (page === 'InfoToggles')
        for (let i = 0; i < 13; i++) {
          const isNext = i === 12;
          parts.push({
            id: isNext ? 'InfoNext' : 'InfoToggle' + i,
            label: isNext ? '下一页' : '信息按钮 {number}',
            number: i + 1,
            x: safeWidth - 54 - (12 - i) * 30 - 28,
            y: 314,
            w: 28,
            h: 28,
            caption: isNext ? '›' : String(i + 1),
            frame: 'Tool',
          });
        }
      if (page === 'Housing' || page === 'Pvp') break;
      if (page === 'Shop') button('ShopSell', '出售', 8, 260, 62, undefined, 'SlotShop', '出售');
      else button('SelectedAction', '所选物品操作', 8, 260, 62, undefined, 'SlotPurple', '使用');
      for (const [index, icon, label] of [
        [1, 'Favorite', '收藏'],
        [2, 'Split', '拆分堆叠'],
        [3, 'Settings', '设置'],
        [6, 'Sort', '整理'],
        [7, 'QuickStackNearby', '堆叠到附近容器'],
        [8, 'InventorySort', '整理工具'],
      ] as const)
        button(
          'LeftAction' + index,
          label,
          26 + index * 52,
          260,
          44,
          icon,
          [1, 6].includes(index) ? 'Slot' : [3, 7].includes(index) ? 'SlotPink' : 'Tool',
        );
      slot('Trash', '垃圾桶', undefined, 512, 260, 44, 'Tool', 'Trash');
      break;
    case 'Crafting':
      for (let i = 0; i < 40; i++)
        slot(
          'Recipe' + i,
          '配方格 {number}',
          i + 1,
          358 - Math.floor(i / 5) * 50,
          4 + (i % 5) * 50,
          48,
          i === 0 ? 'SlotSelected' : i < 9 ? 'SlotPurple' : 'Slot',
          undefined,
          i < 9 ? samples[i % 8] : undefined,
        );
      if (categories)
        for (let i = 0; i < 12; i++) {
          button(
            'CraftCategory' + i,
            '制作分类 {number}',
            10 + (i % 3) * 50,
            54 + Math.floor(i / 3) * 50,
            46,
            'Category' + i,
          );
          parts[parts.length - 1].number = i + 1;
        }
      if (page === 'Guide') {
        button('GuideClose', '关闭向导对话', 410, 0, 50, undefined, 'Tool', '×');
        button('GuideMode', '向导制作查询', 166, 354, 36, undefined, 'Tool', '向导制作查询', 218);
      }
      button('CraftClearSearch', '清除搜索', 340, 260, 44, undefined, 'Tool', '×');
      button('CraftFilter', '制作分类', 36, 260, 44, 'Category9');
      button('CraftSearch', '搜索', 86, 260, 44, 'Search');
      button('CraftAction', '制作', 394, 260, 62, 'Craft', 'SlotPurple');
      button('CraftPrevious', '上一页', 36, 312, 44, undefined, 'Tool', '‹', 44, 32);
      button('CraftNext', '下一页', 186, 312, 44, undefined, 'Tool', '›', 44, 32);
      break;
    case 'Housing':
      for (let i = 0; i < 50; i++)
        slot(
          'Housing' + i,
          '住房格 {number}',
          i + 1,
          Math.floor(i / 5) * 50,
          (i % 5) * 50,
          48,
          'Slot',
          undefined,
          i === 0 ? 'bag' : i < 8 ? 'head' : undefined,
        );
      button('HousingPrevious', '上一页', 76, 256, 44, undefined, 'Tool', '‹');
      button('HousingNext', '下一页', 180, 256, 44, undefined, 'Tool', '›');
      break;
    case 'Pvp':
      button('PvpToggle', '切换 PvP', 0, 0, 54, 'Pvp', 'Slot', undefined, 54, 60);
      ['#c0c1c7', '#ed7175', '#70b096', '#7aaee8', '#e5ce73', '#c780d5'].forEach((tint, i) =>
        parts.push({
          id: 'Team' + i,
          label: '队伍 {number}',
          number: i,
          x: 86 + (i % 3) * 56,
          y: Math.floor(i / 3) * 56,
          w: 48,
          h: 48,
          frame: '',
          tint,
        }),
      );
      break;
    case 'Reforge':
      slot('ReforgeSlot', '重铸物品格', undefined, 222, 62, 62, 'Slot', undefined, 'sword');
      button('ReforgeAction', '重铸', 54, 62, 62, undefined, 'Tool', '重铸', 128);
      button('ReforgeClose', '关闭重铸', 324, 0, 50, undefined, 'Tool', '×');
      break;
    case 'StackSplit':
      slot('SplitInput', '拆分来源格', undefined, 4, 8, 44, 'Slot', undefined, 'wood');
      slot('SplitOutput', '拆分目标格', undefined, 210, 8, 44, 'Slot', undefined, 'wood');
      parts.push({
        id: 'SplitTrack',
        label: '滑轨',
        x: 58,
        y: 25,
        w: 142,
        h: 12,
        frame: 'SliderTrack',
        slot: true,
      });
      break;
    case 'Container':
      for (let i = 0; i < 40; i++)
        slot(
          'Container' + i,
          '容器格 {number}',
          i + 1,
          (i % 10) * 50,
          36 + Math.floor(i / 10) * 50,
          48,
          'Slot',
          undefined,
          i < 5 ? samples[i] : undefined,
        );
      ['Loot', 'Deposit', 'QuickStack', 'Restock', 'Sort'].forEach((icon, i) =>
        button(
          'ContainerAction' + i,
          ['全部取出', '全部存入', '快速堆叠', '补充堆叠', '整理'][i],
          454 - i * 50,
          260,
          44,
          icon,
        ),
      );
      button('ContainerClose', '关闭容器', 504, 260, 44, undefined, 'Tool', '×');
      button('ContainerOption', '重命名', 108, 260, 44, undefined, 'Tool', '重命名', 90);
      break;
    case 'Shop':
      for (let i = 0; i < 40; i++)
        slot(
          'ShopSlot' + i,
          '商店格 {number}',
          i + 1,
          350 - (i % 8) * 50,
          4 + Math.floor(i / 8) * 50,
          48,
          'SlotShop',
          undefined,
          i < 11 ? samples[i % 8] : undefined,
        );
      button('ShopClose', '关闭商店', 402, 0, 50, undefined, 'SlotShop', '×');
      button('ShopBuy', '购买', 386, 260, 62, undefined, 'SlotShop', '购买');
      break;
  }
  return parts;
}

// Context that moves with the parent region, independently of the editable children.
export function InventoryContextArt({
  group,
  page,
  categories,
  textures,
  translate,
  width,
}: {
  group: string;
  page: string;
  categories: boolean;
  textures: ControlArtworkMap;
  translate: (text: string) => string;
  width: number;
}) {
  function caption(x: number, y: number, text: string) {
    return (
      <text
        className="interface-caption"
        x={x}
        y={y}
        fontSize="17"
        dominantBaseline="middle"
        textAnchor="middle"
      >
        {text}
      </text>
    );
  }
  function surface(x: number, y: number, w: number, h: number) {
    return (
      <image
        x={x}
        y={y}
        width={w}
        height={h}
        preserveAspectRatio="none"
        href={textures['MobileInventory/Tool']}
      />
    );
  }
  let detail;
  let w, h;
  switch (group) {
    case 'InventoryActions':
      if (page !== 'InventoryTools') return null;
      w = width;
      h = 355;
      detail = surface(404, 204, 156, 52);
      break;
    case 'Crafting':
      if (!categories) return null;
      w = 460;
      h = 400;
      detail = surface(6, 50, 154, 204);
      break;
    case 'Container':
      w = 552;
      h = 304;
      detail = caption(249, 17, translate('宝箱'));
      break;
    case 'Shop':
      w = 452;
      h = 322;
      detail = caption(77, 276, translate('价格') + ' 100%');
      break;
    case 'Reforge':
      w = 374;
      h = 186;
      detail = caption(160, 164, translate('价格') + ' 3 ' + translate('银币'));
      break;
    case 'Housing':
      w = 498;
      h = 342;
      detail = caption(249, 326, translate('选择头像后点击房间'));
      break;
    case 'StackSplit':
      w = 258;
      h = 60;
      detail = surface(0, 0, w, h);
      break;
    case 'CoinAmmo':
      w = 90;
      h = 194;
      detail = (
        <>
          {caption(22, -10, translate('钱币'))}
          {caption(68, -10, translate('弹药'))}
        </>
      );
      break;
    default:
      return null;
  }
  return (
    <svg
      className="inventory-context-art"
      viewBox={`0 0 ${w} ${h}`}
      preserveAspectRatio="none"
      aria-hidden="true"
    >
      {detail}
    </svg>
  );
}

export function InventoryPartFace({
  part,
  textures,
  replacement,
  translate,
}: {
  part: InventoryPart;
  textures: ControlArtworkMap;
  replacement?: string;
  translate: (text: string) => string;
}) {
  const custom = replacement?.startsWith('data:image/png;base64,') ? replacement : undefined;
  const frame = (part.slot && custom) || textures['MobileInventory/' + part.frame];
  const icon = (!part.slot && custom) || (part.icon && textures['MobileInventory/' + part.icon]);
  return (
    <>
      {frame && <img className="inventory-part-frame" src={frame} alt="" draggable={false} />}
      {icon && <img className="inventory-part-icon" data-fill={!!custom && !part.slot || !part.frame} src={icon} alt="" draggable={false} />}
      {part.tint && !icon && (
        <svg viewBox="0 0 44 44" aria-hidden="true">
          <path
            fill={part.tint}
            stroke="#30303d"
            strokeWidth="3"
            d="m3 6 18-5 18 5v15l-8 11-10 7-10-7-8-11Z"
          />
        </svg>
      )}
      {part.id === 'SplitTrack' && (
        <img
          className="inventory-slider-knob"
          src={textures['MobileInventory/SliderKnob']}
          alt=""
          draggable={false}
        />
      )}
      {part.item && <ItemGlyph name={part.item} />}
      {part.caption && !icon && (
        <span className="inventory-part-caption">{translate(part.caption)}</span>
      )}
    </>
  );
}
