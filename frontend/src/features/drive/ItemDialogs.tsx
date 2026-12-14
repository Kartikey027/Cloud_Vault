import { useState } from 'react';
import { Alert } from '../../components/Alert';
import { Dialog } from '../../components/Dialog';
import { TextField } from '../../components/TextField';
import { ApiError, asApiError } from '../../api/problem';
import { parentOf, type DriveEntry } from './entries';
import { FolderTree } from './FolderTree';
import { useCreateFolder, useDeleteItem, useUpdateItem } from './queries';
import type { TrailEntry } from './trail';
import { normalizeItemName, validateItemName } from './validation';

/** The message for a field the server rejected, when the last failure named one. */
function fieldMessage(failure: Error | null, field: string): string | undefined {
  return failure instanceof ApiError ? failure.messageFor(field) : undefined;
}

function Failure({ title, error }: { title: string; error: Error }) {
  return (
    <Alert tone="error" title={title} requestId={error instanceof ApiError ? error.requestId : null}>
      {error.message}
    </Alert>
  );
}

export function NewFolderDialog({ parentId, onClose }: { parentId: string | null; onClose: () => void }) {
  const [name, setName] = useState('');
  const [invalid, setInvalid] = useState<string | undefined>(undefined);
  const [failure, setFailure] = useState<Error | null>(null);
  const create = useCreateFolder();

  async function submit() {
    const problem = validateItemName(name, 'Folder name');
    setInvalid(problem);
    setFailure(null);
    if (problem) {
      return;
    }
    try {
      await create.mutateAsync({ name: normalizeItemName(name), parentId });
      onClose();
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  return (
    <Dialog title="New folder" submitLabel="Create" busy={create.isPending} onSubmit={submit} onClose={onClose}>
      <TextField
        label="Folder name"
        value={name}
        onChange={(event) => setName(event.target.value)}
        error={invalid ?? fieldMessage(failure, 'name')}
      />
      {failure && <Failure title="Could not create the folder" error={failure} />}
    </Dialog>
  );
}

export function RenameDialog({ entry, onClose }: { entry: DriveEntry; onClose: () => void }) {
  const [name, setName] = useState(entry.name);
  const [invalid, setInvalid] = useState<string | undefined>(undefined);
  const [failure, setFailure] = useState<Error | null>(null);
  const update = useUpdateItem();
  const label = entry.kind === 'folder' ? 'Folder name' : 'File name';

  async function submit() {
    const problem = validateItemName(name, label);
    setInvalid(problem);
    setFailure(null);
    if (problem) {
      return;
    }
    try {
      await update.mutateAsync({ entry, patch: { name: normalizeItemName(name) } });
      onClose();
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  return (
    <Dialog title={`Rename “${entry.name}”`} submitLabel="Save" busy={update.isPending} onSubmit={submit} onClose={onClose}>
      <TextField
        label={label}
        value={name}
        onChange={(event) => setName(event.target.value)}
        error={invalid ?? fieldMessage(failure, entry.kind === 'folder' ? 'name' : 'displayName')}
      />
      {failure && <Failure title="Could not rename" error={failure} />}
    </Dialog>
  );
}

export function MoveDialog({
  entry,
  trail,
  onClose,
}: {
  entry: DriveEntry;
  trail: readonly TrailEntry[];
  onClose: () => void;
}) {
  const currentParent = parentOf(entry);
  const [destination, setDestination] = useState<TrailEntry>({ id: currentParent, name: 'My Drive' });
  const [failure, setFailure] = useState<Error | null>(null);
  const update = useUpdateItem();
  // The item itself is never a destination, and neither is the folder it is already in.
  const disabledIds = new Set([entry.id, ...(currentParent === null ? [] : [currentParent])]);

  async function submit() {
    setFailure(null);
    try {
      await update.mutateAsync({ entry, patch: { parentId: destination.id } });
      onClose();
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  return (
    <Dialog
      title={`Move “${entry.name}”`}
      description="Choose the folder to move it to."
      submitLabel="Move"
      busy={update.isPending}
      submitDisabled={destination.id === currentParent}
      onSubmit={submit}
      onClose={onClose}
    >
      <div className="move">
        <FolderTree
          trail={trail}
          activeFolderId={destination.id}
          mode="select"
          onSelect={setDestination}
          disabledIds={disabledIds}
          disabledRoot={currentParent === null}
        />
      </div>
      <p className="move__destination">
        {destination.id === currentParent ? 'It is already in this folder.' : `New location: ${destination.name}`}
      </p>
      {failure && <Failure title="Could not move" error={failure} />}
    </Dialog>
  );
}

export function DeleteDialog({ entry, onClose }: { entry: DriveEntry; onClose: () => void }) {
  const [failure, setFailure] = useState<Error | null>(null);
  const remove = useDeleteItem();

  async function submit() {
    setFailure(null);
    try {
      await remove.mutateAsync(entry);
      onClose();
    } catch (error) {
      setFailure(asApiError(error));
    }
  }

  return (
    <Dialog
      title={`Delete “${entry.name}”?`}
      description={
        entry.kind === 'folder'
          ? 'The folder and everything in it are moved to the recycle bin.'
          : 'The file is moved to the recycle bin.'
      }
      submitLabel="Delete"
      busy={remove.isPending}
      onSubmit={submit}
      onClose={onClose}
    >
      {failure && <Failure title="Could not delete" error={failure} />}
    </Dialog>
  );
}
