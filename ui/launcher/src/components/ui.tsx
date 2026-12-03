import { useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import type { ComponentProps, ReactNode } from 'react';
import { Button as AnimateButton } from '@animate-ui/react/primitives/buttons/button';
import * as SwitchPrimitive from '@animate-ui/react/primitives/radix-ui/switch';
import * as TabsPrimitive from '@animate-ui/react/primitives/radix-ui/tabs';
import * as ProgressPrimitive from '@animate-ui/react/primitives/radix-ui/progress';
import { Tooltip } from './tooltip';
import { Menu } from './icons/menu';
import { LayoutTemplate } from './icons/layout-template';
import { Settings } from './icons/settings';
import { useTranslation } from '../i18n';
import { LiquidGlass } from './liquid-glass-surface';

export function Icon({ name, className = '' }: { name: string; className?: string }) {
  if (name === 'home') return <Menu aria-hidden="true" focusable="false" className={className} />;
  if (name === 'mod')
    return <LayoutTemplate aria-hidden="true" focusable="false" className={className} />;
  if (name === 'settings')
    return <Settings aria-hidden="true" focusable="false" className={className} />;
  return (
    <svg aria-hidden="true" className={className}>
      <use href={`/icons.svg#i-${name}`} />
    </svg>
  );
}
export function Button({
  children,
  className = '',
  symbol,
  variant = '',
  ...props
}: Omit<ComponentProps<typeof AnimateButton>, 'children' | 'asChild'> & {
  children?: ReactNode;
  symbol?: string;
  variant?: string;
}) {
  return (
    <AnimateButton
      type="button"
      className={`${!className || variant ? 'button' : ''} ${variant} ${className}`}
      data-glass-opt-out={symbol && children == null ? '' : undefined}
      {...props}
    >
      {symbol && <Icon name={symbol} />} {children}
    </AnimateButton>
  );
}
export function IconButton({
  symbol,
  label,
  ...props
}: ComponentProps<typeof AnimateButton> & { symbol: string; label: string }) {
  return (
    <Tooltip label={label}>
      <AnimateButton type="button" className="icon-button" data-glass-opt-out="" aria-label={label} {...props}>
        <Icon name={symbol} />
      </AnimateButton>
    </Tooltip>
  );
}
export function Badge({ children, tone = '' }: { children: ReactNode; tone?: string }) {
  return <span className={`badge ${tone}`}>{children}</span>;
}
export function Switch({
  checked,
  onChange,
  label,
  action,
  disabled = false,
}: {
  checked: boolean;
  onChange: (value: boolean) => void;
  label: string;
  action?: string;
  disabled?: boolean;
}) {
  return (
    <SwitchPrimitive.Root
      className="switch animate-switch"
      data-glass-opt-out=""
      checked={checked}
      onCheckedChange={onChange}
      aria-label={label}
      data-action={action}
      disabled={disabled}
    >
      <SwitchPrimitive.Thumb className="switch-thumb" />
    </SwitchPrimitive.Root>
  );
}
export function EmptyState({
  symbol,
  title,
  description,
  children,
}: {
  symbol: string;
  title: string;
  description: string;
  children?: ReactNode;
}) {
  return (
    <div className="empty-state">
      <span className="empty-symbol">
        <Icon name={symbol} />
      </span>
      <h2>{title}</h2>
      <p>{description}</p>
      <div>{children}</div>
    </div>
  );
}
export function ContextNote({ children }: { children: ReactNode }) {
  return (
    <p className="context-note">
      <Icon name="info" />
      {children}
    </p>
  );
}
export interface TabItem<T extends string> {
  value: T;
  label: string;
  count?: number;
  content: ReactNode;
  id?: string;
  data?: Record<string, string>;
}
export function WorkspaceTabs<T extends string>({
  value,
  onChange,
  items,
  action,
  label,
  className = '',
  inline = false,
}: {
  value: T;
  onChange: (value: T) => void;
  items: TabItem<T>[];
  action?: { label: string; run: () => void };
  label: string;
  className?: string;
  inline?: boolean;
}) {
  const list = useRef<HTMLDivElement>(null);
  const [slot, setSlot] = useState<HTMLElement | null>(() =>
    inline || typeof document === 'undefined' ? null : document.getElementById('page-tabs'),
  );
  useLayoutEffect(() => {
    if (inline) return;
    const target = document.getElementById('page-tabs');
    if (target && target !== slot) setSlot(target);
  }, [slot, inline]);
  useLayoutEffect(() => {
    const strip = list.current;
    const tab = strip?.querySelector<HTMLElement>('[role="tab"][aria-selected="true"]');
    if (!strip || !tab) return;
    const viewport = strip.getBoundingClientRect();
    const selected = tab.getBoundingClientRect();
    if (selected.left < viewport.left) strip.scrollLeft += selected.left - viewport.left;
    else if (selected.right > viewport.right) strip.scrollLeft += selected.right - viewport.right;
  }, [value, slot, inline]);
  const tabHeader = (
    <>
      <LiquidGlass shape="capsule" className="segmented-glass-shell" data-glass-role="segmented">
        <TabsPrimitive.List
          ref={list}
          className={`tabbar ${className}`}
          aria-label={label}
          transition={{ duration: 0.22, ease: [0.23, 1, 0.32, 1] }}
          onKeyDown={(event) => {
            if (event.key !== 'Home' && event.key !== 'End') return;
            event.preventDefault();
            const index = event.key === 'Home' ? 0 : items.length - 1;
            onChange(items[index].value);
            event.currentTarget.querySelectorAll<HTMLElement>('[role="tab"]')[index]?.focus();
          }}
        >
          {items.map((item) => (
            <TabsPrimitive.Trigger
              key={item.value}
              value={item.value}
              id={item.id}
              className={`tab ${value === item.value ? 'active' : ''}`}
              {...item.data}
            >
              {item.label}
              {item.count !== undefined && <span className="tab-count">{item.count}</span>}
            </TabsPrimitive.Trigger>
          ))}
        </TabsPrimitive.List>
      </LiquidGlass>
      {action && (
        <LiquidGlass shape="capsule" interactive className="topbar-action-pill">
          <button type="button" className="tab home-news-action" aria-haspopup="dialog" onClick={action.run}>{action.label}</button>
        </LiquidGlass>
      )}
    </>
  );
  return (
    <TabsPrimitive.Root
      className={`workspace-tabs${inline ? ' inline-tabs' : ''}`}
      value={value}
      onValueChange={(next) => onChange(next as T)}
    >
      {inline ? tabHeader : slot && createPortal(tabHeader, slot)}
      {items.map((item) => (
        <TabsPrimitive.Content
          key={item.value}
          value={item.value}
          className="workspace-tab-panel"
          transition={{
            duration: 0.16,
            ease: [0.23, 1, 0.32, 1],
            height: { duration: 0 },
          }}
          exitTransition={{ duration: 0.08 }}
        >
          {item.content}
        </TabsPrimitive.Content>
      ))}
    </TabsPrimitive.Root>
  );
}
export function TaskProgress({ value = 38 }: { value?: number | null }) {
  const { t } = useTranslation();
  return (
    <ProgressPrimitive.Root className="meter" value={value} aria-label={t('下载进度')}>
      <ProgressPrimitive.Indicator
        style={{ transform: `translateX(-${value === null ? 0 : 100 - value}%)` }}
      />
    </ProgressPrimitive.Root>
  );
}
export function SettingRow({
  title,
  description,
  children,
}: {
  title: string;
  description?: string;
  children: ReactNode;
}) {
  return (
    <div className="setting-row">
      <div>
        <strong>{title}</strong>
        {description && <p>{description}</p>}
      </div>
      {children}
    </div>
  );
}
export function Field({ label, children }: { label: string; children: ReactNode }) {
  return (
    <label className="mod-select-row">
      <span>{label}</span>
      {children}
    </label>
  );
}
