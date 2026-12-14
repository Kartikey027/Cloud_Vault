import { useRef, useState, type ChangeEvent } from 'react';
import { formatBytes, formatDateTime } from '../../app/format';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { Dialog } from '../../components/Dialog';
import { Spinner } from '../../components/Spinner';
import { useUploadManager } from '../uploads/uploadContext';
import { useRestoreVersion, useVersions } from './queries';
import type { FileVersion } from './versionsApi';

export interface VersionsDialogProps {
  fileId: string;
  fileName: string;
  onClose: () => void;
}

interface Failure {
  title: string;
  error: Error;
}

/**
 * The versions of one file, newest first. A version is never changed or removed: restoring an
 * earlier one only makes it the version a download returns, and a new version is added by
 * uploading a file. The API decides who may do either; this dialog is the owner's.
 */
export function VersionsDialog({ fileId, fileName, onClose }: VersionsDialogProps) {
  const { data, isPending, isError, error, hasNextPage, isFetchingNextPage, fetchNextPage, refetch } = useVersions(fileId);
  const restore = useRestoreVersion(fileId);
  const uploads = useUploadManager();
  const input = useRef<HTMLInputElement>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [restored, setRestored] = useState<string | null>(null);
  const versions = data?.pages.flatMap((page) => page.items) ?? [];

  async function handleRestore(version: FileVersion) {
    setFailure(null);
    setRestored(null);
    try {
      await restore.mutateAsync(version.id);
      setRestored(`Version ${version.versionNumber} is the current version again.`);
    } catch (problem) {
      setFailure({ title: 'Could not restore the version', error: asApiError(problem) });
    }
  }

  function chooseFile(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    // Reset the input so that choosing the same file again is seen as a change.
    event.target.value = '';
    if (!file) {
      return;
    }
    if (!uploads.addVersion(file, { id: fileId, name: fileName })) {
      setFailure({ title: 'Could not upload a new version', error: new Error('Empty files cannot be uploaded.') });
      return;
    }
    // The upload panel shows the transfer; the new version is listed when it is opened again.
    onClose();
  }

  return (
    <Dialog title={`Versions of “${fileName}”`} cancelLabel="Close" wide busy={restore.isPending} onSubmit={onClose} onClose={onClose}>
      {restored && <output className="versions__status">{restored}</output>}
      {failure && (
        <Alert
          tone="error"
          title={failure.title}
          requestId={failure.error instanceof ApiError ? failure.error.requestId : null}
        >
          {failure.error.message}
        </Alert>
      )}
      {isPending ? (
        <Spinner label="Loading versions" />
      ) : isError ? (
        <div className="drive__error">
          <Alert
            tone="error"
            title="Could not load the versions"
            requestId={error instanceof ApiError ? error.requestId : null}
          >
            {asApiError(error).message}
          </Alert>
          <div className="drive__error-actions">
            <Button variant="secondary" onClick={() => void refetch()}>
              Try again
            </Button>
          </div>
        </div>
      ) : versions.length === 0 ? (
        <p className="versions__empty">This file has no versions yet.</p>
      ) : (
        <>
          <ul className="versions" aria-label="Versions">
            {versions.map((version) => (
              <li className="version" key={version.id}>
                <div className="version__main">
                  <span className="version__number">
                    Version {version.versionNumber}
                    {version.current && <span className="version__current"> · Current</span>}
                  </span>
                  <span className="version__meta">
                    {[
                      formatBytes(version.sizeBytes),
                      version.contentType ?? 'Unknown type',
                      formatDateTime(version.createdAt),
                      version.sha256 ? `SHA-256 ${version.sha256.slice(0, 12)}…` : null,
                    ]
                      .filter((fact) => fact !== null)
                      .join(' · ')}
                  </span>
                </div>
                {!version.current && (
                  <Button
                    variant="secondary"
                    aria-label={`Restore version ${version.versionNumber}`}
                    loading={restore.isPending && restore.variables === version.id}
                    onClick={() => void handleRestore(version)}
                  >
                    Restore
                  </Button>
                )}
              </li>
            ))}
          </ul>
          {hasNextPage && (
            <div className="drive__more">
              <Button variant="secondary" onClick={() => void fetchNextPage()} loading={isFetchingNextPage}>
                Load more
              </Button>
            </div>
          )}
        </>
      )}
      <div className="versions__upload">
        <Button variant="secondary" onClick={() => input.current?.click()}>
          Upload new version
        </Button>
        <input ref={input} type="file" hidden onChange={chooseFile} />
        <p className="versions__hint">A new version is what a download returns. Earlier versions stay in this list.</p>
      </div>
    </Dialog>
  );
}
