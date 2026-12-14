import { useState } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';
import { formatBytes, formatDate } from '../../app/format';
import { useDocumentTitle } from '../../app/useDocumentTitle';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { Spinner } from '../../components/Spinner';
import { useAuth } from '../auth/authContext';
import { toEntries } from '../drive/entries';
import { SORT_OPTIONS, sortFromParams, sortToParams } from '../drive/sort';
import { useDriveView } from '../drive/useTrail';
import { LinkItemList } from './LinkItemList';
import { useLinkChildren, useLinkDownload, useLinkResource } from './queries';
import type { SharedResource } from './shareApi';

/** Who shared the item, what it is, and what the link allows. */
function LinkFacts({ resource }: { resource: SharedResource }) {
  const canDownload = resource.permission === 'DOWNLOAD';
  const facts = [
    `Shared by ${resource.ownerDisplayName ?? 'a CloudVault user'}`,
    resource.size === null ? null : formatBytes(resource.size),
    resource.contentType,
    resource.expiresAt ? `Expires ${formatDate(resource.expiresAt)}` : null,
  ].filter((fact) => fact !== null);

  return (
    <>
      <p className="link-page__facts">{facts.join(' · ')}</p>
      <p className="link-page__permission">
        {canDownload ? 'This link allows downloads.' : 'This link allows viewing only.'}
      </p>
    </>
  );
}

/** The folder a link points at. A link opens one folder: the folders inside it are listed, not opened. */
function LinkFolder({ token, resource }: { token: string; resource: SharedResource }) {
  const [searchParams, setSearchParams] = useSearchParams();
  const { sort, order } = sortFromParams(searchParams);
  const { data, isPending, isError, error, hasNextPage, isFetchingNextPage, fetchNextPage, refetch } =
    useLinkChildren(token, sort, order);
  const [view, setView] = useDriveView();
  const download = useLinkDownload(token);
  const [failure, setFailure] = useState<Error | null>(null);
  const entries = data?.pages.flatMap((page) => toEntries(page.items)) ?? [];
  const canDownload = resource.permission === 'DOWNLOAD';
  const hasFolders = entries.some((entry) => entry.kind === 'folder');

  function changeSort(value: string) {
    const next = sortToParams(value);
    if (next) {
      setSearchParams(next);
    }
  }

  return (
    <>
      <div className="drive__toolbar">
        <label className="drive__sort">
          Sort
          <select className="drive__select" value={`${sort}:${order}`} onChange={(event) => changeSort(event.target.value)}>
            {SORT_OPTIONS.map((option) => (
              <option key={option.value} value={option.value}>
                {option.label}
              </option>
            ))}
          </select>
        </label>
        <fieldset className="drive__views">
          <legend className="visually-hidden">View</legend>
          <Button variant="secondary" aria-pressed={view === 'grid'} onClick={() => setView('grid')}>
            Grid
          </Button>
          <Button variant="secondary" aria-pressed={view === 'list'} onClick={() => setView('list')}>
            List
          </Button>
        </fieldset>
      </div>
      {failure && (
        <Alert tone="error" title="Could not download the file" requestId={failure instanceof ApiError ? failure.requestId : null}>
          {failure.message}
        </Alert>
      )}
      {isPending ? (
        <Spinner label="Loading the shared folder" />
      ) : isError ? (
        <div className="drive__error">
          <Alert
            tone="error"
            title="Could not list the shared folder"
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
      ) : entries.length === 0 ? (
        <p className="drive__empty">This folder is empty.</p>
      ) : (
        <>
          <LinkItemList
            entries={entries}
            view={view}
            onDownload={
              canDownload
                ? (entry) =>
                    download.mutate(entry.id, {
                      onError: (problem) => setFailure(asApiError(problem)),
                    })
                : null
            }
            downloadingId={download.isPending ? (download.variables ?? null) : null}
          />
          {hasFolders && <p className="link-page__note">Folders inside a shared folder cannot be opened through a link.</p>}
          {hasNextPage && (
            <div className="drive__more">
              <Button variant="secondary" onClick={() => void fetchNextPage()} loading={isFetchingNextPage}>
                Load more
              </Button>
            </div>
          )}
        </>
      )}
    </>
  );
}

/**
 * The page a share link opens. It needs no account: the token in the address is the only thing
 * that opens it, and the API checks on every request that the share is still active. An unknown,
 * revoked or expired link, and a link to an item that was deleted, all look the same here.
 */
export function LinkPage() {
  const { token = '' } = useParams();
  const { status } = useAuth();
  const resource = useLinkResource(token);
  const download = useLinkDownload(token);
  const [failure, setFailure] = useState<Error | null>(null);

  useDocumentTitle(resource.data?.name ?? 'Shared link');

  const dead = resource.isError && resource.error instanceof ApiError && resource.error.status === 404;

  return (
    <div className="link-page">
      <header className="link-page__header">
        <Link className="link-page__brand" to="/">
          CloudVault
        </Link>
        <Link className="link-page__account" to={status === 'authenticated' ? '/drive' : '/sign-in'}>
          {status === 'authenticated' ? 'Go to My Drive' : 'Sign in'}
        </Link>
      </header>
      <main className="link-page__main" id="main" tabIndex={-1}>
        {resource.isPending ? (
          <Spinner label="Loading the shared item" />
        ) : resource.isError ? (
          <div className="link-page__unavailable">
            <h1>{dead ? 'This link is not available' : 'Could not open this link'}</h1>
            <Alert
              tone="error"
              requestId={resource.error instanceof ApiError ? resource.error.requestId : null}
            >
              {asApiError(resource.error).message}
            </Alert>
            {!dead && (
              <Button variant="secondary" onClick={() => void resource.refetch()}>
                Try again
              </Button>
            )}
          </div>
        ) : (
          <>
            <h1>{resource.data.name}</h1>
            <LinkFacts resource={resource.data} />
            {failure && (
              <Alert tone="error" title="Could not download the file" requestId={failure instanceof ApiError ? failure.requestId : null}>
                {failure.message}
              </Alert>
            )}
            {resource.data.resourceType === 'FOLDER' ? (
              <LinkFolder token={token} resource={resource.data} />
            ) : (
              resource.data.permission === 'DOWNLOAD' && (
                <Button
                  loading={download.isPending}
                  onClick={() =>
                    download.mutate(null, {
                      onError: (problem) => setFailure(asApiError(problem)),
                    })
                  }
                >
                  Download
                </Button>
              )
            )}
          </>
        )}
      </main>
    </div>
  );
}
