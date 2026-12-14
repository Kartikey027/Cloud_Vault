import type { ShareDto } from './shareApi';

/** What a permission lets the recipient do, in the words the UI uses everywhere. */
export function permissionLabel(permission: string): string {
  if (permission === 'DOWNLOAD') {
    return 'Can download';
  }
  return permission === 'VIEW' ? 'Can view' : permission;
}

/** Who a share is for: a person, or anybody who holds the link. */
export function audienceLabel(share: ShareDto): string {
  return share.kind === 'LINK' ? 'Anyone with the link' : (share.recipientEmail ?? 'A person');
}
