import { act, fireEvent, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { CandidatePanel } from './CandidatePanel';

const session = new AuthSession();
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ session, generation: 1 }) }));
it('aborts takeover on booking change and cannot show an old receipt in the new booking', async () => {
  const one = '10000000-0000-4000-8000-000000000001', two = '20000000-0000-4000-8000-000000000002';
  let resolve!: (value: unknown) => void, signal: AbortSignal | undefined;
  vi.spyOn(session, 'request').mockImplementation(async (path, options) => {
    if (path.endsWith('/manual-takeover')) { signal = options?.signal; return new Promise(done => { resolve = done; }); }
    return { ready: true, unavailableReason: null, items: [], nextCursor: null };
  });
  const props = { locked: false, onDenied: vi.fn(), onChoose: vi.fn() }, view = render(<CandidatePanel bookingId={one} {...props} />);
  fireEvent.click(screen.getByRole('button', { name: 'Prevziať manuálne' })); expect(screen.getByRole('button', { name: 'Prevziať manuálne' })).toBeDisabled();
  view.rerender(<CandidatePanel bookingId={two} {...props} />); expect(signal?.aborted).toBe(true);
  await act(async () => resolve({ bookingId: one, mode: 'MANUAL_TAKEOVER', changed: true }));
  expect(screen.queryByText('Objednávka je v manuálnom režime.')).not.toBeInTheDocument(); expect(screen.getByRole('button', { name: 'Prevziať manuálne' })).toBeEnabled();
});
