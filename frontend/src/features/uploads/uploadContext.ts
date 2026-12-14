import { createContext, useContext, useSyncExternalStore } from 'react';
import type { UploadItem, UploadManager } from './uploadManager';

export const UploadContext = createContext<UploadManager | null>(null);

export function useUploadManager(): UploadManager {
  const manager = useContext(UploadContext);
  if (!manager) {
    throw new Error('useUploadManager must be used inside <UploadProvider>');
  }
  return manager;
}

/** Every upload of the signed-in user, finished ones included, in the order they were added. */
export function useUploads(): readonly UploadItem[] {
  const manager = useUploadManager();
  return useSyncExternalStore(manager.subscribe, manager.getSnapshot);
}
