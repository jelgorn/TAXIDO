import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../shared/api/http';
import { driverMessage } from './api';

export const OFFER_POLL_MS = 10_000;
export function useDriverRead<T>(read: (signal: AbortSignal) => Promise<T>, onDenied: (message: string) => void, poll = false, paused = false) {
  const [state, setState] = useState<{ value: T | null; fresh: boolean; busy: boolean; error: string; source: typeof read | null }>({ value: null, fresh: false, busy: true, error: '', source: null });
  const refresh = useRef<() => void>(() => {});
  useEffect(() => {
    let alive = true, flight: Promise<void> | null = null, failures = 0, blocked = false;
    let timer: ReturnType<typeof setTimeout> | undefined, controller: AbortController | undefined;
    const clear = () => { clearTimeout(timer); timer = undefined; };
    function schedule() {
      clear();
      if (alive && poll && !paused && !document.hidden && !blocked) timer = setTimeout(() => { void load(); }, Math.min(60_000, OFFER_POLL_MS * 2 ** Math.min(failures, 3)));
    }
    function load(): Promise<void> {
      if (flight) return flight;
      if (!alive || paused || document.hidden) return Promise.resolve();
      clear(); const c = new AbortController(); controller = c;
      setState(before => ({ ...before, fresh: false, busy: true }));
      flight = (async () => {
        try {
          const value = await read(c.signal);
          if (!alive || c.signal.aborted) return;
          failures = 0; blocked = false; setState({ value, fresh: true, busy: false, error: '', source: read });
        } catch (e) {
          if (!alive || c.signal.aborted) return;
          failures++; blocked = e instanceof ApiError && [401, 403, 404].includes(e.status);
          setState(before => ({ value: blocked || before.source !== read ? null : before.value, fresh: false, busy: false, error: driverMessage(e), source: read }));
          if (e instanceof ApiError && [401, 403].includes(e.status)) onDenied(driverMessage(e));
        }
      })().finally(() => { flight = null; if (alive) schedule(); });
      return flight;
    }
    const resume = () => {
      clear();
      if (document.hidden) { controller?.abort(); setState(before => ({ ...before, fresh: false, busy: false })); }
      else void (flight ?? Promise.resolve()).then(() => { if (alive) void load(); });
    };
    refresh.current = () => { blocked = false; void load(); };
    if (!paused) void load(); else setState(before => ({ ...before, fresh: false, busy: false }));
    document.addEventListener('visibilitychange', resume); window.addEventListener('online', resume);
    return () => { alive = false; clear(); controller?.abort(); document.removeEventListener('visibilitychange', resume); window.removeEventListener('online', resume); refresh.current = () => {}; };
  }, [read, onDenied, poll, paused]);
  return { value: state.source === read ? state.value : null, fresh: state.source === read && state.fresh && !paused, busy: state.busy, error: state.source === read ? state.error : '', refresh: () => refresh.current() };
}
