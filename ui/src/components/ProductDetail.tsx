import { useEffect, useState } from 'react';
import { fetchDemand, fetchPriceHistory } from '../api/client';
import type { Product } from '../api/types';
import { DemandChart } from '../charts/DemandChart';
import { PriceChart } from '../charts/PriceChart';
import { toDemandBars, toPricePoints } from '../charts/chartData';
import { formatPercent, formatPrice, formatTime, percentChange } from '../format';
import { usePolling } from '../hooks/usePolling';
import { ShopperActions } from './ShopperActions';
import './ProductDetail.css';

const ranges = [
  { label: '15 min', minutes: 15 },
  { label: '1 hour', minutes: 60 },
  { label: '2 hours', minutes: 120 },
] as const;

const chartPollIntervalMs = 10_000;
const recentChangesShown = 5;

interface ProductDetailProps {
  product: Product;
  onClose: () => void;
}

export function ProductDetail({ product, onClose }: ProductDetailProps) {
  const [rangeMinutes, setRangeMinutes] = useState<number>(60);
  const requestKey = `${product.productId}:${rangeMinutes}`;

  const demand = usePolling(
    (signal) => fetchDemand(product.productId, rangeMinutes, signal),
    chartPollIntervalMs,
    requestKey,
  );
  const priceHistory = usePolling(
    (signal) => fetchPriceHistory(product.productId, Math.ceil(rangeMinutes / 60), signal),
    chartPollIntervalMs,
    requestKey,
  );

  useEffect(() => {
    const closeOnEscape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    document.addEventListener('keydown', closeOnEscape);
    return () => document.removeEventListener('keydown', closeOnEscape);
  }, [onClose]);

  const now = priceHistory.lastSuccessAt?.getTime() ?? Date.now();
  const windowStart = now - rangeMinutes * 60_000;
  const vsBase = percentChange(product.basePrice, product.currentPrice);
  const recentChanges = [...(priceHistory.data?.changes ?? [])].reverse().slice(0, recentChangesShown);
  const error = demand.error ?? priceHistory.error;

  return (
    <div className="detail-backdrop" onClick={onClose}>
      <aside
        className="detail"
        role="dialog"
        aria-modal="true"
        aria-labelledby="detail-title"
        onClick={(event) => event.stopPropagation()}
      >
        <header className="detail__header">
          <div>
            <span className="detail__eyebrow">
              {product.category} · {product.productId}
            </span>
            <h2 id="detail-title" className="detail__title">
              {product.name}
            </h2>
          </div>
          <button type="button" className="detail__close" onClick={onClose} aria-label="Close details">
            ✕
          </button>
        </header>

        <div className="detail__summary">
          <div className="detail__stat">
            <span className="detail__label">Current price</span>
            <span className="detail__price">{formatPrice(product.currentPrice)}</span>
          </div>
          <div className="detail__stat">
            <span className="detail__label">Against base {formatPrice(product.basePrice)}</span>
            <span className={`detail__delta detail__delta--${vsBase >= 0 ? 'up' : 'down'}`}>
              {vsBase >= 0 ? '↑' : '↓'} {formatPercent(vsBase)}
            </span>
          </div>
          <div className="detail__stat">
            <span className="detail__label">Demand, last 15 min</span>
            <span className="detail__score">{product.demandScore ?? 0}</span>
          </div>
        </div>

        <ShopperActions productId={product.productId} />

        <div className="detail__range" role="group" aria-label="Chart range">
          {ranges.map((range) => (
            <button
              key={range.minutes}
              type="button"
              className={`detail__range-button ${range.minutes === rangeMinutes ? 'detail__range-button--active' : ''}`}
              aria-pressed={range.minutes === rangeMinutes}
              onClick={() => setRangeMinutes(range.minutes)}
            >
              {range.label}
            </button>
          ))}
        </div>

        {error && (
          <div className="banner" role="alert">
            {error.message}
          </div>
        )}

        <section className="detail__section">
          <h3>Price</h3>
          <p className="detail__hint">Steps are price changes by the pricing job, orange up and blue down.</p>
          {priceHistory.data ? (
            <PriceChart
              points={toPricePoints(priceHistory.data, windowStart, now)}
              basePrice={product.basePrice}
              windowStart={windowStart}
              now={now}
            />
          ) : (
            <p className="muted">Loading price history…</p>
          )}
        </section>

        <section className="detail__section">
          <h3>Demand per minute</h3>
          <p className="detail__hint">Score is views × 1 + carts × 3 + orders × 10.</p>
          {demand.data ? (
            <DemandChart bars={toDemandBars(demand.data.minutes)} windowStart={windowStart} now={now} />
          ) : (
            <p className="muted">Loading demand…</p>
          )}
        </section>

        <section className="detail__section">
          <h3>Why the price changed</h3>
          {recentChanges.length === 0 ? (
            <p className="muted">No price changes in this range.</p>
          ) : (
            <ul className="changes">
              {recentChanges.map((change) => {
                const direction = change.newPrice > change.previousPrice ? 'up' : 'down';
                return (
                  <li key={change.changedAt} className="changes__item">
                    <span className={`changes__icon changes__icon--${direction}`} aria-hidden="true">
                      {direction === 'up' ? '↑' : '↓'}
                    </span>
                    <div className="changes__body">
                      <span className="changes__prices">
                        {formatPrice(change.previousPrice)} → {formatPrice(change.newPrice)}
                      </span>
                      <span className="changes__reason">{change.reason}</span>
                      <span className="changes__time">{formatTime(change.changedAt)}</span>
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      </aside>
    </div>
  );
}
