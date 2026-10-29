import type { ButtonHTMLAttributes } from 'react';
import './components.css';

export type TaxidoButtonProps = Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'children'> & {
  label: string;
  variant?: 'primary' | 'secondary' | 'text' | 'destructive';
  loading?: boolean;
};

/** Presentation only. Navigation uses a real link; feature owners control loading. */
export function TaxidoButton({ label, variant = 'primary', loading = false, disabled = false,
  type = 'button', className = '', ...props }: TaxidoButtonProps) {
  return <button {...props} type={type} className={`tx-button tx-button--${variant} ${className}`}
    disabled={disabled || loading} aria-busy={loading || undefined}>
    <span>{loading ? `${label} · Načítava sa` : label}</span>
  </button>;
}
