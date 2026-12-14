import { Link } from 'react-router';
import { Button } from '../../components/Button';
import { isFolder, toEntries } from './entries';
import { useFolderPages } from './queries';
import { folderPath, type TrailEntry } from './trail';
import { useFolderExpansion } from './useTrail';

const ROOT_KEY = 'root';

interface FolderTreeProps {
  /** The folders that are open because they lead to the folder being shown. */
  trail: readonly TrailEntry[];
  /** The folder that is marked as current; `null` is the drive root. */
  activeFolderId: string | null;
  /** `select` turns the tree into a picker: a folder is chosen instead of opened. */
  mode?: 'navigate' | 'select';
  onSelect?: (folder: TrailEntry) => void;
  /** Folders that cannot be chosen in `select` mode. */
  disabledIds?: ReadonlySet<string>;
  disabledRoot?: boolean;
}

interface FolderNodeProps {
  folderId: string | null;
  name: string;
  expanded: ReadonlySet<string>;
  onToggle: (folderId: string | null) => void;
  activeFolderId: string | null;
  mode: 'navigate' | 'select';
  onSelect?: (folder: TrailEntry) => void;
  disabledIds?: ReadonlySet<string>;
  disabledRoot: boolean;
}

function FolderNode({
  folderId,
  name,
  expanded,
  onToggle,
  activeFolderId,
  mode,
  onSelect,
  disabledIds,
  disabledRoot,
}: FolderNodeProps) {
  const isExpanded = expanded.has(folderId ?? ROOT_KEY);
  // The tree always lists by name, so it reads the same pages the folder view shows by default.
  const { data, hasNextPage, isFetchingNextPage, fetchNextPage } = useFolderPages(folderId, 'name', 'asc', isExpanded);
  const folders = data?.pages.flatMap((page) => toEntries(page.items).filter(isFolder)) ?? [];
  const isActive = activeFolderId === folderId;
  const disabled = folderId === null ? disabledRoot : (disabledIds?.has(folderId) ?? false);

  return (
    <li className="tree__node">
      <div className={`tree__row${isActive ? ' tree__row--active' : ''}`}>
        <button
          type="button"
          className="tree__toggle"
          aria-expanded={isExpanded}
          aria-label={`${isExpanded ? 'Collapse' : 'Expand'} ${name}`}
          onClick={() => onToggle(folderId)}
        >
          <span aria-hidden="true">{isExpanded ? '▾' : '▸'}</span>
        </button>
        {mode === 'select' ? (
          <button
            type="button"
            className="tree__label"
            aria-pressed={isActive}
            disabled={disabled}
            onClick={() => onSelect?.({ id: folderId, name })}
          >
            {name}
          </button>
        ) : (
          <Link className="tree__label" to={folderPath(folderId)} aria-current={isActive ? 'page' : undefined}>
            {name}
          </Link>
        )}
      </div>
      {isExpanded && (
        <ul className="tree__children">
          {folders.map((folder) => (
            <FolderNode
              key={folder.id}
              folderId={folder.id}
              name={folder.name}
              expanded={expanded}
              onToggle={onToggle}
              activeFolderId={activeFolderId}
              mode={mode}
              onSelect={onSelect}
              disabledIds={disabledIds}
              disabledRoot={disabledRoot}
            />
          ))}
          {hasNextPage && (
            <li className="tree__more">
              <Button variant="secondary" onClick={() => void fetchNextPage()} loading={isFetchingNextPage}>
                Show more folders
              </Button>
            </li>
          )}
          {data && folders.length === 0 && !hasNextPage && <li className="tree__empty">No subfolders</li>}
        </ul>
      )}
    </li>
  );
}

/**
 * The user's folders, opened one level at a time. The API lists the children of one folder, so a
 * folder's subfolders are read when it is expanded.
 */
export function FolderTree({
  trail,
  activeFolderId,
  mode = 'navigate',
  onSelect,
  disabledIds,
  disabledRoot = false,
}: FolderTreeProps) {
  const [expanded, toggle] = useFolderExpansion(trail);
  return (
    <nav className="tree" aria-label="Folders">
      <ul className="tree__list">
        <FolderNode
          folderId={null}
          name="My Drive"
          expanded={expanded}
          onToggle={toggle}
          activeFolderId={activeFolderId}
          mode={mode}
          onSelect={onSelect}
          disabledIds={disabledIds}
          disabledRoot={disabledRoot}
        />
      </ul>
    </nav>
  );
}
