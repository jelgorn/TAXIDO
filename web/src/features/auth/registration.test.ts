import { describe, expect, it } from 'vitest';
import { validEmail, registrationMessage } from './registration';
import { ApiError, TransportError } from '../../shared/api/http';

describe('registration boundaries', () => {
  it('accepts an ASCII address and rejects incomplete or oversized input', () => {
    expect(validEmail('customer+tag@example.test')).toBe(true);
    for (const email of ['', 'missing@', 'a b@example.test', 'ž@example.test', `${'a'.repeat(250)}@example.test`]) expect(validEmail(email)).toBe(false);
  });
  it('uses local messages without reflecting provider or validation payloads', () => {
    for (const status of [400, 429, 503, 500]) expect(registrationMessage(new ApiError(status, 'HTTP_ERROR', 'private-code-004281'))).not.toContain('004281');
    expect(registrationMessage(new ApiError(400, 'INVALID_VERIFICATION', 'private'))).toContain('Kód nie je platný');
    expect(registrationMessage(new TransportError('network', 'private'))).toContain('Výsledok požiadavky nemožno potvrdiť');
  });
});
