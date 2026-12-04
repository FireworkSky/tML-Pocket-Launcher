import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Button, Icon, Switch } from '../../components/ui';
import { LabeledSelect } from '../../components/form-controls';
import { useTranslation } from '../../i18n';
import { nativeRequest } from '../../native/bridge';
import { useControlArtwork, type ControlArtworkMap } from './control-artwork';
import { useLauncher } from '../../state/launcher';
import {
  componentTypes,
  ControlBindings,
  ControlTexturePicker,
  RadialPreview,
  Range,
  type ControlData,
} from './controls-properties';
import { useLayoutGesture } from './use-layout-gesture';
import { useFloatingPosition } from './use-floating-position';
import { RetainedPanel } from '../../components/retained-panel';
import { ButtonSurface } from './game-button';
type Viewport = { width: number; height: number };
type Position = { CenterX: number; CenterY: number; Scale: number };
type Control = {
  Id: string;
  Kind: number | string;
  JoystickRole?: number | string;
  Action?: number | string;
  TextureName?: string;
  CustomTexture?: string;
  Appearance?: { Data: ControlData };
  Name?: string;
  X: number;
  Y: number;
  Size: number;
  Multitouch?: boolean;
  ShowInInventory?: boolean;
  KeyboardKey?: string;
  ModKeybind?: string;
  RadialActions?: (number | string)[];
  RadialKeyboardKeys?: string[];
  RadialModKeybinds?: string[];
  Launcher?: { Data: ControlData } | null;
};
type Preset = { Name: string; Controls: Control[]; UseMobileLayoutPositions?: boolean };
export type Profile = {
  ControlLayout?: number | string;
  ActiveCustomPresetIndex?: number;
  CustomPresets?: (Preset | null)[];
  ControlScale?: number;
  Opacity?: number;
  JoystickDeadzone?: number;
  JoystickUpJumps?: boolean;
  EnablePinchZoom?: boolean;
  ShowTopButtons?: boolean;
  LeftStickOffsetX?: number;
  LeftStickOffsetY?: number;
  RightStickOffsetX?: number;
  RightStickOffsetY?: number;
  UIFontScale?: number;
  EdgePadding?: number;
  HotbarOrientation?: number | string;
  InterfaceLayout?: { FormatVersion: number; Style?: string; Regions: Record<string, Position>; InventoryTextures?: Record<string, string>; InventoryElements?: Record<string, Position>; InventoryElementTextures?: Record<string, string> };
  EnableTouchInput?: boolean;
  HideGameControls?: boolean;
  UseMobileInventory?: boolean;
};
const layoutKeys = [
  'ControlLayout',
  'ActiveCustomPresetIndex',
  'CustomPresets',
  'ControlScale',
  'LeftStickOffsetX',
  'LeftStickOffsetY',
  'RightStickOffsetX',
  'RightStickOffsetY',
  'Opacity',
  'JoystickDeadzone',
  'JoystickUpJumps',
  'EnablePinchZoom',
  'ShowTopButtons',
  'EnableTouchInput',
  'HideGameControls',
  'UIFontScale',
  'HotbarOrientation',
  'InterfaceLayout',
  'EdgePadding',
] as const satisfies readonly (keyof Profile)[];

const appearanceFields = new Set(['shape', 'polygonPoints', 'bgColor', 'textColor', 'strokeColor',
  'opacity', 'borderOpacity', 'textOpacity', 'strokeWidth', 'cornerRadius', 'stickOpacity', 'stickKnobSize']);
const defaultControlMode = 1;
const defaultControlScale = 1.8;
const gameControlScale = (profile: Profile, { width, height }: Viewport) =>
  (profile.ControlScale ?? defaultControlScale) * Math.min(width / 1920, height / 1080);

function hotbarGeometry(profile: Profile, viewport: Viewport) {
  const scale = gameControlScale(profile, viewport);
  const inset = Math.max(4, Math.trunc((profile.EdgePadding ?? 18) * scale * 0.5));
  const top = Math.max(4, Math.trunc(6 * scale));
  const side = Math.max(16, Math.trunc(38 * scale));
  const slot = Math.max(16, Math.trunc(50 * scale));
  const gap = Math.max(2, Math.trunc(3 * scale));
  const horizontal = profile.HotbarOrientation === 1 || profile.HotbarOrientation === 'Horizontal';
  const settingsY = top + (slot + gap) * (horizontal ? 1 : 4);
  return {
    inset,
    left: Math.max(inset, Math.trunc(viewport.width * 0.047)),
    top,
    side,
    slot,
    gap,
    horizontal,
    settingsY,
    width: side + (horizontal ? 10 : 2) * (slot + gap),
    height: horizontal ? settingsY - top + side : 5 * slot + 4 * gap,
  };
}

const ACTIONS = [
  'Jump',
  'Grapple',
  'Heal',
  'Mana',
  'Buff',
  'Mount',
  'SmartInteract',
  'SmartCursor',
  'AimModeToggle',
  'TargetLockToggle',
  'Interact',
  'UseItem',
  'Inventory',
  'Map',
  'MapStyle',
  'Settings',
  'Chat',
  'ZoomIn',
  'ZoomOut',
  'QuickPotions',
  'Zoom',
  'RadialMenu',
  'Unbound',
  'SwapUseInteract',
  'CycleUseProfile',
  'QuickMount',
  'AutoSelect',
  'Loadout1',
  'Loadout2',
  'Loadout3',
  'SwitchLoadout',
  'ModKeybind',
  'LauncherControl',
  'KeyboardKey',
  'ToggleGameControls',
  'MapAlphaCycle',
  'TogglePointerMode',
  'PerformanceDisplay',
  'ShowKeyboard',
  'PreviousHotbarSlot',
  'NextHotbarSlot',
  'MouseMiddle',
  'MouseLeftAndRight',
];
const ACTION_LABELS = [
  '跳跃',
  '钩爪',
  '治疗',
  '魔力',
  '增益',
  '坐骑',
  '智能互动',
  '智能光标',
  '瞄准模式',
  '锁定',
  '互动',
  '使用物品',
  '背包',
  '地图',
  '地图样式',
  '设置',
  '聊天',
  '放大',
  '缩小',
  '药水',
  '缩放',
  '轮盘',
  '无绑定',
  '使用／互动',
  '切换使用模式',
  '快速坐骑',
  '自动选择',
  '装备配置 1',
  '装备配置 2',
  '装备配置 3',
  '切换装备配置',
  '模组按键',
  '扩展控件',
  '键盘按键',
  '隐藏／显示游戏控制',
  '循环地图透明度',
  '切换触屏和鼠标',
  '性能显示',
  '弹出输入法',
  '快捷栏上一格',
  '快捷栏下一格',
  '鼠标中键',
  '鼠标左右键同按',
];
const clamp = (value: number, lower = 0, upper = 1) => Math.min(upper, Math.max(lower, value));
const enumIndex = (value: number | string | undefined, names: readonly string[]) => {
  const index = typeof value === 'number' ? value : names.indexOf(value ?? '');
  return index >= 0 && index < names.length ? index : 0;
};
const isStick = (control: Control) => control.Kind === 0 || control.Kind === 'Joystick';
const inventoryVisibleSlots = new Set([
  'Grapple', 'Jump', 'Mount', 'TargetLockToggle', 'SmartCursor', 'Interact', 'AimModeToggle',
  'UseItem', 'QuickPotions', 'Heal', 'Mana', 'Buff', 'Zoom', 'ZoomIn', 'ZoomOut',
].map((action) => `button-${action}`));

function showInInventory(control: Control, profile: Profile) {
  if (control.ShowInInventory != null) return control.ShowInInventory;
  if (isStick(control) && !control.Launcher && control.JoystickRole !== 'Grapple' && control.JoystickRole !== 2) {
    return control.Id === 'joystick-move' || control.Id === 'joystick-aim';
  }
  return inventoryVisibleSlots.has(control.Id)
    || (control.Id === 'button-Inventory' && profile.UseMobileInventory === false);
}
function modButtonKey(control: Control): string | undefined {
  if (control.Kind !== 1 && control.Kind !== 'Button') return undefined;
  const code = String(control.Launcher?.Data?.keycode ?? '');
  if (code.startsWith('TRIGGER_') && code.includes('/')) return code.slice(8);
  return control.Action === 31 || control.Action === 'ModKeybind' ? control.ModKeybind ?? '' : undefined;
}
function modButtonLabel(control: Control, t: ReturnType<typeof useTranslation>['t']) {
  const key = modButtonKey(control);
  if (key === undefined) return undefined;
  return control.Name?.trim() || key.split('/').slice(1).join('/') || key || t('模组按键');
}
const controlLabel = (control: Control, t: ReturnType<typeof useTranslation>['t']) =>
  modButtonLabel(control, t) || control.Launcher?.Data?.name || control.Name ||
  t(
    isStick(control)
      ? ['移动', '瞄准', '钩爪摇杆', '未绑定摇杆'][
          enumIndex(control.JoystickRole, ['Move', 'Aim', 'Grapple', 'Unbound'])
        ]
      : control.Kind === 2 || control.Kind === 'RadialMenu'
        ? '轮盘'
        : ACTION_LABELS[enumIndex(control.Action, ACTIONS)],
  );

const actionGlyphs = [
  '↑',
  '⌁',
  '+',
  '✦',
  '✚',
  '◈',
  '↗',
  '⌖',
  '⊕',
  '◎',
  '↗',
  '◆',
  '▤',
  '▱',
  '⌖',
  '☰',
  '···',
  '+',
  '−',
  '✚',
  '⌕',
  '◉',
];

// Match the centered sprite sizing used by DefaultControlTextures.TryDraw.
function Artwork({
  name,
  textures,
  size = 1,
  x = 0,
  y = 0,
  opacity = 1,
  fill = false,
}: {
  name?: string | null;
  textures: ControlArtworkMap;
  size?: number;
  x?: number;
  y?: number;
  opacity?: number;
  fill?: boolean;
}) {
  const image = name ? textures[name] : undefined;
  return image ? (
    <img
      className="controls-art-layer"
      src={image}
      alt=""
      style={{
        left: `${(0.5 + x) * 100}%`,
        top: `${(0.5 + y) * 100}%`,
        width: `${size * 100}%`,
        height: `${size * 100}%`,
        opacity,
        objectFit: fill ? 'fill' : 'contain',
      }}
    />
  ) : null;
}

function PotionArtwork({ textures }: { textures: ControlArtworkMap }) {
  return <>
    <Artwork name="Items/Item_28" textures={textures} size={20 / 64} y={-0.25} />
    <Artwork name="Items/Item_110" textures={textures} size={20 / 64} x={0.25} />
    <Artwork name="Items/Item_2349" textures={textures} size={20 / 64} y={0.25} />
  </>;
}

function ControlArtwork({
  control,
  mode,
  data,
  textures,
  builtIn,
  jumpHint,
}: {
  control: Control;
  mode: string;
  data?: ControlData;
  textures: ControlArtworkMap;
  builtIn: boolean;
  jumpHint: boolean;
}) {
  if (!data?.paintOverTexture && control.CustomTexture?.startsWith('data:image/png;base64,')) {
    return (
      <img className="controls-art-texture" src={control.CustomTexture} alt="" draggable={false} />
    );
  }
  // Imported launcher controls deliberately keep their own shapes and paints.
  if (data) {
    if (data.type === 'joystick') {
      return (
        <>
          <span
            className="controls-art-ral-pad"
            style={{ opacity: Number(data.opacity ?? 0.35) * 0.8 }}
          />
          <span
            className="controls-art-ral-knob"
            style={{
              width: `${Number(data.stickKnobSize ?? 0.4) * 100}%`,
              height: `${Number(data.stickKnobSize ?? 0.4) * 100}%`,
              opacity: Number(data.stickOpacity ?? 0.7),
            }}
          />
        </>
      );
    }
    const mouseGlyph = data.type === 'button' && (
      data.keycode === 'ACTION_MouseLeftAndRight' ? 'MouseLeftAndRightGlyph'
        : data.keycode === 'ACTION_MouseMiddle' || data.keycode === 'MOUSE_MIDDLE' ? 'MouseMiddleGlyph' : undefined
    );
    return (
      <>
        <Artwork name={mouseGlyph || data.nativeTexture as string | undefined} textures={textures} size={mouseGlyph ? .72 : undefined} />
        {data.type === 'button' && !mouseGlyph && <span className="controls-art-launcher-label">{data.name}</span>}
        {data.type === 'radialmenu' && !data.nativeTexture && <Icon name="sun" />}
      </>
    );
  }
  const buttonAction = ACTIONS[enumIndex(control.Action, ACTIONS)];
  if (!isStick(control) && (buttonAction === 'PreviousHotbarSlot' || buttonAction === 'NextHotbarSlot')) {
    return <>
      <Artwork name="PhoneTealCircle" textures={textures} />
      <span className="controls-art-launcher-label">{buttonAction === 'PreviousHotbarSlot' ? '<' : '>'}</span>
    </>;
  }
  const toolbarGlyph: Record<string, string> = {
    PerformanceDisplay: 'PerformanceGlyph',
    TogglePointerMode: 'DirectTouchGlyph',
    ShowKeyboard: 'KeyboardGlyph',
    MouseMiddle: 'MouseMiddleGlyph',
    MouseLeftAndRight: 'MouseLeftAndRightGlyph',
  };
  if (!isStick(control) && toolbarGlyph[buttonAction]) {
    return (
      <>
        <Artwork name="PhoneTealCircle" textures={textures} />
        <Artwork name={toolbarGlyph[buttonAction]} textures={textures} size={0.675} />
      </>
    );
  }
  const role = enumIndex(control.JoystickRole, STICK_ROLES);
  if (textures.JoystickPad && isStick(control) && role !== 2) {
    const defaultKnob = role === 0 ? 'JoystickKnob' : 'AttackAimUse';
    const selectedKnob = control.TextureName;
    const knob =
      selectedKnob &&
      selectedKnob !== defaultKnob &&
      !(role === 1 && selectedKnob === 'AttackAimOnly')
        ? selectedKnob
        : role === 0
          ? 'JoystickKnob'
          : role === 1
            ? 'AttackAimOnly'
            : 'ItemButtonFrame';
    return (
      <>
        <Artwork name="JoystickPad" textures={textures} />
        <Artwork name={knob} textures={textures} size={0.5} />
        {role === 0 && jumpHint && (
          <Artwork
            name="MoveJumpHint"
            textures={textures}
            y={-0.38}
            size={25 / (132 * control.Size)}
          />
        )}
      </>
    );
  }
  if (textures.PhoneTealCircle && (!isStick(control) || role === 2)) {
    const action =
      role === 2 && isStick(control)
        ? 1
        : control.Kind === 2 || control.Kind === 'RadialMenu'
          ? 21
          : enumIndex(control.Action, ACTIONS);
    // Keep these rules aligned with MobileControlArtwork and MobileHudArtwork.
    const defaults = [
      'Jump',
      'GrappleHook',
      'Heal',
      'Mana',
      'Buff',
      'Mount',
      'SmartCursor',
      'SmartCursor',
      'AimUseMode',
      'TargetLockOn',
      'ItemButtonFrame',
      'ItemButtonFrame',
      'BackpackIcon',
      'Map',
      'MapStyle',
      'Settings',
      'ChatBubble',
      'ZoomIn',
      'ZoomOut',
      'QuickPotions',
      'ZoomPair',
      'DirectionalArrowsOriginal',
      'ItemButtonFrame',
      'ItemButtonFrame',
      'SmartCursor',
      'Mount',
      'SmartCursor',
      'BackpackIcon',
      'BackpackIcon',
      'BackpackIcon',
      'BackpackIcon',
    ];
    const selected = control.TextureName;
    if (selected && selected !== defaults[action] && textures[selected])
      return <Artwork name={selected} textures={textures} />;
    if ([13, 14, 16].includes(action)) {
      const glyph = action === 16 ? 'HudChat' : action === 14 ? 'HudMinimapSelected' : 'HudMap';
      return (
        <>
          <span
            className="controls-art-toolbar"
            style={{ borderImageSource: textures.HudToolbar ? `url("${textures.HudToolbar}")` : undefined }}
          />
          <Artwork name={glyph} textures={textures} size={0.72} opacity={0.95} />
        </>
      );
    }
    if (action === 19)
      return (
        <>
          <Artwork name="PhoneTealCircle" textures={textures} />
          <PotionArtwork textures={textures} />
        </>
      );
    const background = [0, 7, 8, 9].includes(action)
      ? 'PhoneTealCircle'
      : [1, 5, 25].includes(action)
        ? 'PhoneGreenCircle'
        : [2, 3, 4, 6, 10, 11, 21, 22, 23].includes(action)
          ? 'PhonePurpleCircle'
          : null;
    const glyphs = [
      'PhoneJumpGlyph',
      'PhoneEmptyGrappleGlyph',
      'Items/Item_28',
      'Items/Item_110',
      'Items/Item_2349',
      'PhoneMountGlyph',
      'PhoneSmartInteractGlyph',
      'PhoneSmartCursorOnGlyph',
      'PhoneAimModeGlyph',
      'PhoneTargetGlyph',
      'PhoneInteractGlyph',
      'PhoneUseGlyph',
    ];
    const glyph =
      glyphs[action] ??
      (action === 22
        ? 'PhoneUnboundGlyph'
        : action === 23
          ? 'PhoneSwapGlyph'
          : action === 21
            ? 'PhoneRadialGlyph'
            : defaults[action]);
    return (
      <>
        <Artwork name={background} textures={textures} />
        <Artwork
          name={glyph}
          textures={textures}
          size={background ? 0.675 : builtIn && [12, 15].includes(action) ? 0.8 : 1}
        />
      </>
    );
  }
  if (isStick(control)) {
    const aim = enumIndex(control.JoystickRole, ['Move', 'Aim', 'Grapple', 'Unbound']) === 1;
    const pad = textures.JoystickPad;
    const knob = textures[aim ? 'AttackAimUse' : 'JoystickKnob'];
    return (
      <>
        <span className="controls-art-stick-ring">
          {pad && <img className="controls-art-texture" src={pad} alt="" />}
        </span>
        <span className={`controls-art-stick-knob${knob ? ' has-texture' : ''}`}>
          {knob ? <img className="controls-art-texture" src={knob} alt="" /> : aim ? '⌖' : '✥'}
        </span>
      </>
    );
  }
  if (control.Kind === 2 || control.Kind === 'RadialMenu')
    return (
      <span className="controls-art-radial">
        {textures.PhoneRadialGlyph ? (
          <img className="controls-art-texture" src={textures.PhoneRadialGlyph} alt="" />
        ) : (
          <>
            <i>↑</i>
            <i>→</i>
            <i>↓</i>
            <i>←</i>
          </>
        )}
      </span>
    );
  const action = enumIndex(control.Action, ACTIONS);
  const textureNames = [
    'PhoneJumpGlyph',
    'PhoneEmptyGrappleGlyph',
    'Heal',
    'Mana',
    'Buff',
    'PhoneMountGlyph',
    'PhoneSmartInteractGlyph',
    'PhoneSmartCursorGlyph',
    'PhoneAimModeGlyph',
    'PhoneTargetGlyph',
    'PhoneInteractGlyph',
    'PhoneUseGlyph',
    'PhoneInventoryGlyph',
    'Map',
    'MapStyle',
    'PhoneMenuGlyph',
    'Chat',
    'PhoneZoomInGlyph',
    'PhoneZoomOutGlyph',
    'QuickPotions',
    'ZoomPair',
    'PhoneRadialGlyph',
    'PhoneUnboundGlyph',
    'PhoneSwapGlyph',
    'PhoneUseProfileGlyph',
    'PhoneMountGlyph',
    'PhoneAutoSelectGlyph',
    'PhoneLoadoutGlyph',
    'PhoneLoadoutGlyph',
    'PhoneLoadoutGlyph',
    'PhoneLoadoutGlyph',
    null,
    null,
    null,
  ];
  const texture = control.TextureName || textureNames[action];
  if (texture && textures[texture])
    return (
      <img
        className="controls-art-texture controls-art-action-texture"
        src={textures[texture]}
        alt=""
      />
    );
  const symbol = mode === 'Advanced' && action === 20 ? '⌕' : (actionGlyphs[action] ?? '●');
  return <span className="controls-art-button">{symbol}</span>;
}

function FittedModLabel({ text }: { text: string }) {
  const label = useRef<SVGTextElement>(null);
  const [box, setBox] = useState('0 0 100 24');
  useLayoutEffect(() => {
    const bounds = label.current?.getBBox();
    if (bounds && bounds.width > 0 && bounds.height > 0) {
      setBox(`${bounds.x - 1} ${bounds.y - 1} ${bounds.width + 2} ${bounds.height + 2}`);
    }
  }, [text]);
  return <svg viewBox={box} aria-label={text} style={{ position: 'absolute', inset: '6%', width: '88%', height: '88%', pointerEvents: 'none' }}>
    <text ref={label} fontSize="24" fontWeight="650" fill="white" stroke="#192036" strokeWidth="1.1" paintOrder="stroke">{text}</text>
  </svg>;
}

export function ControlFace({ entry, textures, builtIn, mode, jumpHint, width, height }: {
  entry: Control; textures: ControlArtworkMap; builtIn: boolean; mode: number;
  jumpHint: boolean; width: number; height: number;
}) {
  const { t } = useTranslation();
  const data = entry.Launcher?.Data;
  const style = entry.Appearance?.Data;
  const modLabel = modButtonLabel(entry, t);
  if (modLabel !== undefined) {
    const paint = data ?? style;
    return <span className="controls-data-face">
      {entry.CustomTexture && !data?.paintOverTexture
        ? <img className="controls-art-texture" src={entry.CustomTexture} alt="" draggable={false} />
        : paint ? <ButtonSurface data={paint} width={width} height={height} />
          : <Artwork name="ItemButtonFrame" textures={textures} />}
      <FittedModLabel text={modLabel} />
    </span>;
  }
  if (style && !data && !entry.CustomTexture) {
    const action = ACTIONS[enumIndex(entry.Action, ACTIONS)];
    const rgb = (value: unknown, fallback: number) => '#' + (Number(value ?? fallback) & 0xffffff).toString(16).padStart(6, '0');
    return <span className="controls-data-face">
      <ButtonSurface data={style} width={width} height={height} />
      {isStick(entry)
        ? <span className="controls-data-knob" style={{
            width: Number(style.stickKnobSize ?? .36) * 100 + '%', background: rgb(style.bgColor, 0xff808080),
            borderColor: rgb(style.strokeColor, 0xffaaaaaa), opacity: Number(style.stickOpacity ?? .75),
          }} />
        : action === 'QuickPotions' ? <PotionArtwork textures={textures} />
        : action === 'Grapple' || action === 'Interact'
          ? <Artwork name={action === 'Grapple' ? 'PhoneEmptyGrappleGlyph' : 'PhoneInteractGlyph'} textures={textures} size={.675} />
          : <span className="controls-data-label" style={{color: rgb(style.textColor, 0xffffffff), opacity: Number(style.textOpacity ?? .9)}}>{controlLabel(entry, t)}</span>}
    </span>;
  }
  return <>
    {data?.type === 'button' && (!entry.CustomTexture || data.paintOverTexture === true) && <ButtonSurface data={data} width={width} height={height} />}
    <ControlArtwork control={entry} mode={mode === 1 ? 'Advanced' : 'Simple'} data={data}
      textures={textures} builtIn={builtIn} jumpHint={jumpHint} />
    {data?.type === 'radialmenu' && <RadialPreview data={data} />}
  </>;
}

function defaultControls(
  profile: Profile,
  mode: number,
  viewport: Viewport,
  hotbar: ReturnType<typeof hotbarGeometry>,
  hotbarPosition: Position | undefined,
): Control[] {
  const { width, height } = viewport;
  const scale = gameControlScale(profile, viewport);
  const edge = (profile.EdgePadding ?? 18) * scale * 0.5;
  const stickY = height - 104 * scale - edge;
  const left = Math.max(width * 0.19, 166 * scale + edge) + (profile.LeftStickOffsetX ?? 0);
  const right =
    width - Math.max(width * 0.145, 166 * scale + edge) + (profile.RightStickOffsetX ?? 0);
  const leftY = stickY + (profile.LeftStickOffsetY ?? 0);
  const rightY = stickY + (profile.RightStickOffsetY ?? 0);
  const button = (action: number, x: number, y: number, size = 1): Control => ({
    Id: `button-${ACTIONS[action]}`,
    Kind: 1,
    Action: action,
    X: x / width,
    Y: y / height,
    Size: size,
  });
  const near = (action: number, hand: 'left' | 'right', x: number, y: number, size?: number) =>
    button(
      action,
      (hand === 'left' ? left : right) + x * scale,
      (hand === 'left' ? leftY : rightY) + y * scale,
      size,
    );
  const hotbarButton = (action: number, y: number) => {
    const size = hotbarPosition?.Scale ?? 1;
    const halfSide = Math.floor(Math.max(1, Math.round(hotbar.side * size)) / 2);
    const x = hotbarPosition
      ? Math.round(hotbarPosition.CenterX * width - Math.floor(hotbar.width / 2) * size)
      : hotbar.left;
    const top = hotbarPosition
      ? Math.round(
          hotbarPosition.CenterY * height + (y - hotbar.top - Math.floor(hotbar.height / 2)) * size,
        )
      : y;
    return button(action, x + halfSide, top + halfSide, (hotbar.side * size) / (48 * scale));
  };
  const controls: Control[] = [
    { Id: 'joystick-move', Kind: 0, JoystickRole: 0, X: left / width, Y: leftY / height, Size: 1 },
    { Id: 'joystick-aim', Kind: 0, JoystickRole: 1, X: right / width, Y: rightY / height, Size: 1 },
    near(1, 'right', -106, -84, 32 / 24),
    near(0, 'right', 122, -84, 32 / 24),
    near(5, 'right', 126, 7),
    near(9, 'right', -104, 80),
    near(7, 'right', 104, 80),
    near(10, 'left', -106, -84, 32 / 24),
    near(8, 'left', -96, 80),
    near(11, 'right', -126, 7, 25 / 24),
    hotbarButton(12, hotbar.top),
    hotbarButton(15, hotbar.settingsY),
  ];
  if (mode === 1) {
    controls.push(near(19, 'left', 110, -84, 32 / 24), near(20, 'left', 104, 80));
  } else {
    controls.push(
      near(2, 'left', 110, -84, 32 / 24),
      near(3, 'left', 128, 7),
      near(4, 'left', 106, 80),
      near(18, 'left', 176, 80, 16 / 24),
      near(17, 'right', -176, 80, 16 / 24),
    );
  }
  const size = Math.trunc(40 * scale);
  const toolbarActions = [ACTIONS.indexOf('PerformanceDisplay'), 16, 14, 13];
  toolbarActions.forEach((action, index) => {
    if (index > 0 && profile.ShowTopButtons === false) return;
    controls.push(
      button(
        action,
        width - hotbar.inset - size * (4 - index) + Math.floor(size / 2),
        hotbar.top + Math.floor(size / 2),
        size / (48 * scale),
      ),
    );
  });
  return controls;
}

const STICK_ROLES = ['Move', 'Aim', 'Grapple', 'Unbound'];
const STICK_LABELS = ['移动', '瞄准', '钩爪', '无绑定'];
const KEY_BINDINGS: [string, string][] = [
  ['UNKNOWN', '无绑定'],
  ...ACTIONS.flatMap((action, index): [string, string][] =>
    [19, 20, 21, 22, 31, 32, 33].includes(index)
      ? []
      : [[`ACTION_${action}`, ACTION_LABELS[index]]],
  ),
  ['MOUSE_LEFT', '鼠标左键'],
  ['MOUSE_RIGHT', '鼠标右键'],
];

export function controlBounds(entry: Control, profile: Profile, customMode: boolean, viewport: Viewport) {
  const data = entry.Launcher?.Data;
  const action = enumIndex(entry.Action, ACTIONS);
  const size =
    customMode && !isStick(entry) && action === 12 ? Math.max(1, entry.Size) : entry.Size;
  const radius = (isStick(entry) ? 66 : 24) * gameControlScale(profile, viewport) * size;
  const width =
    (data ? (data.width ?? 0.16) * size * viewport.height : radius * 2) / viewport.width;
  const height = data ? (data.height ?? 0.16) * size : (radius * 2) / viewport.height;
  const x = data
    ? entry.X + width / 2
    : customMode
      ? clamp(entry.X, Math.min(0.5, width / 2), Math.max(0.5, 1 - width / 2))
      : entry.X;
  const y = data
    ? entry.Y + height / 2
    : customMode
      ? clamp(entry.Y, Math.min(0.5, height / 2), Math.max(0.5, 1 - height / 2))
      : entry.Y;
  return { x, y, width, height };
}

export function previewLayout(profile: Profile, viewport: Viewport) {
  const mode = enumIndex(profile.ControlLayout ?? defaultControlMode, [
    'Simple',
    'Advanced',
    'Custom',
  ]);
  const presetIndex = clamp(profile.ActiveCustomPresetIndex ?? 0, 0, 3);
  const preset = profile.CustomPresets?.[presetIndex];
  const customControls = mode === 2 && !preset?.UseMobileLayoutPositions ? preset?.Controls : undefined;
  const builtInMode = mode === 2 ? defaultControlMode : mode;
  const hotbar = hotbarGeometry(profile, viewport);
  const savedHotbar = profile.InterfaceLayout?.FormatVersion === 1 ? profile.InterfaceLayout.Regions?.Hotbar : undefined;
  let hotbarPosition: Position | undefined;
  if (savedHotbar) {
    const maxScale = Math.min((viewport.width - 2 * hotbar.inset) / hotbar.width, (viewport.height - 8) / hotbar.height);
    const scale = clamp(savedHotbar.Scale, 0.5, clamp(maxScale, 0.5, 2));
    const insetX = Math.min(0.5, (hotbar.inset + hotbar.width * scale / 2) / viewport.width);
    const insetY = Math.min(0.5, (4 + hotbar.height * scale / 2) / viewport.height);
    hotbarPosition = { CenterX: clamp(savedHotbar.CenterX, insetX, 1 - insetX), CenterY: clamp(savedHotbar.CenterY, insetY, 1 - insetY), Scale: scale };
  }
  const positioned =
    customControls ??
    defaultControls(
      profile,
      builtInMode,
      viewport,
      hotbar,
      hotbarPosition,
    );
  const controls = mode === 2 && preset?.UseMobileLayoutPositions
    ? positioned.map((slot) => {
        const skin = preset.Controls.find((entry) => entry.Id === slot.Id);
        return skin ? { ...slot, Appearance: skin.Appearance, CustomTexture: skin.CustomTexture,
          Name: skin.Name, ShowInInventory: skin.ShowInInventory } : slot;
      })
    : positioned;
  return { mode, presetIndex, preset, customControls, builtInMode, controls };
}

export function ControlsEditor({ packId, bundledName, active, showGameBackground, onBackgroundChange, onClose }: {
  showGameBackground: boolean;
  onBackgroundChange: (show: boolean) => void;
  packId?: string;
  bundledName?: string;
  active: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { nativeState, notify } = useLauncher();
  const [profile, setProfile] = useState<Profile>();
  const controlTextures = useControlArtwork(nativeState, profile);
  const [failure, setFailure] = useState('');
  const [pending, setPending] = useState(false);
  const [selected, setSelected] = useState('');
  const [viewport, setViewport] = useState<Viewport>();
  const [showToolbar, setShowToolbar] = useState(true);
  const [grid, setGrid] = useState(true);
  const [snap, setSnap] = useState(true);
  const [zoom, setZoom] = useState(100);
  const [previewOnly, setPreviewOnly] = useState(false);
  const [panel, setPanel] = useState<'menu' | 'palette' | 'inspector' | 'selection'>();
  const [selectionPanelRight, setSelectionPanelRight] = useState(false);
  const [dock, setDock] = useState({ x: 1, y: 0.5 });
  const menuPosition = useFloatingPosition();
  const palettePosition = useFloatingPosition();
  const inspectorPosition = useFloatingPosition();
  const toolbarPosition = useFloatingPosition();
  const [confirmExit, setConfirmExit] = useState(false);
  const saved = useRef<Profile | undefined>(undefined);
  const history = useRef<{ past: Profile[]; future: Profile[] }>({ past: [], future: [] });
  const dialog = useRef<HTMLDialogElement>(null);
  const preview = useRef<HTMLDivElement>(null);
  const dockDrag = useRef<{
    id: number;
    startX: number;
    startY: number;
    width: number;
    height: number;
    moved: boolean;
  } | null>(null);
  const requestClose = () => {
    if (pending) return;
    if (profile && layoutKeys.some((key) => saved.current?.[key] !== profile[key]))
      setConfirmExit(true);
    else onClose();
  };
  const toggleMenu = () => {
    if (!profile) requestClose();
    else setPanel(panel === 'menu' ? undefined : 'menu');
  };
  useLayoutEffect(() => {
    const element = dialog.current;
    if (!element) return;
    const opener = document.activeElement;
    element.showModal();
    const measure = () => {
      const ratio = window.devicePixelRatio;
      setViewport({
        width: Math.round(element.clientWidth * ratio),
        height: Math.round(element.clientHeight * ratio),
      });
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    void nativeRequest('controls.editor', { active: true }).catch(() => {});
    return () => {
      observer.disconnect();
      element.close();
      if (opener instanceof HTMLElement && opener.isConnected)
        opener.focus({ preventScroll: true });
      void nativeRequest('controls.editor', { active: false }).catch(() => {});
    };
  }, []);

  useEffect(() => {
    let mounted = true;
    void nativeRequest<Profile>(packId ? 'controls.packs.read' : 'controls.read', { id: packId }).then(
      (value) => {
        if (!mounted) return;
        saved.current = value;
        setProfile(value);
      },
      (error: Error) => {
        if (mounted) setFailure(error.message);
      },
    );
    return () => {
      mounted = false;
    };
  }, [packId]);

  const dirty = profile && layoutKeys.some((key) => profile[key] !== saved.current?.[key]);
  const edit = (changes: Partial<Profile>) => {
    if (!profile) return;
    history.current.past = [...history.current.past.slice(-39), profile];
    history.current.future = [];
    setProfile({ ...profile, ...changes });
  };
  const traverse = (forward: boolean) => {
    if (!profile) return;
    const { past, future } = history.current;
    const next = (forward ? future : past).pop();
    if (!next) return;
    (forward ? past : future).push(profile);
    setProfile(next);
    if (panel === 'selection') setPanel(undefined);
  };

  const save = async () => {
    if (!profile || pending) return;
    setPending(true);
    setFailure('');
    try {
      if (dirty) {
        await nativeRequest(packId ? 'controls.packs.edit' : 'controls.save', {
          id: packId,
          category: 'layout',
          settings: Object.fromEntries(
            layoutKeys
              .filter((key) => profile[key] !== saved.current?.[key])
              .map((key) => [key, profile[key]]),
          ),
        });
        saved.current = profile;
      }
      onClose();
      notify(t(active ? '布局已保存，下次启动游戏时生效。' : '布局包已保存'));
    } catch (error) {
      setFailure(error instanceof Error ? error.message : '布局保存失败');
    } finally {
      setPending(false);
    }
  };

  const clearSelection = () => {
    setSelected('');
    setPanel(undefined);
  };
  const dragProps = useLayoutGesture(preview, snap, setSelected, (id, node) => {
    const bounds = node.getBoundingClientRect();
    setSelectionPanelRight(bounds.left + bounds.width / 2 < window.innerWidth / 2);
    setSelected(id);
    setPanel('selection');
  });

  const renderEditor = (profile: Profile, viewport: Viewport) => {
    const { mode, presetIndex, preset, customControls, builtInMode, controls } = previewLayout(profile, viewport);
    const control = controls.find((entry) => entry.Id === selected);
    const selectionOnly = panel === 'selection';
    const editPreset = (next: Control[] | null, name = preset?.Name) => {
      const presets = Array.from(
        { length: 4 },
        (_, index) => profile.CustomPresets?.[index] ?? null,
      );
      presets[presetIndex] = next
        ? { Name: name ?? t('预设 {number}', { number: presetIndex + 1 }), Controls: next }
        : null;
      edit({ CustomPresets: presets, ActiveCustomPresetIndex: presetIndex, ControlLayout: 2 });
    };
    const editControl = (id: string, changes: Partial<Control>) =>
      editPreset(controls.map((entry) => (entry.Id === id ? { ...entry, ...changes } : entry)));
    const newControl = (kind: number, data?: ControlData) => {
      const Id = globalThis.crypto.randomUUID();
      editPreset([
        ...controls,
        {
          Id,
          Kind: kind,
          Action: data ? 32 : 0,
          JoystickRole: data ? 3 : 0,
          X: 0.5,
          Y: 0.5,
          Size: 1,
          ...(data && { Launcher: { Data: data } }),
        },
      ]);
      setSelected(Id);
      setSelectionPanelRight(false);
      setPanel('selection');
    };
    const duplicate = () => {
      if (!control) return;
      const Id = globalThis.crypto.randomUUID();
      editPreset([
        ...controls,
        { ...control, Id, X: clamp(control.X + 0.025), Y: clamp(control.Y + 0.025) },
      ]);
      setSelected(Id);
    };
    const selectedBox = control && !previewOnly
      ? controlBounds(control, profile, !!customControls, viewport)
      : undefined;
    const savedData = control?.Launcher?.Data;
    const bounds = control && controlBounds(control, profile, !!customControls, viewport);
    const nativeBinding = (action: number | string | undefined, keyboard?: string, mod?: string) => {
      const name = ACTIONS[enumIndex(action ?? 22, ACTIONS)];
      if (name === 'KeyboardKey' && keyboard) return 'NATIVE_KEYBOARD_' + keyboard;
      if (name === 'ModKeybind' && mod) return 'TRIGGER_' + mod;
      return name === 'Unbound' ? 'UNKNOWN' : 'ACTION_' + name;
    };
    const controlData: ControlData | undefined = savedData ?? (control && bounds && {
      type: isStick(control) ? 'joystick' : enumIndex(control.Kind, ['Joystick', 'Button', 'RadialMenu']) === 2 ? 'radialmenu' : 'button',
      ...control.Appearance?.Data,
      name: control.Name ?? controlLabel(control, t),
      width: (bounds.width * viewport.width) / (viewport.height * control.Size),
      height: bounds.height / control.Size,
      shape: control.Appearance?.Data.shape ?? 'CIRCLE',
      keycode: nativeBinding(control.Action, control.KeyboardKey, control.ModKeybind),
      sectorCount: 4,
      sectors: Array.from({ length: 4 }, (_, i) => ({
        keycode: nativeBinding(control.RadialActions?.[i], control.RadialKeyboardKeys?.[i], control.RadialModKeybinds?.[i]),
        label: String(i + 1),
      })),
    });
    const updateProperties = (changes: Partial<ControlData>) => {
      if (!control || !bounds || !controlData) return;
      if (!savedData && control.Appearance && changes.name !== undefined) {
        editControl(control.Id, { Name: changes.name });
        return;
      }
      if (!savedData && control.Appearance && Object.keys(changes).every(key => appearanceFields.has(key))) {
        editControl(control.Id, { Appearance: { Data: { ...control.Appearance.Data, ...changes } }, CustomTexture: undefined });
        return;
      }
      if (!savedData && isStick(control) && changes.name !== undefined) {
        editControl(control.Id, { Name: changes.name });
        return;
      }
      const data = { ...controlData, ...changes };
      const key = String(data.keycode ?? '');
      if (!savedData && controlData.type === 'button' && changes.keycode !== undefined) {
        if (key.startsWith('NATIVE_KEYBOARD_')) {
          editControl(control.Id, { Action: 33, KeyboardKey: key.slice(16) });
          return;
        }
        if (key.startsWith('ACTION_') || key === 'UNKNOWN') {
          editControl(control.Id, { Action: key === 'UNKNOWN' ? 22 : ACTIONS.indexOf(key.slice(7)) });
          return;
        }
      }
      // Keep gesture-based actions (grapple, potion wheel, etc.) on the native input path.
      const action = key.startsWith('ACTION_') ? ACTIONS.indexOf(key.slice(7)) : -1;
      const nativeButton = data.type === 'button' && action >= 0 && !data.isToggle;
      const visualEdit = ['shape', 'polygonPoints', 'bgColor', 'textColor', 'strokeColor', 'opacity',
        'borderOpacity', 'textOpacity', 'strokeWidth', 'cornerRadius', 'name'].some(field => field in changes);
      editControl(control.Id, {
        ...(!savedData && { X: clamp(bounds.x - bounds.width / 2), Y: clamp(bounds.y - bounds.height / 2) }),
        Action: nativeButton ? action : 32,
        Launcher: { Data: { ...data, nativeButton, ...(control.CustomTexture && visualEdit && { paintOverTexture: true }) } },
      });
    };

    return (
      <div
        className="controls-editor-workspace"
        data-preview-only={previewOnly}
        data-dock-left={dock.x < 0.5}
        data-dock-top={dock.y < 0.5}
        data-toolbar={showToolbar && !previewOnly}
      >
        <div className="controls-canvas-scroll">
          <div className="controls-canvas-scale" style={{ width: `${zoom}%`, height: `${zoom}%` }}>
            <div
              className="controls-preview"
              ref={preview}
              aria-label={t('游戏控制')}
              onClick={(event) => {
                if (
                  event.target === event.currentTarget &&
                  !previewOnly &&
                  !event.currentTarget.closest('[data-manipulating="true"]')
                )
                  clearSelection();
              }}
              data-game-background={showGameBackground}
              data-grid={grid && !previewOnly}
              data-native-artwork={!!controlTextures?.JoystickPad}
            >
              {controlTextures && controls.map((entry) => {
                    const { x, y, width, height } = controlBounds(
                      entry,
                      profile,
                      !!customControls,
                      viewport,
                    );
                    const data = entry.Launcher?.Data;
                    const label = controlLabel(entry, t);
                    const circle =
                      (!data && (!entry.Appearance || entry.Appearance.Data.shape === 'CIRCLE')) ||
                      data?.shape === 'CIRCLE' ||
                      data?.type === 'joystick' ||
                      data?.type === 'radialmenu';
                    const color = (value: unknown, fallback: number) =>
                      '#' +
                      (Number(value ?? fallback) >>> 0).toString(16).padStart(8, '0').slice(-6);
                    if (previewOnly && (data?.isVisible === false || profile.HideGameControls))
                      return null;
                    return (
                      <button
                        key={entry.Id}
                        type="button"
                        aria-label={label}
                        aria-pressed={!previewOnly && entry.Id === selected}
                        disabled={pending}
                        className={`controls-preview-node controls-preview-control${isStick(entry) ? ' is-stick' : ''}`}
                        data-control-type={data?.type ?? (isStick(entry) ? 'joystick' : 'button')}
                        data-native-control={!data}
                        style={{
                          left: `${x * 100}%`,
                          top: `${y * 100}%`,
                          width: `${width * 100}%`,
                          height: `${height * 100}%`,
                          opacity:
                            data?.isVisible === false
                              ? 0.28
                              : (!previewOnly && !showGameBackground) ||
                                  (!data && [13, 14, 16].includes(enumIndex(entry.Action, ACTIONS)))
                                ? 1
                                : (profile.Opacity ?? 0.78),
                          rotate: data ? `${Number(data.rotation ?? 0)}deg` : undefined,
                          borderRadius: circle ? '50%' : Number(data?.cornerRadius ?? entry.Appearance?.Data.cornerRadius ?? 4),
                          ...(data?.type === 'button' ? {
                            background: 'transparent',
                            border: 0,
                            color: `color-mix(in srgb, ${color(data.textColor, 0xffffffff)} ${Number(data.textOpacity ?? 0.9) * 100}%, transparent)`,
                          } : entry.CustomTexture
                            ? { background: 'transparent', borderColor: 'transparent' }
                            : data && {
                                background: `color-mix(in srgb, ${color(data.bgColor, 0xff2a2a2a)} ${Number(data.opacity ?? 0.35) * 100}%, transparent)`,
                                borderColor: `color-mix(in srgb, ${color(data.strokeColor, 0xffaaaaaa)} ${Number(data.borderOpacity ?? 0.5) * 100}%, transparent)`,
                                color: `color-mix(in srgb, ${color(data.textColor, 0xffffffff)} ${Number(data.textOpacity ?? 0.9) * 100}%, transparent)`,
                              }),
                        }}
                        {...(previewOnly ? {
                          onPointerDown: (event) => event.currentTarget.setPointerCapture(event.pointerId),
                        } : dragProps({
                          id: entry.Id,
                          box: { x, y, width, height },
                          rotation: Number(data?.rotation ?? 0),
                          fitSize: (w, h) => {
                            const ratio = Math.max(w / width, h / height);
                            if (data) {
                              const baseWidth = (entry.Size * viewport.height) / viewport.width;
                              return {
                                width:
                                  baseWidth *
                                  clamp(
                                    (data.isSizeRatioLocked === false ? w : width * ratio) /
                                      baseWidth,
                                    0.005,
                                    3,
                                  ),
                                height:
                                  entry.Size *
                                  clamp(
                                    (data.isSizeRatioLocked === false ? h : height * ratio) /
                                      entry.Size,
                                    0.005,
                                    3,
                                  ),
                              };
                            }
                            const min =
                              !isStick(entry) && enumIndex(entry.Action, ACTIONS) === 12 ? 1 : 0.35;
                            const base = controlBounds(
                              { ...entry, Size: 1 },
                              profile,
                              true,
                              viewport,
                            );
                            const size = clamp(Math.max(w / base.width, h / base.height), min, 2);
                            return { width: base.width * size, height: base.height * size };
                          },
                          commit: (box, resized) => {
                            const position = {
                              X: clamp(box.x - (data ? box.width / 2 : 0)),
                              Y: clamp(box.y - (data ? box.height / 2 : 0)),
                            };
                            if (!resized) return editControl(entry.Id, position);
                            if (!data) {
                              const base = controlBounds(
                                { ...entry, Size: 1 },
                                profile,
                                true,
                                viewport,
                              );
                              return editControl(entry.Id, {
                                ...position,
                                Size: box.width / base.width,
                              });
                            }
                            editControl(entry.Id, {
                              ...position,
                              Launcher: {
                                ...entry.Launcher,
                                Data: {
                                  ...data,
                                  width:
                                    (box.width * viewport.width) / (entry.Size * viewport.height),
                                  height: box.height / entry.Size,
                                },
                              },
                            });
                          },
                        }))}
                      >
                        <ControlFace entry={entry} textures={controlTextures} builtIn={!customControls}
                          mode={builtInMode} jumpHint={profile.JoystickUpJumps !== false}
                          width={width * viewport.width} height={height * viewport.height} />
                        <span className="controls-resize-handle" aria-hidden="true" />
                      </button>
                    );
                  })}
              {selectedBox && (
                <div className="controls-selection-actions" style={{
                  left: `clamp(50px, ${selectedBox.x * 100}%, calc(100% - 50px))`,
                  top: selectedBox.y < 0.5
                    ? `min(calc(${(selectedBox.y + selectedBox.height / 2) * 100}% + 6px), calc(100% - 50px))`
                    : `max(4px, calc(${(selectedBox.y - selectedBox.height / 2) * 100}% - 50px))`,
                }}>
                  <Button symbol="copy" aria-label={t('复制控件')} title={t('复制控件')}
                    disabled={pending || controls.length >= 256} onClick={duplicate} />
                  <Button symbol="trash" aria-label={t('删除控件')} title={t('删除控件')}
                    disabled={pending} onClick={() => {
                      editPreset(controls.filter((entry) => entry.Id !== selected));
                      setSelected('');
                      if (selectionOnly) setPanel(undefined);
                    }} />
                </div>
              )}
            </div>
          </div>
        </div>
        <RetainedPanel open={panel === 'palette' && !previewOnly}>{() => (
          <section className="controls-float-panel controls-palette" style={palettePosition.style} aria-label={t('控件组件')}>
            <div className="controls-inspector-header" {...palettePosition.handle}>
              <h3>{t('添加控件')}</h3>
              <Button aria-label={t('关闭')} symbol="close" onClick={() => setPanel(undefined)} />
            </div>
            <div className="controls-palette-grid">
              <Button symbol="game" onClick={() => newControl(0)}>
                {t('游戏摇杆')}
              </Button>
              {componentTypes.map(([type, label], kind) => (
                <Button
                  key={type}
                  symbol={type === 'joystick' ? 'joystick' : type === 'radialmenu' ? 'wheel' : 'keycap'}
                  onClick={() =>
                    newControl(kind, {
                      type,
                      name: t(type === 'button' ? '跳跃' : label),
                      width: type === 'button' ? 0.12 : 0.16,
                      height: type === 'button' ? 0.12 : 0.16,
                      ...(type === 'button' && {
                        shape: 'RECTANGLE', cornerRadius: 8, opacity: 0.8, keycode: 'ACTION_Jump',
                      }),
                    })
                  }
                >
                  {t(label)}
                </Button>
              ))}
            </div>
          </section>
        )}</RetainedPanel>
        <RetainedPanel open={(panel === 'inspector' || selectionOnly) && !previewOnly}>{() => (
          <aside
            key={selectionOnly ? selected : 'inspector'}
            className="controls-float-panel controls-inspector"
            style={inspectorPosition.style}
            data-selection-side={
              selectionOnly ? (selectionPanelRight ? 'right' : 'left') : undefined
            }
            aria-label={t('属性')}
          >
            <div className="controls-inspector-header" {...inspectorPosition.handle}>
              <h3>
                {control ? controlLabel(control, t) : t('控件属性')}
              </h3>
              <Button
                aria-label={t('关闭属性')}
                title={t('关闭属性')}
                symbol="close"
                onClick={() => setPanel(undefined)}
              />
            </div>
            <fieldset disabled={pending} inert={pending}>

                  {!selectionOnly && (
                    <>
                      <LabeledSelect
                        className="controls-field"
                        label={t('布局模式')}
                        value={String(mode)}
                        onChange={(value) => edit({ ControlLayout: Number(value) })}
                        options={[
                          ['0', t('简单')],
                          ['1', t('高级')],
                          ['2', t('自定义')],
                        ]}
                      />
                      <LabeledSelect
                        className="controls-field"
                        label={t('控制预设')}
                        value={mode === 2 ? String(presetIndex) : ''}
                        onChange={(value) => {
                          setSelected('');
                          edit({
                            ActiveCustomPresetIndex: Number(value),
                            ControlLayout: 2,
                          });
                        }}
                        options={[
                          ['', t('选择预设'), true],
                          ...[0, 1, 2, 3].map((index) => {
                            const name = profile.CustomPresets?.[index]?.Name;
                            const label = name && index === 0 && name === bundledName ? t(name) : name;
                            return [String(index), label || t('预设 {number}', { number: index + 1 })] as const;
                          }),
                        ]}
                      />
                      {mode === 2 && (
                        <label className="controls-field">
                          {t('预设名称')}
                          <input
                            value={preset?.Name ?? t('预设 {number}', { number: presetIndex + 1 })}
                            maxLength={64}
                            onChange={(event) => editPreset(controls, event.target.value)}
                          />
                        </label>
                      )}
                      <LabeledSelect
                        className="controls-field"
                        label={t('选中控件')}
                        value={control?.Id ?? ''}
                        onChange={setSelected}
                        options={[
                          ['', t('选择控件')],
                          ...controls.map((entry) => [entry.Id, controlLabel(entry, t)] as const),
                        ]}
                      />
                    </>
                  )}
                  {control && (
                    <>
                      {controlData && (
                        <ControlBindings
                          key={`bindings-${control.Id}`}
                          data={controlData}
                          styledStick={!!control.Appearance && isStick(control) && !savedData}
                          actions={controlData.type === 'button' ? [
                            ...KEY_BINDINGS,
                            ...[19, 20, 31].map((i) => [`ACTION_${ACTIONS[i]}`, ACTION_LABELS[i]] as const),
                          ] : KEY_BINDINGS}
                          edit={updateProperties}
                        />
                      )}
                      <Range
                        label="单个控件大小"
                        value={control.Size}
                        min={0.35}
                        max={2}
                        step={0.05}
                        onChange={(Size) => editControl(control.Id, { Size })}
                      />
                      {modButtonKey(control) !== undefined && <label className="controls-field">
                        {t('名称')}
                        <input value={control.Name ?? ''} maxLength={64}
                          placeholder={modButtonLabel({ ...control, Name: '' }, t)}
                          onChange={(event) => editControl(control.Id, { Name: event.target.value })} />
                      </label>}
                      <ControlTexturePicker
                        key={'texture-' + control.Id}
                        preview={controlTextures && bounds && <ControlFace entry={control} textures={controlTextures}
                          builtIn={!customControls} mode={builtInMode} jumpHint={false}
                          width={bounds.width * viewport.width} height={bounds.height * viewport.height} />}
                        onChange={(CustomTexture) => editControl(control.Id, { CustomTexture, ...(savedData && { Launcher: { Data: { ...savedData, paintOverTexture: false } } }) })}
                      />
                      <Range
                        label="控件横向位置"
                        value={control.X}
                        min={0}
                        max={1}
                        step={0.01}
                        onChange={(X) => editControl(control.Id, { X })}
                      />
                      <Range
                        label="控件纵向位置"
                        value={control.Y}
                        min={0}
                        max={1}
                        step={0.01}
                        onChange={(Y) => editControl(control.Id, { Y })}
                      />
                      <label className="controls-toggle">
                        {t('允许多点触控')}
                        <Switch
                          label={t('允许多点触控')}
                          checked={control.Multitouch ?? true}
                          onChange={(Multitouch) => editControl(control.Id, { Multitouch })}
                        />
                      </label>
                      <label className="controls-toggle">
                        {t('打开背包时显示')}
                        <Switch
                          label={t('打开背包时显示')}
                          checked={showInInventory(control, profile)}
                          onChange={(ShowInInventory) => editControl(control.Id, { ShowInInventory })}
                        />
                      </label>
                      {isStick(control) && !control.Launcher && (
                        <LabeledSelect
                          className="controls-field"
                          label={t('摇杆用途')}
                          value={String(enumIndex(control.JoystickRole, STICK_ROLES))}
                          onChange={(value) =>
                            editControl(control.Id, {
                              JoystickRole: Number(value),
                              TextureName: '',
                            })
                          }
                          options={STICK_LABELS.map((label, index) => [String(index), t(label)])}
                        />
                      )}
                      {(controlData?.keycode === 'ACTION_ModKeybind' || String(controlData?.keycode).startsWith('TRIGGER_')) && (
                        <label className="controls-field">{t('模组按键标识')}
                          <input value={String(controlData?.keycode).startsWith('TRIGGER_') ? String(controlData?.keycode).slice(8) : control.ModKeybind ?? ''}
                            onChange={(event) => savedData && String(savedData.keycode).startsWith('TRIGGER_')
                              ? updateProperties({ keycode: 'TRIGGER_' + event.target.value })
                              : editControl(control.Id, { ModKeybind: event.target.value })} />
                        </label>
                      )}
                    </>
                  )}
                  {!selectionOnly && (
                    <details className="controls-details" open={!control}>
                      <summary>{t('全局触控设置')}</summary>
                      <Range
                        label="控件大小"
                        value={profile.ControlScale ?? defaultControlScale}
                        min={0.6}
                        max={1.8}
                        step={0.05}
                        onChange={(ControlScale) => edit({ ControlScale })}
                      />
                      <Range
                        label="控件透明度"
                        value={profile.Opacity ?? 0.78}
                        min={0.35}
                        max={1}
                        step={0.01}
                        onChange={(Opacity) => edit({ Opacity })}
                      />
                      {active && <Range
                        label="摇杆死区"
                        value={profile.JoystickDeadzone ?? 0.25}
                        min={0.05}
                        max={0.55}
                        step={0.05}
                        onChange={(JoystickDeadzone) => edit({ JoystickDeadzone })}
                      />}
                      {(
                        [
                          ['JoystickUpJumps', '上推跳跃', true],
                          ['EnablePinchZoom', '双指缩放', true],
                          ['ShowTopButtons', '显示顶部按钮', true],
                          ['EnableTouchInput', '启用触摸输入', true],
                          ['HideGameControls', '隐藏游戏控件', false],
                        ] as const
                      ).filter(([key]) => active || key === 'ShowTopButtons').map(([key, label, defaultValue]) => (
                        <label className="controls-toggle" key={key}>
                          {t(label)}
                          <Switch
                            label={t(label)}
                            checked={profile[key] ?? defaultValue}
                            onChange={(value) => edit({ [key]: value })}
                          />
                        </label>
                      ))}
                    </details>
                  )}
                  {!selectionOnly && mode === 2 && (
                    <Button
                      onClick={() => {
                        editPreset(null);
                        setSelected('');
                      }}
                    >
                      {t('恢复预设')}
                    </Button>
                  )}
            </fieldset>
          </aside>
        )}</RetainedPanel>
        <RetainedPanel open={panel === 'menu'}>{() => (
          <section className="controls-float-panel" style={menuPosition.style} aria-label={t('编辑菜单')}>
            <div className="controls-inspector-header" {...menuPosition.handle}>
              <h3>{t('编辑菜单')}</h3>
              <Button aria-label={t('关闭')} symbol="close" onClick={() => setPanel(undefined)} />
            </div>
            <label className="controls-toggle">
              {t('显示游戏背景')}
              <Switch checked={showGameBackground} onChange={onBackgroundChange} label={t('显示游戏背景')} />
            </label>
            <div className="controls-menu-group" role="group" aria-label={t('编辑工具')}>
              <h4>{t('编辑工具')}</h4>
              <Button
                aria-pressed={showToolbar}
                disabled={previewOnly}
                onClick={() => setShowToolbar(!showToolbar)}
              >
                {t('工具栏')}
              </Button>
              {!showToolbar && !previewOnly && (
                <>
                  <Button
                      disabled={pending || controls.length >= 256}
                      onClick={() => setPanel('palette')}
                    >
                      {t('添加控件')}
                  </Button>
                  <Button onClick={() => setPanel('inspector')}>{t('属性')}</Button>
                  <Button variant="primary" disabled={pending} onClick={() => void save()}>
                    {t('保存布局')}
                  </Button>
                </>
              )}
              <div className="controls-view-tools">
                <Button symbol="grid" aria-label={t('网格')} title={t('网格')} aria-pressed={grid} disabled={previewOnly} onClick={() => setGrid(!grid)} />
                <Button symbol="snap" aria-label={t('网格吸附')} title={t('网格吸附')} aria-pressed={snap} disabled={previewOnly} onClick={() => setSnap(!snap)} />
                <Button
                  symbol="eye" aria-label={t('纯预览')} title={t('纯预览')} aria-pressed={previewOnly}
                  onClick={() => {
                    setPanel(undefined);
                    setPreviewOnly(!previewOnly);
                  }}
                />
                <Button
                  aria-label={t('缩小画布')}
                  title={t('缩小画布')}
                  symbol="minus"
                  disabled={zoom === 100}
                  onClick={() => setZoom(zoom - 25)}
                />
                <Button
                  aria-label={t('放大画布')}
                  title={t('放大画布')}
                  symbol="plus"
                  disabled={zoom === 200}
                  onClick={() => setZoom(zoom + 25)}
                />
              </div>
            </div>
            <div className="controls-menu-group">
              <Button disabled={pending} onClick={requestClose}>
                {t('退出编辑')}
              </Button>
            </div>
          </section>
        )}</RetainedPanel>
        {showToolbar && !previewOnly && (
          <div className="controls-quickbar" role="group" style={toolbarPosition.style} aria-label={t('编辑工具')}>
            <span className="controls-toolbar-grip" title={t('拖动工具栏')} {...toolbarPosition.handle} />
            <Button
                symbol="plus"
                aria-label={t('添加控件')}
                title={t('添加控件')}
                aria-expanded={panel === 'palette'}
                disabled={pending || controls.length >= 256}
                onClick={() => setPanel(panel === 'palette' ? undefined : 'palette')}
            />
            <Button
              symbol="sliders"
              aria-label={t('属性')}
              title={t('属性')}
              aria-expanded={panel === 'inspector' || selectionOnly}
              onClick={() =>
                setPanel(panel === 'inspector' || selectionOnly ? undefined : 'inspector')
              }
            />
            {selected && (
              <Button
                symbol="close"
                aria-label={t('清空选择')}
                title={t('清空选择')}
                onClick={clearSelection}
              />
            )}
            <span className="controls-tool-separator" />
            <Button
              symbol="undo"
              aria-label={t('撤销')}
              title={t('撤销')}
              disabled={pending || !history.current.past.length}
              onClick={() => traverse(false)}
            />
            <Button
              aria-label={t('重做')}
              title={t('重做')}
              disabled={pending || !history.current.future.length}
              onClick={() => traverse(true)}
            >
              <Icon name="undo" className="controls-redo-icon" />
            </Button>
            <span className="controls-tool-separator" />
            <Button variant="primary" symbol="check" disabled={pending} onClick={() => void save()}>
              {t('保存布局')}
            </Button>
          </div>
        )}
      </div>
    );
  };

  return createPortal(
    <dialog
      id="game-layout-editor"
      className="controls-editor-screen"
      ref={dialog}
      aria-label={t('游戏布局编辑')}
      onCancel={(event) => {
        event.preventDefault();
        if (pending) return;
        if (confirmExit) setConfirmExit(false);
        else if (panel && !pending) setPanel(undefined);
        else requestClose();
      }}
    >
      {profile && viewport?.width && viewport.height
        ? renderEditor(profile, viewport)
        : !failure && <p role="status">{t('正在读取布局…')}</p>}
      <div className="controls-dock-track">
        <button
          type="button"
          className="controls-dock"
          aria-label={t('悬浮菜单')}
          aria-expanded={panel === 'menu'}
          style={{ left: `${dock.x * 100}%`, top: `${dock.y * 100}%` }}
          onPointerDown={(event) => {
            const track = event.currentTarget.parentElement?.getBoundingClientRect();
            if (
              event.button !== 0 ||
              !event.isPrimary ||
              dockDrag.current ||
              !track?.width ||
              !track.height
            )
              return;
            dockDrag.current = {
              id: event.pointerId,
              startX: event.clientX,
              startY: event.clientY,
              width: track.width,
              height: track.height,
              moved: false,
            };
            event.currentTarget.setPointerCapture(event.pointerId);
          }}
          onPointerMove={(event) => {
            const active = dockDrag.current;
            if (active?.id !== event.pointerId) return;
            const dx = event.clientX - active.startX;
            const dy = event.clientY - active.startY;
            if (!active.moved && Math.hypot(dx, dy) < 4) return;
            active.moved = true;
            const x = clamp(dock.x + dx / active.width);
            const y = clamp(dock.y + dy / active.height);
            event.currentTarget.style.transform = `translate(${(x - dock.x) * active.width}px, ${(y - dock.y) * active.height}px)`;
          }}
          onPointerUp={(event) => {
            const active = dockDrag.current;
            if (active?.id !== event.pointerId) return;
            const dx = event.clientX - active.startX;
            const dy = event.clientY - active.startY;
            if (active.moved || Math.hypot(dx, dy) >= 4)
              setDock({
                x: clamp(dock.x + dx / active.width),
                y: clamp(dock.y + dy / active.height),
              });
            else toggleMenu();
            event.currentTarget.style.removeProperty('transform');
            dockDrag.current = null;
            event.currentTarget.releasePointerCapture(event.pointerId);
          }}
          onLostPointerCapture={(event) => {
            if (dockDrag.current?.id !== event.pointerId) return;
            event.currentTarget.style.removeProperty('transform');
            dockDrag.current = null;
          }}
          onClick={(event) => {
            if (!event.detail) toggleMenu();
          }}
        >
          <Icon name="home" />
        </button>
      </div>
      {failure && (
        <p className="controls-editor-error" role="alert">
          {t(failure)}
        </p>
      )}
      {confirmExit && (
        <div className="controls-exit">
          <section aria-label={t('退出编辑')}>
            <h3>{t('布局有未保存的修改')}</h3>
            <div className="controls-editor-actions">
              <Button onClick={() => setConfirmExit(false)}>{t('继续编辑')}</Button>
              <Button onClick={onClose}>{t('放弃修改')}</Button>
              <Button
                variant="primary"
                onClick={() => {
                  setConfirmExit(false);
                  void save();
                }}
              >
                {t('保存并退出')}
              </Button>
            </div>
          </section>
        </div>
      )}
    </dialog>,
    document.body,
  );
}
