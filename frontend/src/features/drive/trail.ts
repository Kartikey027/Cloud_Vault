/**
 * The breadcrumb trail: the folders from the drive root down to the one being looked at.
 *
 * The API has no endpoint for the ancestors of a folder, so the trail is built while the user
 * navigates and kept for the tab. A folder opened without a trail (a pasted link) shows the root
 * and the folder itself, which is all the API can confirm.
 */
export interface TrailEntry {
  /** `null` is the drive root, which has no id. */
  id: string | null;
  name: string;
}

export interface TrailFolder {
  id: string | null;
  parentId: string | null;
  name: string;
}

export const DRIVE_ROOT: TrailEntry = { id: null, name: 'My Drive' };

/**
 * The trail for `folder`, given the trail of the folder that was shown before. The folder's parent
 * decides what stays: everything up to the parent is kept and the folder is appended, so going
 * back up, or sideways to a sibling, leaves no stale entries behind.
 */
export function extendTrail(previous: readonly TrailEntry[], folder: TrailFolder): TrailEntry[] {
  if (folder.id === null) {
    return [DRIVE_ROOT];
  }
  const current: TrailEntry = { id: folder.id, name: folder.name };
  const parentIndex = previous.findIndex((entry) => entry.id === folder.parentId);
  if (parentIndex === -1) {
    return [DRIVE_ROOT, current];
  }
  return [...previous.slice(0, parentIndex + 1), current];
}

export function sameTrail(a: readonly TrailEntry[], b: readonly TrailEntry[]): boolean {
  return a.length === b.length && a.every((entry, index) => entry.id === b[index]?.id && entry.name === b[index]?.name);
}

/** The page of a folder, or of the root when `folderId` is `null`. */
export function folderPath(folderId: string | null): string {
  return folderId === null ? '/drive' : `/drive/${folderId}`;
}
