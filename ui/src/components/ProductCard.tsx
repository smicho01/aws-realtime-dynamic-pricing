import type { Product } from '../api/types';
import type { PriceMove } from '../hooks/usePriceMoves';
import { formatPercent, formatPrice, formatTime, percentChange } from '../format';
import { ShopperActions } from './ShopperActions';
import './ProductCard.css';

interface ProductCardProps {
  product: Product;
  move: PriceMove | undefined;
  onOpen: (productId: string) => void;
}

export function ProductCard({ product, move, onOpen }: ProductCardProps) {
  const vsBase = percentChange(product.basePrice, product.currentPrice);
  const vsBaseClass = vsBase > 0.05 ? 'up' : vsBase < -0.05 ? 'down' : 'flat';

  return (
    <article className="card">
      <div className="card__top">
        <span className="card__category">{product.category}</span>
        <span className="card__id">{product.productId}</span>
      </div>
      <h2 className="card__name">
        <button type="button" className="card__open" onClick={() => onOpen(product.productId)}>
          {product.name}
        </button>
      </h2>

      <div className="card__price-row">
        <span
          key={move?.seenAt ?? 'initial'}
          className={`card__price ${move ? `card__price--${move.direction} flash` : ''}`}
        >
          {move && <span aria-label={move.direction === 'up' ? 'Price went up' : 'Price went down'}>{move.direction === 'up' ? '↑' : '↓'} </span>}
          {formatPrice(product.currentPrice)}
        </span>
        <span className={`pill pill--${vsBaseClass}`} title="Current price against the base price">
          {vsBaseClass === 'up' ? '↑ ' : vsBaseClass === 'down' ? '↓ ' : ''}
          {formatPercent(vsBase)} vs base
        </span>
      </div>

      <div className="card__meta">
        <span>Base {formatPrice(product.basePrice)}</span>
        {move ? (
          <span className={`card__move card__move--${move.direction}`}>
            was {formatPrice(move.previousPrice)} · {formatTime(new Date(move.seenAt))}
          </span>
        ) : (
          <span>Demand {product.demandScore ?? 0}</span>
        )}
      </div>

      <ShopperActions productId={product.productId} />
    </article>
  );
}
