import { cloneElement, useLayoutEffect, useRef, useState, type HTMLAttributes, type ReactElement, type RefAttributes } from 'react';

type Surface = HTMLAttributes<HTMLElement> & RefAttributes<HTMLElement> & { 'data-state'?: string };

// For conditional native/editor surfaces. Radix popups use their own Presence.
export function RetainedPanel({ open, children, modal = false }: {
  open: boolean;
  children: () => ReactElement<Surface>;
  modal?: boolean;
}) {
  const [retained, setRetained] = useState(open);
  const surface = useRef<HTMLElement>(null);
  if (open && !retained) setRetained(true);
  useLayoutEffect(() => {
    const node = surface.current;
    if (!node || !modal) return;
    const dialog = node as HTMLDialogElement;
    const opener = document.activeElement;
    dialog.showModal();
    return () => {
      dialog.close();
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus({ preventScroll: true });
    };
  }, [retained, modal]);
  useLayoutEffect(() => {
    if (open || !retained) return;
    const animations = surface.current?.getAnimations?.() ?? [];
    if (!animations.length) {
      setRetained(false);
      return;
    }
    let active = true;
    Promise.allSettled(animations.map((animation) => animation.finished)).then(() => {
      if (active) setRetained(false);
    });
    return () => { active = false; };
  }, [open, retained]);
  if (!retained) return null;
  const child = children();
  return cloneElement(child, {
    ref: surface,
    className: `${child.props.className ?? ''} jelly-panel`,
    'data-state': open ? 'open' : 'closed',
    inert: !open,
    'aria-hidden': open ? undefined : true,
  });
}
