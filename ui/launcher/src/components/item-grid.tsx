import type { ReactNode } from 'react';

type Props<T> = {
  items: readonly T[];
  children: (item: T, index: number) => ReactNode;
  minWidth?: number;
  columns?: number;
};

export function ItemGrid<T>({ items, children, minWidth = 300, columns }: Props<T>) {
  return (
    <div
      className="item-grid"
      style={{ gridTemplateColumns: columns ? `repeat(${columns}, minmax(0, 1fr))` : `repeat(auto-fill, minmax(min(100%, ${minWidth}px), 1fr))` }}
    >
      {items.map(children)}
    </div>
  );
}
