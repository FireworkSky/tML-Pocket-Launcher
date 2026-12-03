import type { ReactNode } from 'react';

type Props<T> = {
  items: readonly T[];
  children: (item: T, index: number) => ReactNode;
  minWidth?: number;
};

export function ItemGrid<T>({ items, children, minWidth = 300 }: Props<T>) {
  return (
    <div
      className="item-grid"
      style={{ gridTemplateColumns: `repeat(auto-fill, minmax(min(100%, ${minWidth}px), 1fr))` }}
    >
      {items.map(children)}
    </div>
  );
}
