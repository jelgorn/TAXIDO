import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useNavigate } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../app/router';

function HistoryControls() {
  const navigate = useNavigate();
  return <><button onClick={() => navigate(-1)}>Test back</button><button onClick={() => navigate(1)}>Test forward</button></>;
}

function renderRoute(path = '/') {
  const fetchSpy = vi.fn();
  vi.stubGlobal('fetch', fetchSpy);
  render(<MemoryRouter initialEntries={[path]}><AppRoutes /><HistoryControls /></MemoryRouter>);
  return fetchSpy;
}

describe('foundation navigation', () => {
  it.each([
    ['/', 'Vaša cesta sa začína tu.'], ['/jazda', 'Objednať jazdu'],
    ['/pre-vodicov', 'Vaše miesto za volantom.'], ['/ako-to-funguje', 'Od trasy k objednávke.'],
    ['/prihlasenie', 'Prihlásenie pripravujeme.'], ['/registracia', 'Registráciu pripravujeme.'],
    ['/moje-jazdy', 'Moje jazdy'], ['/jazdy/synthetic-id', 'Detail jazdy'], ['/ucet', 'Váš účet'],
    ['/vodic', 'Vodičskú zónu pripravujeme.'], ['/vodic/ponuky', 'Ponuky jázd'], ['/vodic/aktivna-jazda', 'Aktívna jazda'],
    ['/admin', 'Administráciu pripravujeme.'], ['/admin/dispecing', 'Dispečing pripravujeme.'],
    ['/neexistuje', 'Stránku sme nenašli.'], ['/vodic/neexistuje', 'Stránku sme nenašli.'],
  ])('%s has one focused heading, title and no API traffic', (path, title) => {
    const fetchSpy = renderRoute(path);
    expect(screen.getAllByRole('main')).toHaveLength(1);
    expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
    expect(screen.getByRole('heading', { level: 1, name: title })).toHaveFocus();
    expect(document.title).toBe(`${title} · TAXIDO`);
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('CTA navigates to an inactive ride editor without API traffic', async () => {
    const fetchSpy = renderRoute();
    await userEvent.click(within(screen.getByRole('main')).getByRole('link', { name: 'Objednať jazdu' }));
    expect(screen.getByLabelText('Odkiaľ')).toBeDisabled();
    expect(screen.getByLabelText('Medzizastávky')).toBeDisabled();
    expect(screen.getByLabelText('Kam')).toBeDisabled();
    expect(screen.getByLabelText('Kategória vozidla')).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Zistiť cenu' })).toBeDisabled();
    expect(fetchSpy).not.toHaveBeenCalled();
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

  it.each(['/prihlasenie', '/registracia', '/admin', '/vodic', '/moje-jazdy'])('%s exposes no credential form or business controls', path => {
    renderRoute(path);
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
    expect(within(screen.getByRole('main')).queryByRole('button')).not.toBeInTheDocument();
  });
});
