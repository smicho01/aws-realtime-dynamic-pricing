import { apiUrl } from '../api/client';
import { formatTime } from '../format';

interface HeaderProps {
  connected: boolean;
  lastSuccessAt: Date | undefined;
}

export function Header({ connected, lastSuccessAt }: HeaderProps) {
  return (
    <header className="header">
      <div className="brand">
        <span className="brand__mark" aria-hidden="true" />
        <span>Pulse</span>
      </div>
      <div className={`status ${connected ? 'status--ok' : 'status--down'}`} title={apiUrl}>
        <span className="status__dot" aria-hidden="true" />
        <span>
          {connected ? 'Live' : 'Offline'}
          {lastSuccessAt && <span className="status__time"> · updated {formatTime(lastSuccessAt)}</span>}
        </span>
      </div>
    </header>
  );
}
