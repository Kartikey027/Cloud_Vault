import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { onSignOut } from '../../app/signOutHooks';
import { useAuth } from '../auth/authContext';
import { FOLDER_QUERY_KEY } from '../drive/queries';
import { VERSIONS_QUERY_KEY } from '../versions/queries';
import { UploadContext } from './uploadContext';
import { UploadManager } from './uploadManager';

/**
 * Owns the upload manager of the signed-in user. It lives above the pages, so an upload keeps
 * running while the user moves around the drive.
 */
export function UploadProvider({ children }: { children: ReactNode }) {
  const { client, user, status, refreshProfile } = useAuth();
  const queryClient = useQueryClient();
  const [manager] = useState(() => new UploadManager());
  const userId = status === 'authenticated' ? (user?.id ?? null) : null;

  const handleFileStored = useCallback(
    (fileId: string | null) => {
      void queryClient.invalidateQueries({ queryKey: [FOLDER_QUERY_KEY] });
      if (fileId !== null) {
        // A stored file may be a new version of one that is being looked at.
        void queryClient.invalidateQueries({ queryKey: [VERSIONS_QUERY_KEY, fileId] });
      }
      void refreshProfile();
    },
    [queryClient, refreshProfile],
  );

  useEffect(() => {
    if (userId) {
      manager.attach({ client, userId, onFileStored: handleFileStored });
    }
    return () => manager.detach();
  }, [manager, client, userId, handleFileStored]);

  // Signing out ends the session; a transfer must not go on with a token that is about to be dropped.
  useEffect(() => onSignOut(() => manager.pauseAll()), [manager]);

  return <UploadContext value={manager}>{children}</UploadContext>;
}
