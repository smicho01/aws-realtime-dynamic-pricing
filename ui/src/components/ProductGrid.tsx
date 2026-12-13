import type { Product } from '../api/types';
import type { PriceMove } from '../hooks/usePriceMoves';
import { ProductCard } from './ProductCard';

interface ProductGridProps {
  products: Product[];
  moves: ReadonlyMap<string, PriceMove>;
}

export function ProductGrid({ products, moves }: ProductGridProps) {
  const sorted = [...products].sort((left, right) => left.productId.localeCompare(right.productId));
  return (
    <section className="grid" aria-label="Products">
      {sorted.map((product) => (
        <ProductCard key={product.productId} product={product} move={moves.get(product.productId)} />
      ))}
    </section>
  );
}
