import type { Product } from '../api/types';
import { formatPercent, formatPrice, percentChange } from '../format';
import './TrendingList.css';

interface TrendingListProps {
  products: Product[] | undefined;
  onOpen: (productId: string) => void;
}

export function TrendingList({ products, onOpen }: TrendingListProps) {
  const topScore = Math.max(1, ...(products ?? []).map((product) => product.demandScore ?? 0));

  return (
    <section className="trending" aria-labelledby="trending-title">
      <div className="trending__heading">
        <h2 id="trending-title">Trending now</h2>
        <span className="trending__hint">Highest demand score of the last 15 minutes</span>
      </div>

      {products === undefined && <p className="muted">Loading trending products…</p>}

      {products?.length === 0 && (
        <p className="trending__empty">No demand right now. Click Buy on any product and it shows up here within a minute.</p>
      )}

      {products && products.length > 0 && (
        <ol className="trending__list">
          {products.map((product, index) => {
            const score = product.demandScore ?? 0;
            const vsBase = percentChange(product.basePrice, product.currentPrice);
            const direction = vsBase > 0.05 ? 'up' : vsBase < -0.05 ? 'down' : 'flat';
            return (
              <li key={product.productId}>
                <button type="button" className="trending__item" onClick={() => onOpen(product.productId)}>
                  <span className="trending__rank">{index + 1}</span>
                  <span className="trending__body">
                    <span className="trending__name">{product.name}</span>
                    <span className="trending__bar" aria-hidden="true">
                      <span className="trending__bar-fill" style={{ width: `${(score / topScore) * 100}%` }} />
                    </span>
                    <span className="trending__meta">
                      <span>Score {score}</span>
                      <span className={`trending__price trending__price--${direction}`}>
                        {formatPrice(product.currentPrice)}
                        {direction !== 'flat' && ` ${direction === 'up' ? '↑' : '↓'} ${formatPercent(vsBase)}`}
                      </span>
                    </span>
                  </span>
                </button>
              </li>
            );
          })}
        </ol>
      )}
    </section>
  );
}
