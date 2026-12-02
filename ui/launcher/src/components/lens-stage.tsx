import { useEffect, useRef } from 'react';
import { GlassRenderer } from '../vendor/lens/internal/renderer';
import type { Preferences } from '../domain/types';

const surfaces = '.topbar,.sidebar,.game-dock,.panel,.source-card,.task-card,.control-pack-library';
export function LensStage({ prefs }: { prefs: Preferences }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const renderer = useRef<GlassRenderer | null>(null);
  useEffect(() => {
    const node = canvas.current;
    const stage = node?.parentElement;
    if (!node || !stage) return;
    const access = matchMedia('(prefers-reduced-transparency: reduce), (forced-colors: active), (prefers-contrast: more)');
    const image = new Image();
    let disposed = false;
    const targets = surfaces;
    function mark() {
      stage!.querySelectorAll<HTMLElement>(targets).forEach(el => {
        el.dataset.glass = el.matches('.nav-lens') ? 'selected' : el.matches('.game-dock,.topbar,.sidebar') ? 'dock' : 'panel';
      });
    }
    function stop() {
      renderer.current?.destroy(); renderer.current = null;
      stage!.classList.remove('webgl-ready', 'fallback');
      node!.style.removeProperty('clip-path');
      node!.hidden = true;
    }
    function start() {
      stop();
      if (disposed || access.matches || prefs.background === 'diy') return;
      mark();
      try {
        renderer.current = new GlassRenderer(node!, stage!, {
          videoGlass: false, brightness: .95, motion: false, scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora', refraction: prefs.liquidRefraction / 100, dispersion: prefs.liquidDispersion / 100,
          blur: prefs.liquidBlur / 32, highlight: prefs.liquidHighlight / 65,
          transparency: prefs.liquidTransparency / 100,
          artwork(ctx: CanvasRenderingContext2D, {width, height}: {width: number; height: number}) {
            const dark = document.documentElement.dataset.theme === 'dark';
            ctx.fillStyle = dark ? '#20373e' : '#dfefeb'; ctx.fillRect(0, 0, width, height);
            if (image.naturalWidth) {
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
        const scroller = stage!.querySelector<HTMLElement>('.page-scroll');
        const edge = Math.min(12, Math.max(0, scroller?.scrollTop ?? 0));
        stage!.style.setProperty('--liquid-scroll-edge', `${edge}px`);
      });
    };
    stage.addEventListener('scroll', syncScrollEdge, { capture: true, passive: true });
    syncScrollEdge();
    const layout = new MutationObserver(() => { mark(); syncScrollEdge(); renderer.current?.invalidate(); });
    layout.observe(stage, { subtree: true, childList: true });
    const mode = new MutationObserver(() => renderer.current?.set({scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora'}));
    mode.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });
    image.onload = () => {
      if (disposed) return;
      renderer.current?.set({scene: document.documentElement.dataset.theme === 'dark' ? 'ocean' : 'aurora'});
    };
    image.src = prefs.background === 'custom' && prefs.customImage || '/forest.webp';
    access.addEventListener('change', start); start();
    return () => { disposed = true; stage.removeEventListener('scroll', syncScrollEdge, true); cancelAnimationFrame(scrollFrame); stage.style.removeProperty('--liquid-scroll-edge'); layout.disconnect(); mode.disconnect(); access.removeEventListener('change', start); image.onload = null; stop(); stage.querySelectorAll<HTMLElement>(targets).forEach(el => delete el.dataset.glass); };
  }, [prefs.background, prefs.customImage]);
  useEffect(() => { renderer.current?.set({refraction: prefs.liquidRefraction / 100, dispersion: prefs.liquidDispersion / 100, blur: prefs.liquidBlur / 32, highlight: prefs.liquidHighlight / 65, transparency: prefs.liquidTransparency / 100}); }, [prefs.liquidRefraction, prefs.liquidDispersion, prefs.liquidBlur, prefs.liquidHighlight, prefs.liquidTransparency]);
  return <canvas ref={canvas} className="lens-stage" aria-hidden="true" hidden />;
}
