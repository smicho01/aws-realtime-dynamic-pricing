const priceFormat = new Intl.NumberFormat('en-GB', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const timeFormat = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
const clockFormat = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' });

export const formatPrice = (value: number): string => priceFormat.format(value);

export const formatTime = (value: Date | string | number): string => timeFormat.format(new Date(value));

export const formatClock = (value: Date | string | number): string => clockFormat.format(new Date(value));

export function percentChange(from: number, to: number): number {
  return from === 0 ? 0 : ((to - from) / from) * 100;
}

export function formatPercent(value: number): string {
  return `${Math.abs(value).toFixed(1)} %`;
}
