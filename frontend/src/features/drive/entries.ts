import type { DriveItem } from './driveApi';

export interface FolderEntry {
  kind: 'folder';
  id: string;
  name: string;
  parentId: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface FileEntry {
  kind: 'file';
  id: string;
  name: string;
  folderId: string | null;
  createdAt: string;
  updatedAt: string;
}

export type DriveEntry = FolderEntry | FileEntry;

/**
 * Turns a listing item into the entry the UI works with. An item that does not carry the object its
 * type names is not shown: the server always sends both, and a missing one means the page is not
 * what it claims to be.
 */
export function toEntry(item: DriveItem): DriveEntry | null {
  const folder = item.folder;
  // Only the drive root has no id, and the root is never one of the listed items.
  if (item.type === 'FOLDER' && folder && folder.id !== null) {
    const { id, name, parentId, createdAt, updatedAt } = folder;
    return { kind: 'folder', id, name, parentId, createdAt, updatedAt };
  }
  if (item.type === 'FILE' && item.file) {
    const { id, displayName, folderId, createdAt, updatedAt } = item.file;
    return { kind: 'file', id, name: displayName, folderId, createdAt, updatedAt };
  }
  return null;
}

export function toEntries(items: readonly DriveItem[]): DriveEntry[] {
  return items.flatMap((item) => {
    const entry = toEntry(item);
    return entry ? [entry] : [];
  });
}

/** The folder an entry is in: `null` for the drive root. */
export function parentOf(entry: DriveEntry): string | null {
  return entry.kind === 'folder' ? entry.parentId : entry.folderId;
}

export function isFolder(entry: DriveEntry): entry is FolderEntry {
  return entry.kind === 'folder';
}
