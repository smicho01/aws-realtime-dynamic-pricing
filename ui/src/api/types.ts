export interface Product {
  productId: string;
  name: string;
  category: string;
  basePrice: number;
  currentPrice: number;
  stock: number;
  demandScore: number | null;
  priceUpdatedAt: string | null;
  scoreUpdatedAt: string | null;
}

export type ShopperEventType = 'view' | 'cart' | 'order';

export interface ShopperEvent {
  eventId: string;
  occurredAt: string;
  productId: string;
  sessionId: string;
  type: ShopperEventType;
}

export interface BatchPublishResult {
  requested: number;
  succeeded: number;
  failed: number;
  retried: number;
}

export interface DemandMinute {
  minute: string;
  views: number;
  carts: number;
  orders: number;
  score: number;
}

export interface DemandHistory {
  productId: string;
  minutes: DemandMinute[];
}

export interface PriceChange {
  changedAt: string;
  previousPrice: number;
  newPrice: number;
  targetPrice: number;
  demandScore: number;
  outcome: 'PRICE_RAISED' | 'PRICE_LOWERED';
  reason: string;
}

export interface PriceHistory {
  productId: string;
  basePrice: number;
  currentPrice: number;
  from: string;
  changes: PriceChange[];
}
