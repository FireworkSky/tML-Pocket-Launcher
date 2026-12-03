import { useEffect } from 'react';
import { skipsIconGlassRegion } from './icon-glass-opt-out';
import { popupSurfaces } from './popup-surfaces';
import { nativeRequest } from '../native/bridge';
import { useLauncher } from '../state/launcher';

const shells = '.sidebar,.game-dock,.panel,.source-card,.task-card,.control-pack-library,.dialog,.liquid-settings-panel,.select-content,.primitive-popup';
const maxRegions = 32; // Matches VideoGlassEffect. Keep fixed chrome in the budget on long pages.
type Clip = [number, number, number, number];

function cornerRadii(el: HTMLElement, rect: DOMRect, style: CSSStyleDeclaration) {
  const width = el.offsetWidth || rect.width, height = el.offsetHeight || rect.height;
  function radius(value: string, size: number, rendered: number) {
    const n = parseFloat(value) || 0;
    return value.endsWith('%') ? n * rendered / 100 : n * rendered / size;
  }
  const corners = [style.borderTopLeftRadius, style.borderTopRightRadius, style.borderBottomRightRadius, style.borderBottomLeftRadius];
  const x: number[] = [], y: number[] = [];
  for (const corner of corners) {
    const [rx, ry = rx] = corner.split(/\s+/);
    x.push(radius(rx, width, rect.width));
    y.push(radius(ry, height, rect.height));
  }
  // CSS scales every corner together when two neighboring radii overlap (e.g. pills).
  const scale = Math.min(1, rect.width / (x[0] + x[1]), rect.width / (x[3] + x[2]),
    rect.height / (y[0] + y[3]), rect.height / (y[1] + y[2]));
  return [...x, ...y].map(r => r * scale);
}

function measureRegions(marked: Set<HTMLElement>) {
  const { clientWidth: w, clientHeight: h } = document.documentElement;
  if (!w || !h) return [];
  const viewport: Clip = [0, 0, w, h];
  const clips = new Map<HTMLElement, Clip>();
  function clipInside(el: HTMLElement | null): Clip {
    if (!el || el === document.body) return viewport;
    const cached = clips.get(el);
    if (cached) return cached;
    const box = [...clipInside(el.parentElement)] as Clip;
    const style = getComputedStyle(el);
    const clipsX = style.overflowX !== 'visible', clipsY = style.overflowY !== 'visible';
    if (clipsX || clipsY) {
      const rect = el.getBoundingClientRect();
      const sx = rect.width / (el.offsetWidth || 1), sy = rect.height / (el.offsetHeight || 1);
      const left = rect.left + el.clientLeft * sx, top = rect.top + el.clientTop * sy;
      if (clipsX) { box[0] = Math.max(box[0], left); box[2] = Math.min(box[2], left + el.clientWidth * sx); }
      if (clipsY) { box[1] = Math.max(box[1], top); box[3] = Math.min(box[3], top + el.clientHeight * sy); }
    }
    if (style.opacity === '0' || style.contentVisibility === 'hidden') box[2] = box[0];
    clips.set(el, box);
    return box;
  }
  const regions: { values: number[]; order: number }[] = [];
  const seen = new Set<HTMLElement>();
  function collect(elements: Iterable<HTMLElement>) {
    for (const el of elements) {
      if (regions.length >= maxRegions) break;
      if (!el.matches('.nav-lens') && el.closest('button,a[href],input,select,textarea,[role="button"],[role="tab"],[role="switch"]')) continue;
      if (el.parentElement?.closest(popupSurfaces)) continue;
      if (el.closest('.animate-switch, .switch-thumb, [role="switch"], input[type="checkbox"]') || skipsIconGlassRegion(el) || el.parentElement?.closest('.settings-glass-group, .setup-panel')) continue;
      if (seen.has(el) || el.closest('.topbar,.native-mod-tools .filter,.search-field') || el.matches('.nav-item')) continue;
      seen.add(el);
      const rect = el.getBoundingClientRect();
      if (!rect.width || !rect.height || rect.bottom <= 0 || rect.top >= h || rect.right <= 0 || rect.left >= w) continue;
      const clip = clipInside(el.parentElement);
      if (Math.min(rect.right, clip[2]) <= Math.max(rect.left, clip[0]) || Math.min(rect.bottom, clip[3]) <= Math.max(rect.top, clip[1])) continue;
      const style = getComputedStyle(el);
      if (style.visibility !== 'visible' || style.opacity === '0') continue;
      const radii = cornerRadii(el, rect, style).map((r, i) => r / (i < 4 ? w : h));
      const portal = !el.closest('.app-shell');
      const popup = el.matches(popupSurfaces);
      const order = popup ? -1 : (portal ? 0 : 4) + (el.matches('.nav-lens') ? 0 : el.matches(shells) ? 2 : 1);
      marked.add(el);
      regions.push({ order, values: [rect.left / w, rect.top / h, rect.right / w, rect.bottom / h,
        clip[0] / w, clip[1] / h, clip[2] / w, clip[3] / h, ...radii, Number(popup), el.matches(shells) ? 1.35 : .55] });
    }
  }
  collect(document.querySelectorAll<HTMLElement>(popupSurfaces));
  collect(document.querySelectorAll<HTMLElement>(`#overlay-root :is(${shells}),.nav-lens,.sidebar,.game-dock`));
  collect(document.querySelectorAll<HTMLElement>(shells));
  // Frontmost nested controls win; at the same level a later-painted surface wins.
  return regions.reverse().sort((a,b) => a.order - b.order).map(r => r.values);
}

export function WallpaperVideo() {
  const { state: { preferences }, notify, setPreferences } = useLauncher();
  useEffect(() => {
    const liquid = preferences.themeStyle === 'liquid';
    if (!liquid) {
      void nativeRequest('wallpaper.material', {regions: [], blur: 0, refraction: 0, dispersion: 0}).catch(() => {});
      return;
    }
    let frame = 0;
    let last = '';
    const access = matchMedia('(prefers-reduced-transparency: reduce), (prefers-contrast: more), (forced-colors: active)');
    let trackUntil = 0;
    let inFlight = false;
    let alive = true;
    let pending: { regions: number[][]; blur: number; refraction: number; dispersion: number } | undefined;
    async function flush() {
      if (inFlight) return;
      inFlight = true;
      try {
        while (alive && pending) {
          const latest = pending;
          pending = undefined;
          await nativeRequest('wallpaper.material', latest);
        }
      } catch { last = ''; } finally { inFlight = false; }
    }
    let lastRegions = '';
    let marked = new Set<HTMLElement>();
    const resize = new ResizeObserver(() => schedule());
    const measure = () => {
      frame = 0;
      const next = new Set<HTMLElement>();
      const regions = access.matches ? [] : measureRegions(next);
      for (const el of marked) if (!next.has(el)) { delete el.dataset.videoGlass; resize.unobserve(el); }
      for (const el of next) if (!marked.has(el)) { el.dataset.videoGlass = ''; resize.observe(el); }
      marked = next;
      const params = { regions, blur: preferences.liquidBlur, refraction: preferences.liquidRefraction, dispersion: preferences.liquidDispersion };
      const key = JSON.stringify(params);
      if (key !== last) { last = key; pending = params; void flush(); }
      if (!access.matches && trackUntil > 0) {
        const now = performance.now();
        if (key !== lastRegions) trackUntil = Math.max(trackUntil, now + 180);
        lastRegions = key;
        if (now < trackUntil) frame = requestAnimationFrame(measure);
        else trackUntil = 0;
      }
    };
    const schedule = () => { if (!frame) frame = requestAnimationFrame(measure); };
    // Motion can run a transform on the compositor without mutating style each frame.
    const trackMotion = () => { trackUntil = performance.now() + 400; schedule(); };
    const observer = new MutationObserver(records => {
      if (records.some(r => r.attributeName === 'style' || r.attributeName === 'class' || r.target instanceof Element && r.target.closest('.launcher-navigation'))) trackMotion();
      else schedule();
    });
    observer.observe(document.body, {subtree:true,childList:true,characterData:true,attributes:true,attributeFilter:['class','hidden','open','style','role','data-state','data-glass-opt-out']});
    document.addEventListener('animationstart', trackMotion, true);
    document.addEventListener('transitionrun', trackMotion, true);
    access.addEventListener('change', schedule);
    const resync = () => { last = ''; schedule(); };
    window.addEventListener('launcher:video-frame', resync);
    window.addEventListener('resize', schedule);
    for (const event of ['scroll','wheel','touchmove','touchend']) document.addEventListener(event, trackMotion, {capture:true, passive:true});
    schedule();
    return () => {
      window.removeEventListener('launcher:video-frame', resync);
      observer.disconnect(); resize.disconnect(); cancelAnimationFrame(frame);
      for (const el of marked) delete el.dataset.videoGlass;
      document.removeEventListener('animationstart', trackMotion, true);
      document.removeEventListener('transitionrun', trackMotion, true);
      alive = false; pending = undefined;
      for (const event of ['scroll','wheel','touchmove','touchend']) document.removeEventListener(event, trackMotion, true);
      window.removeEventListener('resize', schedule); access.removeEventListener('change', schedule);
    };
  }, [preferences.themeStyle, preferences.liquidBlur, preferences.liquidRefraction, preferences.liquidDispersion]);
  useEffect(() => {
    let active = true;
    const fail = (message: string) => {
      if (!active) return;
      setPreferences({ background: 'none' });
      notify(message);
    };
    const error = (event: Event) => fail(`系统播放器错误 ${String((event as CustomEvent).detail)}`);
    const firstFrame = () => { if (active) notify('视频背景正在播放'); };
    const play = () => { void nativeRequest('wallpaper.play').catch(e => fail(String(e))); };
    window.addEventListener('launcher:video-frame', firstFrame);
    window.addEventListener('launcher:video-error', error);
    window.addEventListener('launcher:wallpaper-changed', play);
    document.documentElement.classList.add('native-video-visible');
    play();
    return () => {
      active = false;
      document.documentElement.classList.remove('native-video-visible');
      window.removeEventListener('launcher:video-frame', firstFrame);
      window.removeEventListener('launcher:video-error', error);
      window.removeEventListener('launcher:wallpaper-changed', play);
      void nativeRequest('wallpaper.stop').catch(() => {});
    };
  }, [notify, setPreferences]);
  return null;
}
