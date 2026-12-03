import { useState } from 'react';
import { RetainedPanel } from '../../components/retained-panel';
import { Button } from '../../components/ui';
import { useTranslation } from '../../i18n';

const rows = [
  'Escape F1 F2 F3 F4 F5 F6 F7 F8 F9 F10 F11 F12',
  'OemTilde D1 D2 D3 D4 D5 D6 D7 D8 D9 D0 OemMinus OemPlus Back',
  'Tab Q W E R T Y U I O P OemOpenBrackets OemCloseBrackets OemPipe',
  'CapsLock A S D F G H J K L OemSemicolon OemQuotes Enter',
  'LeftShift Z X C V B N M OemComma OemPeriod OemQuestion RightShift',
  'LeftControl LeftWindows LeftAlt Space RightAlt RightWindows Apps RightControl',
];
const navigation = ['PrintScreen Scroll Pause', 'Insert Home PageUp', 'Delete End PageDown', 'Up', 'Left Down Right'];
const numpad = ['NumLock Divide Multiply Subtract', 'NumPad7 NumPad8 NumPad9 Add', 'NumPad4 NumPad5 NumPad6', 'NumPad1 NumPad2 NumPad3 Enter', 'NumPad0 Decimal'];
const captions: Record<string, string> = {
  Escape: 'Esc', OemTilde: '~', OemMinus: '−', OemPlus: '=', Back: '⌫',
  OemOpenBrackets: '[', OemCloseBrackets: ']', OemPipe: '\\', OemSemicolon: ';',
  OemQuotes: "'", OemComma: ',', OemPeriod: '.', OemQuestion: '/', CapsLock: 'Caps',
  Enter: '↵', LeftShift: 'Shift', RightShift: 'Shift', LeftControl: 'Ctrl', RightControl: 'Ctrl',
  LeftAlt: 'Alt', RightAlt: 'Alt', LeftWindows: 'Win', RightWindows: 'Win', Apps: '☰',
  Space: 'Space', Up: '↑', Left: '←', Down: '↓', Right: '→', PageUp: 'PgUp', PageDown: 'PgDn',
  PrintScreen: 'PrtSc', Scroll: 'ScrLk', NumLock: 'Num', Divide: '/', Multiply: '×', Add: '+', Subtract: '−', Decimal: '.',
};
const caption = (key: string) => captions[key] ?? key.replace(/^(D|NumPad)(\d)$/, '$2');
const aliases: Record<string, string> = {
  RETURN: 'Enter', ESCAPE: 'Escape', BACKSPACE: 'Back', SPACE: 'Space', LCTRL: 'LeftControl', RCTRL: 'RightControl',
  LSHIFT: 'LeftShift', RSHIFT: 'RightShift', LALT: 'LeftAlt', RALT: 'RightAlt', LGUI: 'LeftWindows', RGUI: 'RightWindows',
  LEFTBRACKET: 'OemOpenBrackets', RIGHTBRACKET: 'OemCloseBrackets', BACKSLASH: 'OemPipe', GRAVE: 'OemTilde',
  MINUS: 'OemMinus', EQUALS: 'OemPlus', APOSTROPHE: 'OemQuotes', SEMICOLON: 'OemSemicolon', COMMA: 'OemComma',
  PERIOD: 'OemPeriod', SLASH: 'OemQuestion', SCROLLLOCK: 'Scroll', NUMLOCKCLEAR: 'NumLock', APPLICATION: 'Apps',
  KP_DIVIDE: 'Divide', KP_MULTIPLY: 'Multiply', KP_PLUS: 'Add', KP_MINUS: 'Subtract', KP_ENTER: 'Enter', KP_PERIOD: 'Decimal',
};
const allKeys = [...rows, ...navigation, ...numpad].join(' ').split(' ');
function currentKey(value: string) {
  if (value.startsWith('NATIVE_KEYBOARD_')) return value.slice(16);
  if (!value.startsWith('KEYBOARD_')) return '';
  const code = value.slice(9);
  return aliases[code] ?? (/^\d$/.test(code) ? 'D' + code : allKeys.find(k => k.toUpperCase() === code) ?? code.replace(/^KP_(\d)$/, 'NumPad$1'));
}

export function KeyMapping({ label, value, options, onChange }: {
  label: string; value: string; options: readonly (readonly [string, string])[]; onChange: (value: string) => void;
}) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [page, setPage] = useState(0);
  const selected = currentKey(value);
  function choose(code: string) {
    setOpen(false);
    onChange(code);
  }
  function block(lines: string[], name: string) {
    return <div className={'mapping-block ' + name}>{lines.map(row =>
      <div className="mapping-row" key={row}>{row.split(' ').map(key =>
        <button key={key} type="button" data-key={key} title={key} aria-label={key}
          aria-pressed={selected === key} onClick={() => choose('NATIVE_KEYBOARD_' + key)}>{caption(key)}</button>
      )}</div>
    )}</div>;
  }
  return <div className="controls-field">
    <span>{label}</span>
    <Button symbol="keycap" aria-label={label} aria-haspopup="dialog" onClick={() => {
      setPage(0); setOpen(true);
    }}>{selected || options.find(([code]) => code === value)?.[1] || value}</Button>
    <RetainedPanel open={open} modal>{() => <dialog className="mapping-dialog" aria-label={label}
      onCancel={event => { event.stopPropagation(); event.preventDefault(); setOpen(false); }}>
      <header><strong>{label}</strong><Button symbol="close" aria-label={t('关闭')} onClick={() => setOpen(false)} /></header>
      <div className="mapping-tabs">{['键盘', '导航与数字键', '游戏与鼠标'].map((name, i) =>
        <button type="button" key={name} aria-pressed={page === i} onClick={() => setPage(i)}>{t(name)}</button>
      )}</div>
      {page === 0 ? block(rows, 'typing') : page === 1 ? <div className="mapping-secondary">{block(navigation, 'navigation')}{block(numpad, 'numpad')}</div>
        : <div className="mapping-options">{options.map(([code, name]) =>
          <button type="button" key={code} aria-pressed={code === value} onClick={() => choose(code)}>{name}</button>
        )}</div>}
    </dialog>}</RetainedPanel>
  </div>;
}
