import { expect, it, vi } from 'vitest';
import { googleAvailable, googleMessage, methodError } from './google';
import { ApiError } from '../../shared/api/http';

it('Google remains unavailable unless the backend explicitly enables it', async () => {
  const fetch = vi.fn(); vi.stubGlobal('fetch', fetch);
  for (const result of [{ enabled: false }, {}, { enabled: 'true' }, null]) {
    fetch.mockResolvedValueOnce(new Response(JSON.stringify(result)));
    expect(await googleAvailable(new AbortController().signal)).toBe(false);
  }
  fetch.mockResolvedValueOnce(new Response(JSON.stringify({ enabled: true })));
  expect(await googleAvailable(new AbortController().signal)).toBe(true);
});

it('callback markers never render an unrecognized provider message', () => {
  expect(googleMessage('<script>untrusted</script>')).toBeNull();
  expect(googleMessage('cancelled')).toContain('zrušené');
  expect(googleMessage('link-required')).toContain('pôvodným spôsobom');
  expect(methodError(new ApiError(409, 'LAST_LOGIN_METHOD', '<untrusted>'))).toContain('jediná');
});
