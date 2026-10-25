import type { ReactNode } from 'react';
import { Link } from 'react-router';

export function ActionLink({ to, children, secondary = false }: {
  to: string; children: ReactNode; secondary?: boolean;
}) {
  return <Link className={`action${secondary ? ' action-secondary' : ''}`} to={to}>{children}<span aria-hidden="true">↗</span></Link>;
}
