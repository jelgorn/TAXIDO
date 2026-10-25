import { useLayoutEffect, useRef, useState } from 'react';
import { useLocation, useNavigationType } from 'react-router';

export function RouteAnnouncer() {
  const { key, pathname } = useLocation();
  const navigationType = useNavigationType();
  const positions = useRef(new Map<string, number>());
  const [announcement, setAnnouncement] = useState('');

  useLayoutEffect(() => {
    const heading = document.querySelector<HTMLHeadingElement>('main h1');
    const title = heading?.textContent ?? 'TAXIDO';
    document.title = `${title} · TAXIDO`;
    setAnnouncement(title);
    heading?.focus({ preventScroll: true });
    window.scrollTo({ top: navigationType === 'POP' ? positions.current.get(key) ?? 0 : 0, behavior: 'instant' });
    const savedPositions = positions.current;
    return () => { savedPositions.set(key, window.scrollY); };
  }, [key, pathname, navigationType]);

  return <div className="visually-hidden" aria-live="polite" aria-atomic="true">{announcement}</div>;
}
