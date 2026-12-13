import { useEffect, useRef, useState } from 'react';
import type { Product } from '../api/types';

export interface PriceMove {
  direction: 'up' | 'down';
  previousPrice: number;
  seenAt: number;
}

// Remembers, per product, the last price change seen since the page was opened.
export function usePriceMoves(products: Product[] | undefined): ReadonlyMap<string, PriceMove> {
  const lastPrices = useRef(new Map<string, number>());
  const [moves, setMoves] = useState<ReadonlyMap<string, PriceMove>>(new Map());

  useEffect(() => {
    if (!products) return;
    const newMoves = new Map<string, PriceMove>();
    for (const product of products) {
      const lastPrice = lastPrices.current.get(product.productId);
      if (lastPrice !== undefined && lastPrice !== product.currentPrice) {
        newMoves.set(product.productId, {
          direction: product.currentPrice > lastPrice ? 'up' : 'down',
          previousPrice: lastPrice,
          seenAt: Date.now(),
        });
      }
      lastPrices.current.set(product.productId, product.currentPrice);
    }
    if (newMoves.size > 0) {
      setMoves((previous) => new Map([...previous, ...newMoves]));
    }
  }, [products]);

  return moves;
}
