import { useEffect, useRef } from 'react';
import { skipsIconGlassRegion } from './icon-glass-opt-out';
import { GlassRenderer } from '../vendor/lens/internal/renderer';
import { hexToRgb } from '../domain/background-tint';
import type { Preferences } from '../domain/types';

const surfaces = '.launcher-navigation .nav-lens,.topbar,.sidebar,.game-dock,.panel,.source-card,.task-card,.control-pack-library';
const excluded = '.topbar,.launcher-navigation,dialog,.dialog,.primitive-popup,.native-mod-tools .filter,.native-mod-tools .search-field,.launch-group button,.search-field input';

export function LensStage({ prefs }: { prefs: Preferences }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const renderer = useRef<GlassRenderer | null>(null);
  const latest = useRef(prefs);
  latest.current = prefs;
  const updateArtwork = useRef<() => void>(() => {});
  useEffect(() => {
    const node = canvas.current;
    const stage = node?.parentElement;
    if (!node || !stage) return;
    const access = matchMedia('(prefers-reduced-transparency: reduce), (forced-colors: active), (prefers-contrast: more)');
    let image = new Image();
    let imageSource = "";
    let disposed = false;
    const targets = surfaces;
    const tracked = new Map<HTMLElement, string>();
    const visible = new IntersectionObserver(entries => {
      for (const entry of entries) {
        const el = entry.target as HTMLElement;
        const kind = tracked.get(el);
        if (kind && entry.isIntersecting) el.dataset.glass = kind;
        else delete el.dataset.glass;
      }
      renderer.current?.invalidate();
    }, { root: stage, rootMargin: '32px' });
    const sizes = new ResizeObserver(() => { syncScrollEdge(); renderer.current?.invalidate(); });
    function mark() {
      const current = new Set<HTMLElement>();
      for (const el of stage!.querySelectorAll<HTMLElement>(targets)) {
        if (skipsIconGlassRegion(el) || el.parentElement?.closest('.settings-glass-group, .setup-panel')) continue;
        if (!el.matches('.nav-lens') && el.closest('button,a[href],input,select,textarea,[role="button"],[role="tab"],[role="switch"]')) continue;
        if (el.closest('.animate-switch, .switch-thumb, [role="switch"], input[type="checkbox"]')) continue; // Its square hit area surrounds a smaller CSS track.
        if (!el.matches('.topbar,.nav-lens') && el.closest(excluded)) continue;
        const kind = el.matches('.nav-lens') ? 'selected' : el.matches('.game-dock,.topbar,.sidebar') ? 'dock' : 'panel';
        current.add(el);
        if (!tracked.has(el)) { visible.observe(el); sizes.observe(el); }
        if (el.dataset.glass && tracked.get(el) !== kind) el.dataset.glass = kind;
        tracked.set(el, kind);
      }
      for (const el of tracked.keys()) if (!current.has(el)) {
        delete el.dataset.glass; tracked.delete(el); visible.unobserve(el); sizes.unobserve(el);
      }
    }
    function stop() {
      renderer.current?.destroy(); renderer.current = null;
      stage!.classList.remove('webgl-ready', 'fallback');
      node!.style.removeProperty('clip-path');
      node!.hidden = true;
    }
    function start() {
      stop();
      if (disposed || access.matches) return;
      mark();
      try {
        renderer.current = new GlassRenderer(node!, stage!, {
          glassTint: latest.current.liquidTint, videoGlass: false, brightness: 1, motion: false, scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora', refraction: latest.current.liquidRefraction / 100, dispersion: latest.current.liquidDispersion / 100,
          blur: latest.current.liquidBlur / 32, highlight: latest.current.liquidHighlight / 65,
          transparency: latest.current.liquidTransparency / 100,
          artwork(ctx: CanvasRenderingContext2D, {width, height}: {width: number; height: number}) {
            const dark = document.documentElement.dataset.theme === 'dark';
            ctx.fillStyle = getComputedStyle(stage!).getPropertyValue('--bg').trim() || (dark ? '#101f26' : '#dfefeb');
            ctx.fillRect(0, 0, width, height);
            const background = latest.current;
            if (background.background === 'none') return;
            if (background.background === 'diy') {
              const rgb = hexToRgb(background.backgroundTint);
              const gradient = ctx.createLinearGradient(0, 0, width, height);
              gradient.addColorStop(0, `rgb(${rgb.map(c => Math.round(c + (255 - c) * .55)).join(',')})`);
              gradient.addColorStop(1, background.backgroundTint);
              ctx.fillStyle = gradient;
              ctx.fillRect(0, 0, width, height);
            } else if (background.background === 'custom' && imageSource === background.customImage && image.naturalWidth) {
              const ratio = Math.max(width / image.naturalWidth, height / image.naturalHeight);
              const w = image.naturalWidth * ratio, h = image.naturalHeight * ratio;
              ctx.drawImage(image, (width - w) / 2, (height - h) / 2, w, h);
            }
            ctx.fillStyle = dark ? 'rgba(8,29,40,.48)' : 'rgba(230,249,247,.36)';
            ctx.fillRect(0, 0, width, height);
          },
        });
      } catch { stop(); }
    }
    // Soften the join only once content has moved underneath the fixed header.
    let scrollFrame = 0;
    const syncScrollEdge = () => {
      if (scrollFrame) return;
      scrollFrame = requestAnimationFrame(() => {
        scrollFrame = 0;
        for (const scroller of stage!.querySelectorAll<HTMLElement>('.page-scroll')) {
          const remaining = scroller.scrollHeight - scroller.clientHeight - scroller.scrollTop;
          for (const [name, distance] of [['--liquid-scroll-edge', scroller.scrollTop], ['--liquid-scroll-end', remaining]] as const) {
            const value = `${Math.min(12, Math.max(0, distance))}px`;
            if (scroller.style.getPropertyValue(name) !== value) scroller.style.setProperty(name, value);
          }
        }
      });
    };
    stage.addEventListener('scroll', syncScrollEdge, { capture: true, passive: true });
    syncScrollEdge();
    const layout = new MutationObserver(() => { mark(); syncScrollEdge(); renderer.current?.invalidate(); });
    layout.observe(stage, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ['class', 'role', 'type', 'data-glass-opt-out'] });
    sizes.observe(stage);
    window.addEventListener('resize', mark); // Responsive layouts can hide an icon button's caption.
    const mode = new MutationObserver(() => renderer.current?.set({scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora'}));
    mode.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    const repaint = () => {
      if (!disposed) renderer.current?.set({scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora'});
    };
    updateArtwork.current = () => {
      const current = latest.current;
      const source = current.background === 'custom' ? current.customImage || '' : '';
      if (source !== imageSource) {
        imageSource = source;
        image.onload = image.onerror = null;
        image = new Image();
        image.onload = image.onerror = repaint;
        if (source) image.src = source;
      }
      repaint();
    };
    access.addEventListener('change', start); start();
    return () => {
      disposed = true; updateArtwork.current = () => {}; image.onerror = null;
      stage.removeEventListener('scroll', syncScrollEdge, true);
      window.removeEventListener('resize', mark);
      cancelAnimationFrame(scrollFrame);
      for (const el of stage.querySelectorAll<HTMLElement>('.page-scroll')) {
        el.style.removeProperty('--liquid-scroll-edge'); el.style.removeProperty('--liquid-scroll-end');
      }
      visible.disconnect(); sizes.disconnect(); layout.disconnect(); mode.disconnect();
      access.removeEventListener('change', start); image.onload = null; stop();
      for (const el of tracked.keys()) delete el.dataset.glass;
    };
  }, []);
  useEffect(() => { updateArtwork.current(); }, [prefs.background, prefs.customImage, prefs.backgroundTint]);
  useEffect(() => { renderer.current?.set({glassTint: prefs.liquidTint, refraction: prefs.liquidRefraction / 100, dispersion: prefs.liquidDispersion / 100, blur: prefs.liquidBlur / 32, highlight: prefs.liquidHighlight / 65, transparency: prefs.liquidTransparency / 100}); }, [prefs.liquidTint, prefs.liquidRefraction, prefs.liquidDispersion, prefs.liquidBlur, prefs.liquidHighlight, prefs.liquidTransparency]);
  return <canvas ref={canvas} className="lens-stage" aria-hidden="true" hidden />;
}
