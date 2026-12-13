import type { ShopperEvent, ShopperEventType } from './types';

const sessionStorageKey = 'pulse.sessionId';

// Anonymous id per browser tab, never personal data, as the event contract requires.
function currentSessionId(): string {
  const existing = sessionStorage.getItem(sessionStorageKey);
  if (existing) return existing;
  const created = `ui-${crypto.randomUUID().slice(0, 8)}`;
  sessionStorage.setItem(sessionStorageKey, created);
  return created;
}

export function createShopperEvent(productId: string, type: ShopperEventType): ShopperEvent {
  return {
    eventId: crypto.randomUUID(),
    occurredAt: new Date().toISOString(),
    productId,
    sessionId: currentSessionId(),
    type,
  };
}
