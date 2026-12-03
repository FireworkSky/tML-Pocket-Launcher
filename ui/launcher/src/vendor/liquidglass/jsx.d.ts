import type { DetailedHTMLProps, HTMLAttributes } from 'react';
import type {
  GlassEngine,
  GlassLensing,
  GlassScheme,
  GlassShape,
  GlassVariant,
  LiquidGlassElement,
} from './element.mjs';

export interface LiquidGlassJSXProps
  extends DetailedHTMLProps<HTMLAttributes<LiquidGlassElement>, LiquidGlassElement> {
  variant?: GlassVariant;
  shape?: GlassShape;
  radius?: number | string;
  tint?: string;
  scheme?: GlassScheme;
  engine?: GlassEngine;
  interactive?: boolean | '';
  lensing?: GlassLensing;
}

declare module 'react' {
  namespace JSX {
    interface IntrinsicElements {
      'liquid-glass': LiquidGlassJSXProps;
    }
  }
}
