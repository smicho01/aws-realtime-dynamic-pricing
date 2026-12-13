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
