import { useLayoutEffect, useRef } from 'react';
import { useLauncher } from '../state/launcher';
import { popupSurfaces } from './popup-surfaces';

const ns = 'http://www.w3.org/2000/svg';
const accessibility = '(prefers-reduced-transparency: reduce), (prefers-contrast: more), (forced-colors: active)';
let sequence = 0;

function svg<K extends keyof SVGElementTagNameMap>(tag: K, attrs: Record<string, string | number>) {
  const node = document.createElementNS(ns, tag);
  for (const [key, value] of Object.entries(attrs)) node.setAttribute(key, String(value));
  return node;
}

// RG stores the direction and strength of displacement. B masks the sharper rim.
// Rasterize only on a border-box change, at a bounded resolution independent of DPR.
function normalMap(width: number, height: number, style: CSSStyleDeclaration) {
  const canvas = document.createElement('canvas');
  const scale = Math.min(.75, 640 / Math.max(width, height));
  canvas.width = Math.max(1, Math.round(width * scale));
  canvas.height = Math.max(1, Math.round(height * scale));
  const ctx = canvas.getContext('2d');
  if (!ctx) return '';
  const field = ctx.createImageData(canvas.width, canvas.height);
  const radii = [style.borderTopLeftRadius, style.borderTopRightRadius, style.borderBottomRightRadius, style.borderBottomLeftRadius].map(value => {
    const n = parseFloat(value) || 0;
    return Math.min(width / 2, height / 2, value.endsWith('%') ? Math.min(width, height) * n / 100 : n);
  });
  const band = Math.min(13, width / 4, height / 4);
  for (let j = 0; j < canvas.height; j++) {
    const y = (j + .5) * height / canvas.height - height / 2;
    for (let i = 0; i < canvas.width; i++) {
      const x = (i + .5) * width / canvas.width - width / 2;
      const radius = radii[y < 0 ? (x < 0 ? 0 : 1) : (x < 0 ? 3 : 2)];
      const qx = Math.abs(x) - width / 2 + radius, qy = Math.abs(y) - height / 2 + radius;
      const dx = Math.max(0, qx), dy = Math.max(0, qy);
      const len = Math.sqrt(dx * dx + dy * dy);
      const depth = radius - len - Math.min(0, Math.max(qx, qy));
      const edge = Math.max(0, Math.min(1, 1 - depth / band));
      const strength = edge * edge * (3 - 2 * edge);
      const nx = len ? dx / len : Number(qx > qy), ny = len ? dy / len : Number(qx <= qy);
      const index = 4 * (j * canvas.width + i);
      field.data[index] = 128 - 127 * Math.sign(x) * nx * strength;
      field.data[index + 1] = 128 - 127 * Math.sign(y) * ny * strength;
      field.data[index + 2] = 255 * strength;
      field.data[index + 3] = 255;
    }
  }
  ctx.putImageData(field, 0, 0);
  return canvas.toDataURL();
}

type Optics = { liquidBlur: number; liquidRefraction: number; liquidDispersion: number };
function makeFilter(el: HTMLElement, defs: SVGDefsElement, popup: boolean) {
  const id = `popup-optics-${++sequence}`;
  const filter = svg('filter', { id, x: '0%', y: '0%', width: '100%', height: '100%', 'color-interpolation-filters': 'sRGB' });
  const image = svg('feImage', { result: 'field', preserveAspectRatio: 'none' });
  const blur = svg('feGaussianBlur', { in: 'SourceGraphic', edgeMode: 'duplicate', result: 'frost' });
  filter.append(image, blur);
  const channels = ['r', 'g', 'b'].map((name, i) => {
    const displacement = svg('feDisplacementMap', { in: 'SourceGraphic', in2: 'field', xChannelSelector: 'R', yChannelSelector: 'G' });
    const mask = [0, 1, 2].map(row => `${row === 0 && row === i ? 1 : 0} ${row === 1 && row === i ? 1 : 0} ${row === 2 && row === i ? 1 : 0} 0 0`).join(' ');
    filter.append(displacement, svg('feColorMatrix', { type: 'matrix', values: `${mask} 0 0 0 1 0`, result: name }));
    return displacement;
  });
  filter.append(svg('feBlend', { in: 'r', in2: 'g', mode: 'screen', result: 'rg' }),
    svg('feBlend', { in: 'rg', in2: 'b', mode: 'screen', result: 'lens' }),
    svg('feColorMatrix', { in: 'field', type: 'matrix', values: '0 0 0 0 0  0 0 0 0 0  0 0 0 0 0  0 0 1 0 0', result: 'edge' }),
    svg('feComposite', { in: 'lens', in2: 'edge', operator: 'in', result: 'rim' }),
    svg('feComposite', { in: 'frost', in2: 'edge', operator: 'out', result: 'interior' }),
    svg('feComposite', { in: 'rim', in2: 'interior', operator: 'arithmetic', k2: 1, k3: 1 }));
  defs.append(filter);
  let shape = '';
  return {
    measure() {
      const w = el.offsetWidth, h = el.offsetHeight;
      if (!w || !h) return;
      const style = getComputedStyle(el);
      const key = `${w}/${h}/${style.borderRadius}`;
      if (shape === key) return;
      shape = key;
      const url = normalMap(w, h, style);
      if (url) {
        image.setAttribute('href', url);
        el.style.setProperty(popup ? '--popup-backdrop' : '--control-backdrop', `url("#${id}")`);
        if (!popup) el.dataset.attachedGlass = ''; 
      }
    },
    tune(prefs: Optics) {
      blur.setAttribute('stdDeviation', String(popup ? 12 + prefs.liquidBlur : prefs.liquidBlur * .55));
      channels.forEach((channel, i) => channel.setAttribute('scale', String((prefs.liquidRefraction * .24) + (1 - i) * prefs.liquidDispersion * .075)));
    },
    remove() { el.style.removeProperty(popup ? '--popup-backdrop' : '--control-backdrop'); if (!popup) delete el.dataset.attachedGlass; filter.remove(); },
  };
}

export function PopupMaterial() {
  const { state: { preferences } } = useLauncher();
  const latest = useRef(preferences);
  latest.current = preferences;
  const entries = useRef(new Map<HTMLElement, ReturnType<typeof makeFilter>>());
  useLayoutEffect(() => {
    if (preferences.themeStyle !== 'liquid' || !CSS.supports('backdrop-filter', 'url("#popup-optics")')) return;
    const media = matchMedia(accessibility);
    const host = svg('svg', { 'aria-hidden': 'true', focusable: 'false', width: 0, height: 0 });
    host.style.cssText = 'position:absolute;pointer-events:none;overflow:hidden';
    const defs = svg('defs', {});
    host.append(defs);
    document.body.append(host);
    const filters = entries.current;
    const resize = new ResizeObserver(records => {
      for (const record of records) filters.get(record.target as HTMLElement)?.measure();
    });
    const eligible = (el: HTMLElement) => el.matches(popupSurfaces);
    function add(el: HTMLElement) {
      if (filters.has(el) || !eligible(el)) return;
      const filter = makeFilter(el, defs, el.matches(popupSurfaces));
      filters.set(el, filter);
      filter.tune(latest.current);
      filter.measure();
      resize.observe(el);
    }
    function discover(root: Element) {
      if (root instanceof HTMLElement && eligible(root)) add(root);
      root.querySelectorAll<HTMLElement>(popupSurfaces).forEach(add);
    }
    const observer = new MutationObserver(records => {
      for (const [el, filter] of filters) if (!el.isConnected || !eligible(el)) {
        resize.unobserve(el); filter.remove(); filters.delete(el);
      }
      for (const record of records) {
        if (record.type === 'attributes' && record.target instanceof HTMLElement && eligible(record.target)) add(record.target);
        for (const node of record.addedNodes) if (node instanceof HTMLElement) discover(node);
      }
    });
    function sync() {
      observer.disconnect(); resize.disconnect();
      filters.forEach(filter => filter.remove()); filters.clear();
      if (media.matches) return;
      discover(document.body);
      observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: ['open', 'popover'] });
    }
    sync(); media.addEventListener('change', sync);
    return () => {
      media.removeEventListener('change', sync);
      observer.disconnect(); resize.disconnect();
      filters.forEach(filter => filter.remove()); filters.clear(); host.remove();
    };
  }, [preferences.themeStyle, preferences.background]);
  useLayoutEffect(() => {
    entries.current.forEach(filter => filter.tune(latest.current));
  }, [preferences.liquidBlur, preferences.liquidRefraction, preferences.liquidDispersion]);
  return null;
}
