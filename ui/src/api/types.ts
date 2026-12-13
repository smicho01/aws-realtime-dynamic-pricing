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
