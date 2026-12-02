export class GlassRenderer {
  constructor(canvas: HTMLCanvasElement, stage: HTMLElement, options: Record<string, unknown>);
  set(options: Record<string, unknown>): void;
  invalidate(duration?: number): void;
  refreshVideoArtwork(): void;
  destroy(): void;
}
