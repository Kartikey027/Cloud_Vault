import type { ShareDto } from './shareApi';

export type ShareStatus = 'active' | 'expired' | 'revoked';

export const STATUS_LABELS: Readonly<Record<ShareStatus, string>> = {
  active: 'Active',
  expired: 'Expired',
  revoked: 'Revoked',
};

/** What a share is worth at `now`. A revoked share stays dead; so does one whose time has passed. */
export function shareStatus(share: ShareDto, now: number): ShareStatus {
  if (share.revokedAt) {
    return 'revoked';
  }
  if (share.expiresAt && new Date(share.expiresAt).getTime() <= now) {
    return 'expired';
  }
  return 'active';
}
