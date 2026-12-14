import { useRef, type ChangeEvent } from 'react';
import { formatBytes, formatPercent } from '../../app/format';
import { Button } from '../../components/Button';
import { useUploadManager, useUploads } from './uploadContext';
import type { UploadItem } from './uploadManager';

function statusText(item: UploadItem): string {
  if (item.status === 'uploading') {
    if (item.sessionId === null) {
      return 'Starting';
    }
    if (item.currentPart !== null && item.partCount !== null) {
      return `Uploading part ${item.currentPart} of ${item.partCount}`;
    }
    return 'Finishing';
  }
  if (item.status === 'paused') {
    return item.hasFile ? 'Paused' : 'Paused. Choose the file again to continue.';
  }
  if (item.status === 'failed') {
    return item.error ?? 'Failed';
  }
  return item.status === 'completed' ? 'Uploaded' : 'Waiting';
}

function summary(items: readonly UploadItem[]): string {
  const count = (statuses: readonly UploadItem['status'][]) =>
    items.filter((item) => statuses.includes(item.status)).length;
  const parts = [
    { label: 'in progress', value: count(['queued', 'uploading']) },
    { label: 'paused', value: count(['paused']) },
    { label: 'failed', value: count(['failed']) },
    { label: 'uploaded', value: count(['completed']) },
  ];
  return parts
    .filter((part) => part.value > 0)
    .map((part) => `${part.value} ${part.label}`)
    .join(' · ');
}

function UploadRow({ item }: { item: UploadItem }) {
  const manager = useUploadManager();
  const input = useRef<HTMLInputElement>(null);
  const finished = item.status === 'completed';
  const max = Math.max(item.size, 1);
  const sent = finished ? item.size : Math.min(item.uploadedBytes, item.size);

  function chooseFile(event: ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    // Reset the input so that choosing the same file again is seen as a change.
    event.target.value = '';
    if (file) {
      manager.provideFile(item.id, file);
    }
  }

  return (
    <li className={`upload upload--${item.status}`}>
      <div className="upload__info">
        <p className="upload__name">{item.fileName}</p>
        {item.targetFileName && <p className="upload__target">New version of {item.targetFileName}</p>}
        <p className="upload__status">{statusText(item)}</p>
        {item.status === 'failed' && item.requestId && (
          <p className="upload__request">
            Request ID: <code>{item.requestId}</code>
          </p>
        )}
        <progress
          className="upload__progress"
          value={finished ? max : Math.min(sent, max)}
          max={max}
          aria-label={`Upload progress for ${item.fileName}`}
        />
        <p className="upload__bytes">
          {formatBytes(sent)} of {formatBytes(item.size)} ({formatPercent(sent, item.size)})
        </p>
      </div>
      <div className="upload__actions">
        {(item.status === 'uploading' || item.status === 'queued') && (
          <Button variant="secondary" aria-label={`Pause upload of ${item.fileName}`} onClick={() => manager.pause(item.id)}>
            Pause
          </Button>
        )}
        {item.status === 'paused' && item.hasFile && (
          <Button variant="secondary" aria-label={`Resume upload of ${item.fileName}`} onClick={() => manager.resume(item.id)}>
            Resume
          </Button>
        )}
        {item.status === 'failed' && item.hasFile && (
          <Button variant="secondary" aria-label={`Retry upload of ${item.fileName}`} onClick={() => manager.resume(item.id)}>
            Retry
          </Button>
        )}
        {(item.status === 'paused' || item.status === 'failed') && !item.hasFile && (
          <Button
            variant="secondary"
            aria-label={`Choose file for upload of ${item.fileName}`}
            onClick={() => input.current?.click()}
          >
            Choose file
          </Button>
        )}
        {!finished && (
          <Button variant="secondary" aria-label={`Cancel upload of ${item.fileName}`} onClick={() => manager.cancel(item.id)}>
            Cancel
          </Button>
        )}
      </div>
      <input ref={input} type="file" className="upload__input" hidden onChange={chooseFile} />
    </li>
  );
}

/** Every upload of the signed-in user, with its progress and what can be done with it. */
export function UploadPanel() {
  const manager = useUploadManager();
  const uploads = useUploads();
  if (uploads.length === 0) {
    return null;
  }
  const finished = uploads.some((item) => item.status === 'completed');

  return (
    <section className="uploads" aria-labelledby="uploads-heading">
      <header className="uploads__header">
        <h2 className="uploads__title" id="uploads-heading">
          Uploads
        </h2>
        <p className="uploads__summary" aria-live="polite">
          {summary(uploads)}
        </p>
        {finished && (
          <Button variant="secondary" onClick={() => manager.clearFinished()}>
            Clear finished
          </Button>
        )}
      </header>
      <ul className="uploads__list">
        {uploads.map((item) => (
          <UploadRow key={item.id} item={item} />
        ))}
      </ul>
    </section>
  );
}
