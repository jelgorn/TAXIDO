import { ApiError, TransportError } from '../../shared/api/http';

export function validEmail(email: string) {
  return email.length <= 254 && /^[\x21-\x7E]+$/.test(email) && /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email);
}

export function registrationMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 429) return 'Príliš veľa pokusov. Skúste to neskôr; opätovné odoslanie limit neobíde.';
    if (error.code === 'INVALID_VERIFICATION') return 'Kód nie je platný, jeho platnosť vypršala alebo bol vyčerpaný počet pokusov.';
    if (error.status === 400) return 'Skontrolujte zadané údaje a skúste to znovu.';
    if (error.status === 503) return 'Služba momentálne nie je dostupná. Skúste to neskôr.';
  }
  if (error instanceof TransportError && error.kind === 'network') return 'Spojenie sa nepodarilo. Výsledok požiadavky nemožno potvrdiť. Skontrolujte pripojenie.';
  return 'Požiadavku sa nepodarilo potvrdiť. Skúste to neskôr.';
}

export const verificationNotice = 'Ak je registrácia dostupná, na zadanú adresu odošleme overovací kód. Doručenie môže chvíľu trvať; skontrolujte aj nevyžiadanú poštu.';
