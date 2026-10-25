import type { ReactNode } from 'react';

export function AvailabilityNotice({ children }: { children: ReactNode }) {
  return <p className="availability"><span className="status-dot" aria-hidden="true" />{children}</p>;
}
