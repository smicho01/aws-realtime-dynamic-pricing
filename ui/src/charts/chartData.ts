import type { DemandMinute, PriceHistory } from '../api/types';

export interface PricePoint {
  time: number;
  price: number;
  direction?: 'up' | 'down';
}

// Turns the change list into a step series that starts at the window start and ends now,
// so a product whose price did not move still draws a flat line at its current price.
export function toPricePoints(history: PriceHistory, windowStart: number, now: number): PricePoint[] {
  const changes = history.changes
    .map((change) => ({ ...change, time: Date.parse(change.changedAt) }))
    .sort((left, right) => left.time - right.time);

  const before = changes.filter((change) => change.time < windowStart);
  const inside = changes.filter((change) => change.time >= windowStart && change.time <= now);
  const startPrice = before.at(-1)?.newPrice ?? inside[0]?.previousPrice ?? history.currentPrice;

  return [
    { time: windowStart, price: startPrice },
    ...inside.map((change) => ({
      time: change.time,
      price: change.newPrice,
      direction: change.newPrice > change.previousPrice ? ('up' as const) : ('down' as const),
    })),
    { time: now, price: history.currentPrice },
  ];
}

export interface DemandBar extends DemandMinute {
  time: number;
}

export function toDemandBars(minutes: DemandMinute[]): DemandBar[] {
  return minutes.map((minute) => ({ ...minute, time: Date.parse(minute.minute) }));
}

export function timeTicks(windowStart: number, now: number, count = 5): number[] {
  const step = (now - windowStart) / (count - 1);
  return Array.from({ length: count }, (_, index) => Math.round(windowStart + index * step));
}
