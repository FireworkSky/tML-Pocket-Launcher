import { useId, useLayoutEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Slider } from '../components/form-controls';
import { Button, Icon } from '../components/ui';
import { useTranslation } from '../i18n';
import { useWorkspaceActions } from './home';
import './liquid-settings.css';

export function LiquidSettings() {
  const { t } = useTranslation();
  const { state: { preferences: prefs }, setPreferences } = useWorkspaceActions();
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const panelId = useId();
  const title = t('调整液态玻璃');
  const close = () => {
    setOpen(false);
    trigger.current?.focus();
  };

  const panel = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    if (!open || !trigger.current || !panel.current) return;
    const anchor = trigger.current;
    const popup = panel.current;
    const position = () => {
      const rect = anchor.getBoundingClientRect();
      const gap = 8;
      const padding = 10;
      const below = window.innerHeight - rect.bottom - gap - padding;
      const above = rect.top - gap - padding;
      const placeAbove = below < popup.scrollHeight && above > below;
      popup.style.maxHeight = `${Math.max(48, placeAbove ? above : below)}px`;
      popup.style.left = `${Math.max(padding, Math.min(rect.right - popup.offsetWidth, window.innerWidth - popup.offsetWidth - padding))}px`;
      popup.style.top = `${placeAbove ? Math.max(padding, rect.top - gap - popup.offsetHeight) : rect.bottom + gap}px`;
    };
    const outside = (event: PointerEvent) => {
      if (event.target instanceof Node && !anchor.contains(event.target) && !popup.contains(event.target)) setOpen(false);
    };
    position();
    popup.focus({ preventScroll: true });
    const resize = new ResizeObserver(position);
    resize.observe(anchor);
    window.addEventListener('resize', position);
    window.addEventListener('scroll', position, true);
    document.addEventListener('pointerdown', outside, true);
    return () => {
      resize.disconnect();
      window.removeEventListener('resize', position);
      window.removeEventListener('scroll', position, true);
      document.removeEventListener('pointerdown', outside, true);
    };
  }, [open]);

  return (
    <>
      <button
        ref={trigger}
        type="button"
        className="icon-button liquid-settings-trigger"
        aria-label={title}
        title={title}
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        onClick={() => setOpen(!open)}
        onKeyDown={(event) => {
          if (open && event.key === 'Escape') {
            event.stopPropagation();
            close();
          }
        }}
      >
        <Icon name="sliders" />
      </button>
      {open && createPortal(
        <section
          ref={panel}
          role="dialog"
          tabIndex={-1}
          id={panelId}
          className="liquid-settings-panel"
          aria-label={title}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.stopPropagation();
              close();
            }
          }}
        >
          <strong>{title}</strong>
          <span>{t('背景模糊')}</span>
          <Slider label={t('背景模糊')} min={0} max={32} unit=" px" value={prefs.liquidBlur}
            onChange={(liquidBlur) => setPreferences({ liquidBlur })} />
          <span>{t('高光强度')}</span>
          <Slider label={t('高光强度')} min={0} max={100} value={prefs.liquidHighlight}
            onChange={(liquidHighlight) => setPreferences({ liquidHighlight })} />
          <span>{t('透明度')}</span>
          <Slider label={t('透明度')} min={0} max={100} value={prefs.liquidTransparency}
            onChange={(liquidTransparency) => setPreferences({ liquidTransparency })} />
          <span>{t('折射强度')}</span>
          <Slider label={t('折射强度')} min={0} max={100} value={prefs.liquidRefraction}
            onChange={(liquidRefraction) => setPreferences({ liquidRefraction })} />
          <span>{t('边缘色散')}</span>
          <Slider label={t('边缘色散')} min={0} max={100} value={prefs.liquidDispersion}
            onChange={(liquidDispersion) => setPreferences({ liquidDispersion })} />
          <Button variant="ghost" onClick={close}>{t('关闭')}</Button>
        </section>,
        document.body,
      )}
    </>
  );
}
