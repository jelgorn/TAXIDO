import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, it, vi } from 'vitest';
import { TaxidoButton } from './TaxidoButton';

it('is a native non-submit button with keyboard activation and forwarded form attributes', async () => {
  const activate = vi.fn();
  render(<TaxidoButton label="Pokračovať" onClick={activate} name="choice" value="next" />);
  const button = screen.getByRole('button', { name: 'Pokračovať' });
  expect(button).toHaveAttribute('type', 'button');
  expect(button).toHaveAttribute('name', 'choice');
  const user = userEvent.setup();
  await user.tab(); expect(button).toHaveFocus();
  await user.keyboard('{Enter}'); await user.keyboard(' ');
  expect(activate).toHaveBeenCalledTimes(2);
  expect(screen.queryByRole('link')).toBeNull();
});

it.each(['primary', 'secondary', 'text', 'destructive'] as const)('blocks activation while loading or disabled: %s', async variant => {
  const activate = vi.fn();
  const { rerender } = render(<TaxidoButton label="Potvrdiť" variant={variant} loading onClick={activate} />);
  const busy = screen.getByRole('button', { name: 'Potvrdiť · Načítava sa' });
  expect(busy).toBeDisabled(); expect(busy).toHaveAttribute('aria-busy', 'true');
  await userEvent.click(busy); expect(activate).not.toHaveBeenCalled();
  rerender(<TaxidoButton label="Potvrdiť" variant={variant} disabled onClick={activate} />);
  const disabled = screen.getByRole('button', { name: 'Potvrdiť' });
  expect(disabled).toBeDisabled(); expect(disabled).not.toHaveAttribute('aria-busy');
  await userEvent.click(disabled); expect(activate).not.toHaveBeenCalled();
  rerender(<TaxidoButton label="Potvrdiť" variant={variant} type="submit" onClick={activate} />);
  expect(screen.getByRole('button')).toHaveAttribute('type', 'submit');
  await userEvent.click(screen.getByRole('button')); expect(activate).toHaveBeenCalledOnce();
});
