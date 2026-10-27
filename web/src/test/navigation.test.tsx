import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useNavigate } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../app/router';

function HistoryControls() {
  const navigate = useNavigate();
  return <><button onClick={() => navigate(-1)}>Test back</button><button onClick={() => navigate(1)}>Test forward</button></>;
}

function renderRoute(path = '/', authenticated = false) {
  const fetchSpy = vi.fn(async (url: string) => {
    if (authenticated && url.startsWith('/api/v1/drivers/me')) {
      if (url.includes('/offers?')) return new Response(JSON.stringify({ items: [], page: 0, size: 20, hasNext: false }));
      return new Response(JSON.stringify({ status: 404, code: url.endsWith('/active-booking') ? 'ACTIVE_BOOKING_NOT_FOUND' : 'DRIVER_NOT_FOUND', message: 'Synthetic fixture' }), { status: 404 });
    }
    if (authenticated && url === '/api/v1/bookings?scope=ACTIVE&limit=20') return new Response(JSON.stringify({ items: [], nextCursor: null }));
    if (authenticated && url === '/api/v1/admin/dispatch/queue?limit=20') return new Response(JSON.stringify({ items: [], nextCursor: null }));
    if (url.endsWith('/google')) return new Response(JSON.stringify({ enabled: false }));
    if (authenticated && url.endsWith('/methods')) return new Response(JSON.stringify({ password: true, google: false }));
    if (url.endsWith('/csrf')) {
      document.cookie = 'TEST_CSRF=synthetic; path=/';
      return new Response(JSON.stringify({ headerName: 'X-Test-CSRF', cookieName: 'TEST_CSRF' }));
    }
    if (authenticated && url.endsWith('/me')) return new Response(JSON.stringify({ accountId: '10000000-0000-4000-8000-000000000001', email: 'synthetic@example.test', roles: ['CUSTOMER', 'DRIVER', 'ADMIN'] }));
    return new Response(JSON.stringify({ status: 401, code: 'UNAUTHENTICATED', message: 'Synthetic test' }), { status: 401 });
  });
  vi.stubGlobal('fetch', fetchSpy);
  render(<MemoryRouter initialEntries={[path]}><AppRoutes /><HistoryControls /></MemoryRouter>);
  return fetchSpy;
}

describe('foundation navigation', () => {
  it.each([
    ['/', 'Vaša cesta sa začína tu.'], ['/jazda', 'Objednať jazdu'],
    ['/pre-vodicov', 'Vaše miesto za volantom.'], ['/ako-to-funguje', 'Od trasy k objednávke.'],
    ['/prihlasenie', 'Ste prihlásený.'], ['/registracia', 'Vytvorte si účet.'], ['/overenie-emailu', 'Overte svoj e-mail'],
    ['/moje-jazdy', 'Moje jazdy'], ['/jazdy/synthetic-id', 'Detail jazdy'], ['/ucet', 'Váš účet'],
    ['/vodic', 'Vodičská zóna'], ['/vodic/ponuky', 'Ponuky jázd'], ['/vodic/aktivna-jazda', 'Aktívna jazda'],
    ['/admin', 'Administráciu pripravujeme.'], ['/admin/dispecing', 'Dispečing'],
    ['/neexistuje', 'Stránku sme nenašli.'], ['/vodic/neexistuje', 'Stránku sme nenašli.'],
  ])('%s has one focused heading, title and only its documented read traffic', async (path, title) => {
    const fetchSpy = renderRoute(path, true);
    await screen.findByRole('heading', { level: 1, name: title });
    expect(screen.getAllByRole('main')).toHaveLength(1);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('heading', { level: 1, name: title })).toHaveFocus();
    expect(document.title).toBe(`${title} · TAXIDO`);
    const driverReads = path === '/vodic' ? ['/drivers/me', '/drivers/me/active-booking', '/drivers/me/vehicles', '/drivers/me/active-vehicle'] : path === '/vodic/ponuky' ? ['/drivers/me', '/drivers/me/active-booking', '/drivers/me/active-vehicle', '/drivers/me/offers?page=0&size=20'] : path === '/vodic/aktivna-jazda' ? ['/drivers/me', '/drivers/me/active-booking'] : [];
    expect(fetchSpy.mock.calls.every(([url]) => url.startsWith('/api/v1/web/auth/') || driverReads.some(read => url === `/api/v1${read}`) || (path === '/jazda' && url === '/map-config.json') || (path === '/moje-jazdy' && url === '/api/v1/bookings?scope=ACTIVE&limit=20') || (path === '/admin/dispecing' && url === '/api/v1/admin/dispatch/queue?limit=20'))).toBe(true);
  });

  it('CTA navigates to the route editor while quotes remain unavailable', async () => {
    const fetchSpy = renderRoute();
    await userEvent.click(within(screen.getByRole('main')).getByRole('link', { name: 'Objednať jazdu' }));
    expect(await screen.findByLabelText('Vyzdvihnutie: zemepisná šírka')).toBeEnabled();
    expect(screen.getByLabelText('Cieľ: zemepisná dĺžka')).toBeEnabled();
    expect(screen.getByRole('button', { name: /Pridať zastávku/ })).toBeEnabled();
    expect(screen.getByRole('radio', { name: 'Economy' })).toBeChecked();
    expect(screen.getByRole('button', { name: 'Zistiť cenu' })).toBeDisabled();
    expect(fetchSpy.mock.calls.every(([url]) => url.startsWith('/api/v1/web/auth/') || url === '/map-config.json')).toBe(true);
  });

  it('opens menu, closes on Escape, restores trigger focus and closes on navigation', async () => {
    renderRoute();
    const user = userEvent.setup();
    const trigger = screen.getByRole('button', { name: 'Menu' });
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('navigation', { name: 'Mobilná navigácia' })).not.toBeInTheDocument();
    await user.click(trigger);
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    await user.keyboard('{Escape}');
    expect(trigger).toHaveFocus();
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    await user.click(trigger);
    await user.click(within(screen.getByRole('navigation', { name: 'Mobilná navigácia' })).getByRole('link', { name: 'Pre vodičov' }));
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByRole('heading', { level: 1 })).toHaveFocus();
    await user.click(trigger);
    const current = within(screen.getByRole('navigation', { name: 'Mobilná navigácia' })).getByRole('link', { name: 'Pre vodičov' });
    expect(current).toHaveAttribute('aria-current', 'page');
    await user.click(current);
    expect(trigger).toHaveAttribute('aria-expanded', 'false');
  });

  it('supports back and forward navigation', async () => {
    renderRoute();
    await userEvent.click(within(screen.getByRole('main')).getByRole('link', { name: 'Objednať jazdu' }));
    await userEvent.click(screen.getByRole('button', { name: 'Test back' }));
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Vaša cesta sa začína tu.');
    await userEvent.click(screen.getByRole('button', { name: 'Test forward' }));
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Objednať jazdu');
  });

  it.each(['/admin'])('%s exposes no business controls for an authorized fixture', async path => {
    renderRoute(path, true);
    await screen.findAllByRole('link', { name: 'Účet', hidden: true });
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    expect(within(screen.getByRole('main')).queryByRole('button')).not.toBeInTheDocument();
  });
  it('my rides exposes real read controls and a verified empty server result', async () => {
    renderRoute('/moje-jazdy', true);
    expect(await screen.findByRole('button', { name: 'Obnoviť zoznam' })).toBeInTheDocument();
    expect(await screen.findByRole('heading', { name: 'Nemáte žiadne aktívne objednávky.' })).toBeInTheDocument();
  });
});
