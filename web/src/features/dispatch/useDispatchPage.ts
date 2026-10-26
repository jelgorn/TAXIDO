import { useEffect, useRef, useState } from 'react';
import { ApiError } from '../../shared/api/http';
import { errorText, invalid, type Page } from './api';

// Both server lists have the same bounded, opaque cursor traversal. Each mounted list owns its requests.
export function useDispatchPage<T, P extends Page<T>>(read: (signal: AbortSignal, cursor?: string) => Promise<P>, id: (item: T) => string, onDenied: (message: string) => void) {
  const [state, setState] = useState<{ page: P | null; busy: boolean; error: string }>({ page: null, busy: true, error: '' });
  const refresh = useRef<() => void>(() => {}), more = useRef<() => void>(() => {});
  useEffect(() => {
    let alive = true, busy = false, page: P | null = null;
    const controller = new AbortController(), used = new Set<string>();
    async function load(first: boolean) {
      if (busy || !alive) return;
      const after = first ? undefined : page?.nextCursor;
      if (!first && (!after || used.has(after))) return;
      busy = true;
      if (first) { page = null; used.clear(); }
      setState({ page, busy: true, error: '' });
      try {
        const result = await read(controller.signal, after ?? undefined);
        if (!alive) return;
        if (after) used.add(after);
        if (result.nextCursor && (result.nextCursor === after || used.has(result.nextCursor))) throw invalid();
        const merged = new Map<string, T>();
        page?.items.forEach(item => merged.set(id(item), item));
        result.items.forEach(item => merged.set(id(item), item));
        page = { ...result, items: [...merged.values()] };
        setState({ page, busy: false, error: '' });
      } catch (error) {
        if (!alive) return;
        if (error instanceof ApiError && [401, 403].includes(error.status)) { onDenied(errorText(error)); return; }
        // Failed reads invalidate eligibility, including previously loaded pages.
        page = null;
        setState({ page: null, busy: false, error: errorText(error) });
      } finally { busy = false; }
    }
    refresh.current = () => { void load(true); }; more.current = () => { void load(false); };
    void load(true);
    return () => { alive = false; controller.abort(); refresh.current = () => {}; more.current = () => {}; };
  }, [read, id, onDenied]);
  return { ...state, refresh: () => refresh.current(), more: () => more.current() };
}
