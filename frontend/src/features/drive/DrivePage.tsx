import { useRef, useState, type ChangeEvent, type DragEvent } from 'react';
import { Link, useParams, useSearchParams } from 'react-router';
import { useDocumentTitle } from '../../app/useDocumentTitle';
import { ApiError, asApiError } from '../../api/problem';
import { Alert } from '../../components/Alert';
import { Button } from '../../components/Button';
import { Spinner } from '../../components/Spinner';
import { useUploadManager } from '../uploads/uploadContext';
import { Breadcrumbs } from './Breadcrumbs';
import { isSortField, isSortOrder, type SortField, type SortOrder } from './driveApi';
import { toEntries, type DriveEntry, type FileEntry } from './entries';
import { FolderTree } from './FolderTree';
import { DeleteDialog, MoveDialog, NewFolderDialog, RenameDialog } from './ItemDialogs';
import { ItemList } from './ItemList';
import { useDownloadFile, useFolderPages } from './queries';
import { useDriveView, useTrail } from './useTrail';

type DialogState = { kind: 'new' } | { kind: 'rename' | 'move' | 'delete'; entry: DriveEntry };

/** A message about what just happened in one folder; it is dropped when the user moves on. */
interface Notice {
  folderId: string | null;
  title: string;
  error: Error | null;
  names: string[];
}

/** The four orders the API offers, as one choice. */
const SORT_OPTIONS = [
  { value: 'name:asc', label: 'Name (A to Z)' },
  { value: 'name:desc', label: 'Name (Z to A)' },
  { value: 'createdAt:desc', label: 'Newest first' },
  { value: 'createdAt:asc', label: 'Oldest first' },
] as const;

function carriesFiles(event: DragEvent<HTMLElement>): boolean {
  return Array.from(event.dataTransfer.types).includes('Files');
}

function handleDragOver(event: DragEvent<HTMLElement>) {
  if (carriesFiles(event)) {
    // Without this the browser opens the dropped file instead of giving it to the page.
    event.preventDefault();
    event.dataTransfer.dropEffect = 'copy';
  }
}

/** One folder: its path, the tools that act on it, and its folders and files. */
export function DrivePage() {
  const { folderId } = useParams();
  const [searchParams, setSearchParams] = useSearchParams();
  const sortParam = searchParams.get('sort');
  const orderParam = searchParams.get('order');
  const sort: SortField = isSortField(sortParam) ? sortParam : 'name';
  const order: SortOrder = isSortOrder(orderParam) ? orderParam : 'asc';
  const currentFolderId = folderId ?? null;

  const { data, isPending, isError, error, hasNextPage, isFetchingNextPage, fetchNextPage, refetch } = useFolderPages(
    currentFolderId,
    sort,
    order,
  );
  const pages = data?.pages ?? [];
  const folder = pages[0]?.folder;
  const entries = pages.flatMap((page) => toEntries(page.items));
  const trail = useTrail(folder);
  const [view, setView] = useDriveView();
  const uploads = useUploadManager();
  const download = useDownloadFile();
  const [dialog, setDialog] = useState<DialogState | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [dragging, setDragging] = useState(false);
  const dragDepth = useRef(0);
  const fileInput = useRef<HTMLInputElement>(null);

  useDocumentTitle(folder?.name ?? 'My Drive');

  function changeSort(value: string) {
    const [rawSort, rawOrder] = value.split(':');
    const nextSort = rawSort ?? null;
    const nextOrder = rawOrder ?? null;
    if (!isSortField(nextSort) || !isSortOrder(nextOrder)) {
      return;
    }
    // The default order is left out of the address.
    setSearchParams(nextSort === 'name' && nextOrder === 'asc' ? {} : { sort: nextSort, order: nextOrder });
  }

  function addFiles(files: File[]) {
    const skipped = uploads.addFiles(files, currentFolderId);
    setNotice(
      skipped.length > 0
        ? { folderId: currentFolderId, title: 'Some files were not added', error: null, names: skipped }
        : null,
    );
  }

  function handleFiles(event: ChangeEvent<HTMLInputElement>) {
    const files = Array.from(event.target.files ?? []);
    // Reset the input so that choosing the same files again is seen as a change.
    event.target.value = '';
    if (files.length > 0) {
      addFiles(files);
    }
  }

  function handleDragEnter(event: DragEvent<HTMLElement>) {
    if (!carriesFiles(event)) {
      return;
    }
    event.preventDefault();
    dragDepth.current += 1;
    setDragging(true);
  }

  function handleDragLeave(event: DragEvent<HTMLElement>) {
    if (!carriesFiles(event)) {
      return;
    }
    // Leaving a child element is not leaving the folder, so the depth is counted.
    dragDepth.current = Math.max(0, dragDepth.current - 1);
    if (dragDepth.current === 0) {
      setDragging(false);
    }
  }

  function handleDrop(event: DragEvent<HTMLElement>) {
    event.preventDefault();
    dragDepth.current = 0;
    setDragging(false);
    const files = Array.from(event.dataTransfer.files);
    if (files.length > 0) {
      addFiles(files);
    }
  }

  function handleDownload(entry: FileEntry) {
    download.mutate(entry, {
      onError: (failure) =>
        setNotice({
          folderId: currentFolderId,
          title: 'Could not download the file',
          error: asApiError(failure),
          names: [],
        }),
    });
  }

  const closeDialog = () => setDialog(null);
  const failure = error ? asApiError(error) : null;
  const visibleNotice = notice?.folderId === currentFolderId ? notice : null;

  return (
    <div className="drive">
      <aside className="drive__sidebar">
        <FolderTree trail={trail} activeFolderId={currentFolderId} />
      </aside>
      <section className="drive__content" aria-labelledby="drive-heading">
        <h1 id="drive-heading">{folder?.name ?? 'My Drive'}</h1>
        {!isError && <Breadcrumbs trail={trail} />}
        <div className="drive__toolbar">
          <Button onClick={() => setDialog({ kind: 'new' })}>New folder</Button>
          <Button onClick={() => fileInput.current?.click()}>Upload</Button>
          <input ref={fileInput} className="drive__file-input" type="file" multiple hidden onChange={handleFiles} />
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
        <div
          className={`drive__items${dragging ? ' drive__items--dragging' : ''}`}
          onDragEnter={handleDragEnter}
          onDragOver={handleDragOver}
          onDragLeave={handleDragLeave}
          onDrop={handleDrop}
        >
          {dragging && <p className="drive__drop-hint">Drop files to upload them to this folder</p>}
          {visibleNotice && (
            <div className="drive__notice">
              <Alert
                tone="error"
                title={visibleNotice.title}
                requestId={visibleNotice.error instanceof ApiError ? visibleNotice.error.requestId : null}
              >
                {visibleNotice.error
                  ? visibleNotice.error.message
                  : `Empty files cannot be uploaded: ${visibleNotice.names.join(', ')}`}
              </Alert>
              <Button variant="secondary" onClick={() => setNotice(null)}>
                Dismiss
              </Button>
            </div>
          )}
          {isPending ? (
            <Spinner label="Loading folder" />
          ) : isError ? (
            <div className="drive__error">
              <Alert
                tone="error"
                title="Could not load this folder"
                requestId={failure instanceof ApiError ? failure.requestId : null}
              >
                {failure?.message}
              </Alert>
              <div className="drive__error-actions">
                <Button variant="secondary" onClick={() => void refetch()}>
                  Try again
                </Button>
                {currentFolderId !== null && (
                  <Link className="button button--secondary" to="/drive">
                    Go to My Drive
                  </Link>
                )}
              </div>
            </div>
          ) : (
            <>
              {entries.length === 0 ? (
                <p className="drive__empty">This folder is empty. Drop files here or use Upload to add files.</p>
              ) : (
                <ItemList
                  entries={entries}
                  view={view}
                  onRename={(entry) => setDialog({ kind: 'rename', entry })}
                  onMove={(entry) => setDialog({ kind: 'move', entry })}
                  onDelete={(entry) => setDialog({ kind: 'delete', entry })}
                  onDownload={handleDownload}
                  downloadingId={download.isPending ? (download.variables?.id ?? null) : null}
                />
              )}
              {hasNextPage && (
                <div className="drive__more">
                  <Button variant="secondary" onClick={() => void fetchNextPage()} loading={isFetchingNextPage}>
                    Load more
                  </Button>
                </div>
              )}
            </>
          )}
        </div>
      </section>
      {dialog?.kind === 'new' && <NewFolderDialog parentId={currentFolderId} onClose={closeDialog} />}
      {dialog?.kind === 'rename' && <RenameDialog entry={dialog.entry} onClose={closeDialog} />}
      {dialog?.kind === 'move' && <MoveDialog entry={dialog.entry} trail={trail} onClose={closeDialog} />}
      {dialog?.kind === 'delete' && <DeleteDialog entry={dialog.entry} onClose={closeDialog} />}
    </div>
  );
}
