import { formatDate } from '../../app/format';
import { Button } from '../../components/Button';
import type { DriveEntry, FileEntry } from '../drive/entries';
import { FileIcon, FolderIcon } from '../drive/ItemList';
import type { DriveView } from '../drive/useTrail';

export interface LinkItemListProps {
  entries: readonly DriveEntry[];
  view: DriveView;
  /** Starts the download of a file, or `null` when the link does not allow downloads. */
  onDownload: ((entry: FileEntry) => void) | null;
  /** The file whose download was asked for and has not started yet. */
  downloadingId: string | null;
}

/**
 * The folders and files of a folder reached through a link, as a grid of tiles or as a list of
 * rows. A link only reads: the folders are listed but cannot be opened, and the download action
 * is there only when the link allows downloads.
 */
export function LinkItemList({ entries, view, onDownload, downloadingId }: LinkItemListProps) {
  return (
    <ul className={`items items--${view}`} aria-label="Shared folder contents">
      {entries.map((entry) => (
        <li className={`item item--${entry.kind}`} key={`${entry.kind}-${entry.id}`}>
          {entry.kind === 'folder' ? <FolderIcon /> : <FileIcon />}
          <div className="item__main">
            <span className="item__name">{entry.name}</span>
            <span className="item__meta">
              {entry.kind === 'folder' ? 'Folder' : 'File'} · Created {formatDate(entry.createdAt)}
            </span>
          </div>
          <div className="item__actions">
            {entry.kind === 'file' && onDownload && (
              <Button
                variant="secondary"
                aria-label={`Download ${entry.name}`}
                loading={downloadingId === entry.id}
                onClick={() => onDownload(entry)}
              >
                Download
              </Button>
            )}
          </div>
        </li>
      ))}
    </ul>
  );
}
