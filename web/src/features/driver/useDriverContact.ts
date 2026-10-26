import { useEffect, useState } from 'react';
import { ApiError } from '../../shared/api/http';
import type { AuthSession } from '../auth/session';
import { driverMessage } from './api';
import { readContact, type CustomerContact, type Ride } from './fulfillment';

// A contact response is valid only for the exact read snapshot which requested it.
// A newer active read, command, visibility change or session boundary detaches it.
export function useDriverContact(session: AuthSession, ride: Ride | null, onDenied: (message: string) => void) {
  const [state, setState] = useState<{ source: Ride; value: CustomerContact | null; error: string } | null>(null);
  useEffect(() => {
    const c = new AbortController(); let alive = true;
    setState(null);
    if (ride) void readContact(session, ride.bookingId, c.signal).then(value => {
      if (alive && !c.signal.aborted) setState({ source: ride, value, error: '' });
    }).catch(e => {
      if (!alive || c.signal.aborted) return;
      setState({ source: ride, value: null, error: driverMessage(e) });
      if (e instanceof ApiError && [401, 403].includes(e.status)) onDenied(driverMessage(e));
    });
    return () => { alive = false; c.abort(); };
  }, [session, ride, onDenied]);
  return state?.source === ride ? state : null;
}
