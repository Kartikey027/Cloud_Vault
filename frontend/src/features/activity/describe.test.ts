import { describe, expect, it } from 'vitest';
import type { ActivityEvent } from './activityApi';
import { describeActivity } from './describe';

function event(action: string, metadata: unknown = {}): ActivityEvent {
  return {
    id: '40000000-0000-4000-8000-000000000001',
    action,
    resourceType: 'FILE',
    resourceId: null,
    metadata,
    createdAt: '2026-01-01T00:00:00Z',
  };
}

const CASES: { action: string; metadata?: unknown; title: string; detail?: string | null }[] = [
  { action: 'AUTH_REGISTER', metadata: { email: 'ada@example.com' }, title: 'Account created' },
  { action: 'AUTH_LOGIN', metadata: { sessionId: 'session-1' }, title: 'Signed in' },
  { action: 'AUTH_LOGOUT', metadata: { familyId: 'family-1' }, title: 'Signed out' },
  { action: 'AUTH_REFRESH', metadata: { sessionId: 'session-1' }, title: 'Session renewed' },
  {
    action: 'AUTH_REFRESH_REUSE_DETECTED',
    metadata: { familyId: 'family-1', revokedSessions: 2 },
    title: 'A refresh token was used twice, so every session was ended',
  },
  { action: 'FOLDER_CREATED', metadata: { name: 'Reports', parentId: null }, title: 'Folder “Reports” created' },
  { action: 'FOLDER_CREATED', title: 'Folder created' },
  { action: 'FOLDER_RENAMED', metadata: { oldName: 'Old', newName: 'New' }, title: 'Folder “Old” renamed to “New”' },
  { action: 'FOLDER_RENAMED', metadata: { oldName: 'Old' }, title: 'Folder “Old” renamed to a new name' },
  { action: 'FOLDER_MOVED', metadata: { oldParentId: null, newParentId: 'folder-1' }, title: 'Folder moved' },
  {
    action: 'FOLDER_DELETED',
    metadata: { name: 'Reports', folders: 3, files: 1 },
    title: 'Folder “Reports” deleted',
    detail: '3 folders, 1 file',
  },
  { action: 'FOLDER_DELETED', title: 'Folder deleted' },
  { action: 'FILE_RENAMED', metadata: { oldName: 'a.txt', newName: 'b.txt' }, title: 'File “a.txt” renamed to “b.txt”' },
  { action: 'FILE_MOVED', metadata: { oldFolderId: null, newFolderId: 'folder-1' }, title: 'File moved' },
  { action: 'FILE_DELETED', metadata: { name: 'a.txt', folderId: null }, title: 'File “a.txt” deleted' },
  {
    action: 'UPLOAD_STARTED',
    metadata: { name: 'a.txt', folderId: null, targetFileId: null, size: 1500, partCount: 1 },
    title: 'Upload of “a.txt” started',
    detail: '1.5 KB',
  },
  { action: 'UPLOAD_ABORTED', metadata: { reason: 'client' }, title: 'Upload cancelled' },
  { action: 'UPLOAD_EXPIRED', metadata: { reason: 'sweeper' }, title: 'Upload expired' },
  { action: 'UPLOAD_FAILED', metadata: { reason: 'storage' }, title: 'Upload failed' },
  { action: 'FILE_UPLOADED', metadata: { name: 'a.txt', folderId: null, size: 12 }, title: 'File “a.txt” uploaded', detail: '12 B' },
  { action: 'FILE_UPLOADED', title: 'File uploaded' },
  {
    action: 'SHARE_CREATED',
    metadata: { resourceType: 'FOLDER', kind: 'LINK', recipientEmail: null },
    title: 'Link to a folder created',
  },
  {
    action: 'SHARE_CREATED',
    metadata: { resourceType: 'FILE', kind: 'USER', recipientEmail: 'bob@example.com' },
    title: 'File shared with bob@example.com',
  },
  { action: 'SHARE_CREATED', metadata: { resourceType: 'FILE', kind: 'USER' }, title: 'File shared with someone' },
  { action: 'SHARE_REVOKED', metadata: { resourceType: 'FOLDER' }, title: 'Share on a folder revoked' },
  { action: 'SHARE_REVOKED', title: 'Share on an item revoked' },
  {
    action: 'FILE_VERSION_UPLOADED',
    metadata: { name: 'a.txt', versionNumber: 3, size: 2000 },
    title: 'Version 3 of “a.txt” uploaded',
    detail: '2 KB',
  },
  { action: 'FILE_VERSION_UPLOADED', title: 'Version ? of a file uploaded' },
  { action: 'FILE_VERSION_RESTORED', metadata: { toVersionNumber: 2 }, title: 'Version 2 restored' },
  { action: 'FILE_VERSION_RESTORED', title: 'An earlier version restored' },
  { action: 'FILE_RESTORED', metadata: { name: 'a.txt' }, title: 'File “a.txt” restored from the recycle bin' },
  { action: 'FOLDER_RESTORED', metadata: { name: 'Reports' }, title: 'Folder “Reports” restored from the recycle bin' },
  {
    action: 'FILE_PURGED',
    metadata: { name: 'a.txt', bytes: 4096 },
    title: 'File “a.txt” permanently deleted',
    detail: '4.1 KB',
  },
  {
    action: 'FOLDER_PURGED',
    metadata: { name: 'Reports', folders: 1, files: 2 },
    title: 'Folder “Reports” permanently deleted',
    detail: '1 folder, 2 files',
  },
  { action: 'QUOTA_REPAIRED', metadata: { usedBefore: 1, usedAfter: 2 }, title: 'Storage usage corrected' },
  // An action a newer server sends is shown as it is, so that nothing is hidden.
  { action: 'SOMETHING_NEW', metadata: { name: 'a.txt' }, title: 'SOMETHING_NEW' },
];

describe('describeActivity', () => {
  it.each(CASES)('describes $action as "$title"', ({ action, metadata, title, detail = null }) => {
    expect(describeActivity(event(action, metadata))).toEqual({ title, detail });
  });

  // The metadata is whatever the action stored with it; a field that is missing, or is not what
  // this version of the app expects, only makes the sentence plainer.
  it.each([null, undefined, 'text', 42, [], { name: 42, folders: 'many', files: null, size: Number.NaN }])(
    'reads an event whose metadata is %j',
    (metadata) => {
      expect(describeActivity(event('FOLDER_DELETED', metadata))).toEqual({ title: 'Folder deleted', detail: null });
      expect(describeActivity(event('FILE_UPLOADED', metadata))).toEqual({ title: 'File uploaded', detail: null });
      expect(describeActivity(event('SHARE_CREATED', metadata))).toEqual({ title: 'Item shared with someone', detail: null });
      expect(describeActivity(event('FILE_VERSION_RESTORED', metadata))).toEqual({
        title: 'An earlier version restored',
        detail: null,
      });
    },
  );

  it('ignores a name that is empty', () => {
    expect(describeActivity(event('FILE_DELETED', { name: '' }))).toEqual({ title: 'File deleted', detail: null });
  });
});
