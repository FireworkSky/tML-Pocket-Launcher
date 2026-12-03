// Exclude only the icon's own optical region. Its containing panel can still refract.
export function skipsIconGlassRegion(element: Element): boolean {
  if (element.closest('[data-glass-opt-out],.icon-button')) return true;
  const button = element.closest('button,[role="button"]');
  if (!button) return false;
  if (button.matches('.game-dock .launch-utility')) {
    const caption = button.querySelector(':scope > span');
    if (caption && getComputedStyle(caption).display === 'none') return true;
  }

  // Raw buttons and wrapped icons can have accessible names (including an SVG title).
  // An icon next to a visible text node, even without a label span, is a text button.
  let node = button;
  while (node.childElementCount === 1) {
    if (Array.from(node.childNodes).some(child => child.nodeType === Node.TEXT_NODE && child.textContent?.trim())) return false;
    node = node.firstElementChild!;
    if (node.matches('svg')) return true;
  }
  return false;
}
