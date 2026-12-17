// Names and icons for codes the server sends (ADR 0010 §2). The only module allowed to mention
// provider codes or role names, and only to show them: what a user may do is always the server's answer.

/** A member's role, as the server sends it. */
export type Role = 'OWNER' | 'ADMIN' | 'MANAGER' | 'VIEWER';

const PROVIDER_NAMES: Record<string, string> = { GOOGLE_BUSINESS_PROFILE: 'Google', MOCK: 'the mock provider' };
const ROLE_NAMES: Record<Role, string> = { OWNER: 'Owner', ADMIN: 'Admin', MANAGER: 'Manager', VIEWER: 'Viewer' };

/** A code in plain words: "REAUTH_REQUIRED" → "reauth required". */
export function words(code: string): string {
  return code.toLowerCase().replace(/_/g, ' ');
}

export function providerName(code: string): string {
  return PROVIDER_NAMES[code] ?? words(code);
}

export function roleName(role: Role): string {
  return ROLE_NAMES[role] ?? words(role);
}
