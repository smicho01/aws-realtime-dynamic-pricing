import { useEffect, useRef, useState } from 'react';

export interface PollingState<T> {
  data: T | undefined;
  error: Error | undefined;
  lastSuccessAt: Date | undefined;
}

const emptyState = { data: undefined, error: undefined, lastSuccessAt: undefined };

// Waits for each request to finish before scheduling the next one, and pauses while the tab is hidden.
// A new requestKey (for example another product or range) drops the old data and loads at once.
export function usePolling<T>(
  load: (signal: AbortSignal) => Promise<T>,
  intervalMs: number,
  requestKey = '',
): PollingState<T> {
  const [state, setState] = useState<PollingState<T>>(emptyState);
  const loadRef = useRef(load);
  loadRef.current = load;

  useEffect(() => {
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    setState(emptyState);

    const tick = async () => {
      if (document.visibilityState === 'visible') {
        try {
          const data = await loadRef.current(controller.signal);
          setState({ data, error: undefined, lastSuccessAt: new Date() });
        } catch (error) {
          if (controller.signal.aborted) return;
          setState((previous) => ({ ...previous, error: error as Error }));
        }
      }
      if (!controller.signal.aborted) {
        timer = setTimeout(tick, intervalMs);
      }
    };

    const refreshWhenVisible = () => {
      if (document.visibilityState === 'visible') {
        clearTimeout(timer);
        void tick();
      }
    };

    void tick();
    document.addEventListener('visibilitychange', refreshWhenVisible);
    return () => {
      controller.abort();
      clearTimeout(timer);
      document.removeEventListener('visibilitychange', refreshWhenVisible);
    };
  }, [intervalMs, requestKey]);

  return state;
}
