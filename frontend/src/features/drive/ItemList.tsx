import { Link } from 'react-router';
import { formatDate } from '../../app/format';
import { Button } from '../../components/Button';
import type { DriveEntry, FileEntry } from './entries';
import { folderPath } from './trail';
import type { DriveView } from './useTrail';

export function FolderIcon() {
  return (
    <svg className="item__icon" viewBox="0 0 24 24" width="24" height="24" aria-hidden="true" focusable="false">
      <path
        d="M3 6a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"
        fill="currentColor"
      />
    </svg>
  );
}

export function FileIcon() {
  return (
    <svg className="item__icon" viewBox="0 0 24 24" width="24" height="24" aria-hidden="true" focusable="false">
      <path
        d="M6 2h8l5 5v13a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM14 2v5h5"
        fill="none"
        stroke="currentColor"
        strokeWidth="1.5"
        strokeLinejoin="round"
      />
    </svg>
  );
}

export interface ItemListProps {
  entries: readonly DriveEntry[];
  view: DriveView;
  onRename: (entry: DriveEntry) => void;
  onMove: (entry: DriveEntry) => void;
  onDelete: (entry: DriveEntry) => void;
  onShare: (entry: DriveEntry) => void;
  onDownload: (entry: FileEntry) => void;
  onVersions: (entry: FileEntry) => void;
  /** The file whose download was asked for and has not started yet. */
  downloadingId: string | null;
}

/** The folders and files of one folder, as a grid of tiles or as a list of rows. */
export function ItemList({
  entries,
  view,
  onRename,
  onMove,
  onDelete,
  onShare,
  onDownload,
  onVersions,
  downloadingId,
}: ItemListProps) {
  return (
    <ul className={`items items--${view}`} aria-label="Folder contents">
      {entries.map((entry) => (
        <li className={`item item--${entry.kind}`} key={`${entry.kind}-${entry.id}`}>
          {entry.kind === 'folder' ? <FolderIcon /> : <FileIcon />}
          <div className="item__main">
            {entry.kind === 'folder' ? (
              <Link className="item__name" to={folderPath(entry.id)}>
                {entry.name}
              </Link>
            ) : (
              <span className="item__name">{entry.name}</span>
            )}
            <span className="item__meta">
              {entry.kind === 'folder' ? 'Folder' : 'File'} · Created {formatDate(entry.createdAt)}
            </span>
          </div>
          <div className="item__actions">
            {entry.kind === 'file' && (
              <Button
                variant="secondary"
                aria-label={`Download ${entry.name}`}
                loading={downloadingId === entry.id}
                onClick={() => onDownload(entry)}
              >
                Download
              </Button>
            )}
            {entry.kind === 'file' && (
              <Button variant="secondary" aria-label={`Versions of ${entry.name}`} onClick={() => onVersions(entry)}>
                Versions
              </Button>
            )}
            <Button variant="secondary" aria-label={`Share ${entry.name}`} onClick={() => onShare(entry)}>
              Share
            </Button>
            <Button variant="secondary" aria-label={`Rename ${entry.name}`} onClick={() => onRename(entry)}>
              Rename
            </Button>
            <Button variant="secondary" aria-label={`Move ${entry.name}`} onClick={() => onMove(entry)}>
              Move
            </Button>
            <Button variant="secondary" aria-label={`Delete ${entry.name}`} onClick={() => onDelete(entry)}>
              Delete
            </Button>
          </div>
        </li>
      ))}
    </ul>
  );
}
