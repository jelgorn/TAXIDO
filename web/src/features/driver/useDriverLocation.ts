import { useEffect, useRef, useState } from 'react';
import type { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { sendLocation, type LocationSample } from './location';

export type GpsStatus = 'off' | 'waiting' | 'available' | 'stale' | 'inaccurate' | 'denied' | 'unavailable' | 'error';
export const GPS_UPLOAD_INTERVAL_MS = 5_000;
type Scope = { accountId: string; driverId: string; generation: number; eligible: boolean; ready: boolean };
export function useDriverLocation(session: AuthSession, { accountId, driverId, generation, eligible, ready }: Scope, onDenied: (message: string) => void) {
  const [consent, setConsent] = useState<{ accountId: string; generation: number } | null>(null), [status, setStatus] = useState<GpsStatus>('off');
  const enabled = consent?.accountId === accountId && consent.generation === generation;
  const stopCurrent = useRef<() => void>(() => {});
  const rate = useRef({ scope: `${accountId}:${generation}`, nextAt: 0, lastObserved: -Infinity });
  useEffect(() => {
    let alive = true, watching: number | undefined, flight = false, active = false, epoch = 0;
    if (rate.current.scope !== `${accountId}:${generation}`) rate.current = { scope: `${accountId}:${generation}`, nextAt: 0, lastObserved: -Infinity };
    let queued: LocationSample | null = null, controller: AbortController | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined, expiry: ReturnType<typeof setTimeout> | undefined;
    const current = () => alive && session.getSnapshot().generation === generation && session.getSnapshot().identity?.accountId === accountId && session.getSnapshot().identity?.roles.includes('DRIVER');
    function pause() {
      active = false; epoch++; queued = null; clearTimeout(timer); clearTimeout(expiry); controller?.abort();
      if (watching !== undefined) navigator.geolocation.clearWatch(watching); watching = undefined;
    }
    stopCurrent.current = pause;
    async function flush() {
      if (!current() || !active || flight || !queued) return;
      const delay = rate.current.nextAt - performance.now();
      if (delay > 0) { clearTimeout(timer); timer = setTimeout(() => { void flush(); }, delay); return; }
      const sample = queued; queued = null; rate.current.lastObserved = Date.parse(sample.observedAt);
      const started = performance.now(), ownEpoch = epoch, c = new AbortController(); controller = c; flight = true; rate.current.nextAt = started + GPS_UPLOAD_INTERVAL_MS;
      try {
        const receipt = await sendLocation(session, driverId, sample, c.signal);
        if (!current() || !active || c.signal.aborted || epoch !== ownEpoch) return;
        const remaining = Date.parse(receipt.expiresAt) - Date.parse(receipt.receivedAt) - (performance.now() - started);
        clearTimeout(expiry); setStatus(remaining > 0 ? 'available' : 'stale');
        if (remaining > 0) expiry = setTimeout(() => { if (current() && active) setStatus('stale'); }, remaining);
      } catch (error) {
        if (!current() || !active || c.signal.aborted || epoch !== ownEpoch) return;
        clearTimeout(expiry);
        if (error instanceof ApiError && error.status === 422) rate.current.lastObserved = -Infinity;
        if (error instanceof ApiError && [401, 403].includes(error.status)) { pause(); setConsent(null); onDenied('Overenie vodiča alebo CSRF sa zmenilo. GPS sa automaticky neopakuje.'); }
        else if (error instanceof ApiError && error.code === 'LOCATION_INACCURATE') setStatus('inaccurate');
        else if (error instanceof ApiError && ['LOCATION_STALE', 'LOCATION_OUT_OF_ORDER'].includes(error.code)) setStatus('stale');
        else if (error instanceof ApiError && error.status === 409) { pause(); setConsent(null); setStatus('unavailable'); }
        else { setStatus('error'); if (error instanceof ApiError && error.status === 429) rate.current.nextAt = performance.now() + 15_000; }
      } finally { flight = false; if (current() && active && queued) void flush(); }
    }
    function resume() {
      pause();
      if (!current() || !enabled || !eligible || !ready || document.hidden || !navigator.onLine) {
        if (alive && enabled) setStatus('stale'); return;
      }
      if (!window.isSecureContext || !navigator.geolocation) { setStatus('unavailable'); return; }
      active = true; setStatus('waiting');
      const watchEpoch = epoch;
      watching = navigator.geolocation.watchPosition(position => {
        if (!current() || !active || epoch !== watchEpoch) return;
        const { latitude, longitude, accuracy } = position.coords, observed = new Date(position.timestamp);
        if (![latitude, longitude, accuracy, observed.getTime()].every(Number.isFinite) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180 || accuracy <= 0) { setStatus('inaccurate'); return; }
        if (position.timestamp <= rate.current.lastObserved || queued && position.timestamp <= Date.parse(queued.observedAt)) return;
        queued = { latitude, longitude, accuracyMeters: accuracy, observedAt: observed.toISOString() }; void flush();
      }, error => {
        if (!current() || !active || epoch !== watchEpoch) return;
        if (error.code === 1) { pause(); setStatus('denied'); setConsent(null); } else setStatus('unavailable');
      }, { enableHighAccuracy: true, maximumAge: 0, timeout: 10_000 });
    }
    if (!eligible) { setConsent(null); setStatus('off'); }
    else if (!enabled) setStatus(before => before === 'denied' || before === 'unavailable' ? before : 'off');
    else resume();
    document.addEventListener('visibilitychange', resume); window.addEventListener('offline', resume); window.addEventListener('online', resume);
    return () => { alive = false; pause(); stopCurrent.current = () => {}; document.removeEventListener('visibilitychange', resume); window.removeEventListener('offline', resume); window.removeEventListener('online', resume); };
  }, [session, accountId, driverId, generation, eligible, ready, enabled, onDenied]);
  return { enabled, status: consent && !enabled ? 'off' as const : status, start: () => setConsent({ accountId, generation }), stop: () => { stopCurrent.current(); setConsent(null); } };
}
