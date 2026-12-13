import { useEffect, useRef, useState } from 'react';
import { sendEvents } from '../api/client';
import { createShopperEvent } from '../api/session';
import type { ShopperEventType } from '../api/types';
import './ShopperActions.css';

interface ActionDefinition {
  type: ShopperEventType;
  label: string;
  weight: number;
}

const actions: ActionDefinition[] = [
  { type: 'view', label: 'View', weight: 1 },
  { type: 'cart', label: 'Cart', weight: 3 },
  { type: 'order', label: 'Buy', weight: 10 },
];

type Feedback =
  | { kind: 'sent'; text: string; key: number }
  | { kind: 'error'; text: string; key: number };

const feedbackVisibleMs = 2_000;

interface ShopperActionsProps {
  productId: string;
}

export function ShopperActions({ productId }: ShopperActionsProps) {
  const [pending, setPending] = useState<ShopperEventType | undefined>();
  const [feedback, setFeedback] = useState<Feedback | undefined>();
  const [demandSent, setDemandSent] = useState(0);
  const hideTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  useEffect(() => () => clearTimeout(hideTimer.current), []);

  const showFeedback = (next: Feedback) => {
    setFeedback(next);
    clearTimeout(hideTimer.current);
    hideTimer.current = setTimeout(() => setFeedback(undefined), feedbackVisibleMs);
  };

  const send = async (action: ActionDefinition) => {
    setPending(action.type);
    try {
      await sendEvents([createShopperEvent(productId, action.type)]);
      setDemandSent((total) => total + action.weight);
      showFeedback({ kind: 'sent', text: `${action.label} sent, +${action.weight}`, key: Date.now() });
    } catch (error) {
      showFeedback({ kind: 'error', text: (error as Error).message, key: Date.now() });
    } finally {
      setPending(undefined);
    }
  };

  return (
    <div className="actions">
      <div className="actions__buttons">
        {actions.map((action) => (
          <button
            key={action.type}
            type="button"
            className={`actions__button ${action.type === 'order' ? 'actions__button--primary' : ''}`}
            disabled={pending !== undefined}
            onClick={() => void send(action)}
          >
            {action.label}
            <span className="actions__weight">+{action.weight}</span>
          </button>
        ))}
      </div>
      <div className="actions__status" aria-live="polite">
        {feedback ? (
          <span key={feedback.key} className={`actions__feedback actions__feedback--${feedback.kind}`}>
            {feedback.kind === 'sent' ? '✓ ' : ''}
            {feedback.text}
          </span>
        ) : (
          demandSent > 0 && <span className="actions__total">You added {demandSent} to demand</span>
        )}
      </div>
    </div>
  );
}
