import type { BatchPublishResult, DemandHistory, PriceHistory, Product, ShopperEvent } from './types';

// The Vite dev server forwards /api to the API and adds the access token there (dev-server/apiProxy.ts),
// so the browser never holds a secret or a token.
export const apiUrl = '/api';

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status?: number,
  ) {
    super(message);
    this.name = 'ApiError';
  }
}

async function request(path: string, init: RequestInit = {}): Promise<Response> {
  try {
    return await fetch(`${apiUrl}${path}`, {
      ...init,
      headers: { Accept: 'application/json', ...init.headers },
    });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') {
      throw error;
    }
    throw new ApiError('Cannot reach the dev server');
  }
}

async function getJson<T>(path: string, signal?: AbortSignal): Promise<T> {
  const response = await request(path, { signal });
  if (!response.ok) {
    throw new ApiError(`GET ${path} answered ${response.status}`, response.status);
  }
  return (await response.json()) as T;
}

export function fetchProducts(signal?: AbortSignal): Promise<Product[]> {
  return getJson<Product[]>('/products', signal);
}

export function fetchTrending(limit: number, signal?: AbortSignal): Promise<Product[]> {
  return getJson<Product[]>(`/products/trending?limit=${limit}`, signal);
}

export function fetchDemand(productId: string, minutes: number, signal?: AbortSignal): Promise<DemandHistory> {
  return getJson<DemandHistory>(`/products/${encodeURIComponent(productId)}/demand?minutes=${minutes}`, signal);
}

export function fetchPriceHistory(productId: string, hours: number, signal?: AbortSignal): Promise<PriceHistory> {
  return getJson<PriceHistory>(`/products/${encodeURIComponent(productId)}/price-history?hours=${hours}`, signal);
}

const maxSendAttempts = 3;

// A 503 means some events were rejected after the API's own retries; the same batch with the same
// event ids is safe to send again because duplicates are skipped downstream.
export async function sendEvents(events: ShopperEvent[]): Promise<BatchPublishResult> {
  const body = JSON.stringify(events);
  for (let attempt = 1; ; attempt++) {
    const response = await request('/events', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body,
    });
    if (response.status === 202) {
      return (await response.json()) as BatchPublishResult;
    }
    if (response.status !== 503 || attempt === maxSendAttempts) {
      throw new ApiError(`POST /events answered ${response.status}`, response.status);
    }
    await new Promise((resolve) => setTimeout(resolve, 300 * attempt));
  }
}
