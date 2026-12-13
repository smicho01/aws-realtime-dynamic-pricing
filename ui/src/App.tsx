import { lazy, Suspense, useCallback, useState } from 'react';
import { fetchProducts, fetchTrending } from './api/client';
import { Header } from './components/Header';
import { ProductGrid } from './components/ProductGrid';
import { TrendingList } from './components/TrendingList';
import { usePolling } from './hooks/usePolling';
import { usePriceMoves } from './hooks/usePriceMoves';

// The charts library is large, so it loads only when someone opens a product.
const ProductDetail = lazy(() => import('./components/ProductDetail').then((module) => ({ default: module.ProductDetail })));

const pricePollIntervalMs = 5_000;
const trendingLimit = 5;
const loadTrending = (signal: AbortSignal) => fetchTrending(trendingLimit, signal);

export function App() {
  const { data: products, error, lastSuccessAt } = usePolling(fetchProducts, pricePollIntervalMs);
  const { data: trending } = usePolling(loadTrending, pricePollIntervalMs);
  const moves = usePriceMoves(products);
  const [selectedProductId, setSelectedProductId] = useState<string | undefined>();
  const closeDetail = useCallback(() => setSelectedProductId(undefined), []);
  const selectedProduct = products?.find((product) => product.productId === selectedProductId);

  return (
    <div className="app">
      <Header connected={!error && products !== undefined} lastSuccessAt={lastSuccessAt} />
      <main className="page">
        <div className="page__heading">
          <h1>Live prices</h1>
          <p>Prices follow the last 15 minutes of demand. This page checks for new prices every 5 seconds.</p>
        </div>

        {error && (
          <div className="banner" role="alert">
            {error.message}. Check that the API is deployed and that the UI was started with ./scripts/run-ui.sh &lt;environment&gt;.
          </div>
        )}

        {!error && <TrendingList products={trending} onOpen={setSelectedProductId} />}

        {products === undefined && !error && <p className="muted">Loading products…</p>}
        {products && <ProductGrid products={products} moves={moves} onOpen={setSelectedProductId} />}
      </main>

      {selectedProduct && (
        <Suspense fallback={null}>
          <ProductDetail product={selectedProduct} onClose={closeDetail} />
        </Suspense>
      )}
    </div>
  );
}
