import { IconBrandFacebook, IconBrandGoogle, IconBrandInstagram, IconFlask, IconWorld, type Icon } from '@tabler/icons-react';

// Names and icons for codes the server sends (ADR 0010 §2). The only module allowed to mention
// provider codes or role names, and only to show them: what a user may do is always the server's answer.

/** A member's role, as the server sends it. */
export type Role = 'OWNER' | 'ADMIN' | 'MANAGER' | 'VIEWER';

const PROVIDER_NAMES: Record<string, string> = { GOOGLE_BUSINESS_PROFILE: 'Google', MOCK: 'Practice' };
const PROVIDER_ICONS: Record<string, Icon> = {
  GOOGLE_BUSINESS_PROFILE: IconBrandGoogle, FACEBOOK: IconBrandFacebook, INSTAGRAM: IconBrandInstagram, MOCK: IconFlask,
};
const ROLE_NAMES: Record<Role, string> = { OWNER: 'Owner', ADMIN: 'Admin', MANAGER: 'Manager', VIEWER: 'Viewer' };

/** A code in plain words: "REAUTH_REQUIRED" → "reauth required". */
export function words(code: string): string {
  return code.toLowerCase().replace(/_/g, ' ');
}

export function providerName(code: string): string {
  return PROVIDER_NAMES[code] ?? words(code);
}

export function providerIcon(code: string): Icon {
  return PROVIDER_ICONS[code] ?? IconWorld;
}

const PROBLEMS: Record<string, string> = {
  AUTH_EXPIRED: 'ended the sign-in',
  RATE_LIMITED: 'was too busy to answer',
  TRANSIENT: 'did not answer',
  NOT_FOUND: 'no longer has this store',
  INTERRUPTED: 'was being checked when the app stopped',
};

/** What went wrong at a platform, in plain words; the server's message and code stay behind a button. */
export function problemWords(code: string | null): string {
  return (code && PROBLEMS[code]) || 'could not be checked';
}

export function roleName(role: Role): string {
  return ROLE_NAMES[role] ?? words(role);
}
