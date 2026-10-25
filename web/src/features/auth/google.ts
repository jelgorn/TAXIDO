import { apiRequest, ApiError } from '../../shared/api/http';

export async function googleAvailable(signal: AbortSignal): Promise<boolean> {
  const result = await apiRequest('/web/auth/google', { signal });
  return typeof result === 'object' && result !== null && 'enabled' in result && result.enabled === true;
}

export function googleMessage(marker: string | null): string | null {
  switch (marker) {
    case 'success': return 'Prihlásenie cez Google bolo úspešné.';
    case 'linked': return 'Google je pripojené k vášmu účtu TAXIDO.';
    case 'cancelled': return 'Prihlásenie alebo prepojenie cez Google bolo zrušené.';
    case 'link-required': return 'Pre tento email už existuje účet. Prihláste sa pôvodným spôsobom a Google prepojte v správe účtu.';
    case 'conflict': return 'Google už je pripojené k účtu. Existujúce prepojenie sme nezmenili.';
    case 'reauth-required': return 'Pred prepojením sa prihláste znovu a potvrďte aktuálne heslo.';
    case 'account-unavailable': return 'Tento účet momentálne nie je dostupný.';
    case 'already-authenticated': return 'Už ste prihlásený. Pre zmenu účtu sa najprv odhláste.';
    case 'failed': return 'Google prihlásenie sa nepodarilo overiť. Skúste ho spustiť znovu.';
    default: return null;
  }
}

export function methodError(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.code === 'LAST_LOGIN_METHOD') return 'Google je vaša jediná prihlasovacia metóda. Najprv budete potrebovať nastavené heslo.';
    if (error.code === 'GOOGLE_LINK_CONFLICT') return 'Existujúce Google prepojenie nemožno prepísať.';
    if (error.code === 'GOOGLE_UNAVAILABLE') return 'Google prihlásenie momentálne nie je nakonfigurované.';
    if (error.code === 'REAUTH_REQUIRED') return 'Aktuálne heslo alebo prihlásenie nie je platné. Overte svoj účet znovu.';
    if (error.code === 'ALREADY_AUTHENTICATED') return 'Pre zmenu účtu sa najprv odhláste.';
  }
  return '';
}
