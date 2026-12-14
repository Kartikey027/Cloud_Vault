import { useCallback, useEffect, useState } from 'react';
import type { FolderDto } from './driveApi';
import { DRIVE_ROOT, extendTrail, sameTrail, type TrailEntry } from './trail';

const TRAIL_STORAGE_KEY = 'cloudvault.drive.trail';
const ROOT_KEY = 'root';

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isTrailEntry(value: unknown): value is TrailEntry {
  return isRecord(value) && (value.id === null || typeof value.id === 'string') && typeof value.name === 'string';
}

function loadTrail(): TrailEntry[] {
  try {
    const parsed: unknown = JSON.parse(globalThis.sessionStorage?.getItem(TRAIL_STORAGE_KEY) ?? 'null');
    if (!Array.isArray(parsed)) {
      return [DRIVE_ROOT];
    }
    const entries = parsed.filter(isTrailEntry);
    return entries.length > 0 ? entries : [DRIVE_ROOT];
  } catch {
    return [DRIVE_ROOT];
  }
}

/**
 * The breadcrumb trail of the folder being shown. See `trail.ts` for what it can and cannot know.
 *
 * The trail is state that a newly loaded folder adjusts, which React does during rendering rather
 * than in an effect: the folder arrives from the network, and the trail follows it as soon as it does.
 */
export function useTrail(folder: FolderDto | undefined): TrailEntry[] {
  const [trail, setTrail] = useState<TrailEntry[]>(loadTrail);

  if (folder) {
    const next = extendTrail(trail, folder);
    if (!sameTrail(trail, next)) {
      setTrail(next);
    }
  }

  useEffect(() => {
    try {
      globalThis.sessionStorage?.setItem(TRAIL_STORAGE_KEY, JSON.stringify(trail));
    } catch {
      // Storage is unavailable; the trail then lasts until the tab is closed.
    }
  }, [trail]);

  return trail;
}

export type FolderExpansion = readonly [ReadonlySet<string>, (folderId: string | null) => void];

/** Which folders of the tree are open. The folders of the trail open by themselves. */
export function useFolderExpansion(trail: readonly TrailEntry[]): FolderExpansion {
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(() => new Set([ROOT_KEY]));
  const [openedFor, setOpenedFor] = useState<readonly TrailEntry[] | null>(null);

  if (openedFor !== trail) {
    setOpenedFor(trail);
    const missing = trail.filter((entry) => !expanded.has(entry.id ?? ROOT_KEY));
    if (missing.length > 0) {
      setExpanded(new Set([...expanded, ...missing.map((entry) => entry.id ?? ROOT_KEY)]));
    }
  }

  const toggle = useCallback((folderId: string | null) => {
    const key = folderId ?? ROOT_KEY;
    setExpanded((previous) => {
      const next = new Set(previous);
      if (!next.delete(key)) {
        next.add(key);
      }
      return next;
    });
  }, []);

  return [expanded, toggle];
}

export type DriveView = 'grid' | 'list';

const VIEW_STORAGE_KEY = 'cloudvault.drive.view';

function loadView(): DriveView {
  try {
    return globalThis.localStorage?.getItem(VIEW_STORAGE_KEY) === 'list' ? 'list' : 'grid';
  } catch {
    return 'grid';
  }
}

/** How the folder is shown. It is a preference of the browser, not part of the address. */
export function useDriveView(): readonly [DriveView, (view: DriveView) => void] {
  const [view, setView] = useState<DriveView>(loadView);
  const change = useCallback((next: DriveView) => {
    setView(next);
    try {
      globalThis.localStorage?.setItem(VIEW_STORAGE_KEY, next);
    } catch {
      // Storage is unavailable; the choice then lasts until the tab is closed.
    }
  }, []);
  return [view, change];
}
