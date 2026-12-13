import { fetchProducts, apiUrl } from './api/client';
import { Header } from './components/Header';
import { ProductGrid } from './components/ProductGrid';
import { usePolling } from './hooks/usePolling';
import { usePriceMoves } from './hooks/usePriceMoves';

const pricePollIntervalMs = 5_000;

export function App() {
  const { data: products, error, lastSuccessAt } = usePolling(fetchProducts, pricePollIntervalMs);
  const moves = usePriceMoves(products);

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
            {error.message}. Check that the API is running and that VITE_API_URL in ui/.env.local points to it ({apiUrl}).
          </div>
        )}

        {products === undefined && !error && <p className="muted">Loading products…</p>}
        {products && <ProductGrid products={products} moves={moves} />}
      </main>
    </div>
  );
}
