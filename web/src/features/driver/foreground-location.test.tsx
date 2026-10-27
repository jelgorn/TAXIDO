import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { AuthSession } from '../auth/session';
import { DriverWorkspace } from './DriverWorkspace';
import { driverAccount, profile, vehicle } from '../../test/driver-fixtures';

const session = new AuthSession();
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ session, generation: 1, identity: { accountId: driverAccount } }) }));
const watch = vi.fn(() => 7), clear = vi.fn();
beforeEach(() => {
  watch.mockClear(); clear.mockClear(); vi.stubGlobal('isSecureContext', true);
  Object.defineProperty(navigator, 'geolocation', { configurable: true, value: { watchPosition: watch, clearWatch: clear } });
  vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  vi.spyOn(session, 'getSnapshot').mockReturnValue({ status: 'authenticated', generation: 1, identity: { accountId: driverAccount, email: 'synthetic@example.test', roles: ['DRIVER'] }, issue: null, logoutPending: false });
  vi.spyOn(session, 'request').mockImplementation(async path => path === '/drivers/me' ? { ...profile, online: true } : path === '/drivers/me/active-vehicle' ? vehicle : null);
});
it('one foreground owner retains explicit consent between dashboard and offers and clears it outside that scope', async () => {
  render(<MemoryRouter initialEntries={['/vodic']}><Routes><Route path="vodic" element={<DriverWorkspace />}><Route index element={<p>Dashboard</p>} /><Route path="ponuky" element={<p>Offers</p>} /><Route path="aktivna-jazda" element={<p>Ride</p>} /></Route><Route path="ucet" element={<Link to="/vodic">Return</Link>} /></Routes><Link to="/ucet">Leave</Link></MemoryRouter>);
  const consent = await screen.findByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS' });
  await waitFor(() => expect(consent).toBeEnabled()); expect(watch).not.toHaveBeenCalled();
  fireEvent.click(consent); expect(watch).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('link', { name: 'Ponuky jázd' })); await screen.findByText('Offers');
  expect(screen.getAllByRole('heading', { name: 'GPS pre automatické párovanie' })).toHaveLength(1);
  expect(screen.getByRole('button', { name: 'Zastaviť zdieľanie GPS' })).toBeEnabled(); expect(watch).toHaveBeenCalledOnce(); expect(clear).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('link', { name: 'Aktívna jazda' })); await screen.findByText('Ride'); expect(clear).toHaveBeenCalledWith(7);
  fireEvent.click(screen.getByRole('link', { name: 'Profil a dostupnosť' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS' })).toBeEnabled()); expect(watch).toHaveBeenCalledOnce();
  fireEvent.click(screen.getByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS' })); fireEvent.click(screen.getByRole('link', { name: 'Leave' }));
  await screen.findByRole('link', { name: 'Return' }); expect(clear).toHaveBeenCalledTimes(2);
  fireEvent.click(screen.getByRole('link', { name: 'Return' })); await screen.findByRole('button', { name: 'Súhlasím a zapnúť zdieľanie GPS' }); expect(watch).toHaveBeenCalledTimes(2);
});
