const scope = '.sidebar';
const controls = 'button, a[href], [role="button"]';

export function installGlassFeedback() {
  let current: HTMLElement | undefined;
  let timer: number | undefined;
  function clear() {
    current?.remove();
    current = undefined;
    window.clearTimeout(timer);
  }
  function show(event: MouseEvent) {
    if (document.documentElement.dataset.skin !== 'liquid' || !(event.target instanceof Element)) return;
    const el = event.target.closest<HTMLElement>(controls);
    if (!el || !el.closest(scope) || el.closest('.launcher-navigation, [inert], [aria-disabled="true"], :disabled')) return;
    clear();
    const rect = el.getBoundingClientRect();
    if (!rect.width || !rect.height) return;
    const frame = document.createElement('span');
    frame.className = 'glass-activation';
    frame.setAttribute('aria-hidden', 'true');
    Object.assign(frame.style, { left: `${rect.left}px`, top: `${rect.top}px`, width: `${rect.width}px`, height: `${rect.height}px`, borderRadius: getComputedStyle(el).borderRadius });
    const x = event.detail ? event.clientX - rect.left : rect.width / 2;
    const y = event.detail ? event.clientY - rect.top : rect.height / 2;
    frame.style.setProperty('--tap-x', `${x}px`);
    frame.style.setProperty('--tap-y', `${y}px`);
    frame.style.setProperty('--tap-size', `${2 * Math.hypot(Math.max(x, rect.width - x), Math.max(y, rect.height - y))}px`);
    (el.closest('dialog[open]') ?? document.body).append(frame);
    current = frame;
    timer = window.setTimeout(clear, 340);
  }
  document.addEventListener('click', show, true);
  document.addEventListener('scroll', clear, true);
  window.addEventListener('resize', clear);
  return () => {
    document.removeEventListener('click', show, true);
    document.removeEventListener('scroll', clear, true);
    window.removeEventListener('resize', clear);
    clear();
  };
}
