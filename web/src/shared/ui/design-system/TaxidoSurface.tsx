import type { HTMLAttributes } from 'react';
import './components.css';

/** Opt-in host: does not import legacy global CSS or affect existing routes. */
export function TaxidoSurface({ theme, className = '', ...props }:
  HTMLAttributes<HTMLDivElement> & { theme: 'light' | 'dark' }) {
  return <div {...props} data-tx-theme={theme} className={`tx-theme tx-surface ${className}`} />;
}
