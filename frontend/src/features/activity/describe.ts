import { formatBytes } from '../../app/format';
import type { ActivityEvent } from './activityApi';

export interface ActivityDescription {
  /** What happened, in a sentence. */
  title: string;
  /** A detail worth showing next to it, or `null`. */
  detail: string | null;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function text(metadata: unknown, key: string): string | null {
  if (!isRecord(metadata)) {
    return null;
  }
  const value = metadata[key];
  return typeof value === 'string' && value.length > 0 ? value : null;
}

function count(metadata: unknown, key: string): number | null {
  if (!isRecord(metadata)) {
    return null;
  }
  const value = metadata[key];
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

/** A name in quotes. */
function quoted(name: string): string {
  return `“${name}”`;
}

/** A name in quotes after the word it belongs to, or nothing when the event does not carry one. */
function ofName(name: string | null): string {
  return name === null ? '' : ` ${quoted(name)}`;
}

function resourceWord(value: string | null): string {
  return value === 'FOLDER' ? 'folder' : value === 'FILE' ? 'file' : 'item';
}

function capitalised(word: string): string {
  return `${word.charAt(0).toUpperCase()}${word.slice(1)}`;
}

function sizeDetail(metadata: unknown): string | null {
  const bytes = count(metadata, 'size');
  return bytes === null ? null : formatBytes(bytes);
}

function bytesDetail(metadata: unknown): string | null {
  const bytes = count(metadata, 'bytes');
  return bytes === null ? null : formatBytes(bytes);
}

function plural(amount: number, noun: string): string {
  return `${amount} ${noun}${amount === 1 ? '' : 's'}`;
}

/**
 * What an audit event says, in words. The event's `action` is the record; the `metadata` is
 * whatever the action stored with it, and is read defensively — a field that is missing or is not
 * what this version of the app expects only makes the sentence plainer. An action the app does not
 * know is shown as it is, so that nothing is hidden by a newer server.
 */
export function describeActivity(event: ActivityEvent): ActivityDescription {
  const { metadata } = event;
  const name = text(metadata, 'name');

  switch (event.action) {
    case 'AUTH_REGISTER':
      return { title: 'Account created', detail: null };
    case 'AUTH_LOGIN':
      return { title: 'Signed in', detail: null };
    case 'AUTH_LOGOUT':
      return { title: 'Signed out', detail: null };
    case 'AUTH_REFRESH':
      return { title: 'Session renewed', detail: null };
    case 'AUTH_REFRESH_REUSE_DETECTED':
      return { title: 'A refresh token was used twice, so every session was ended', detail: null };
    case 'FOLDER_CREATED':
      return { title: `Folder${ofName(name)} created`, detail: null };
    case 'FOLDER_RENAMED': {
      const from = text(metadata, 'oldName');
      const to = text(metadata, 'newName');
      return { title: `Folder${ofName(from)} renamed to ${to === null ? 'a new name' : quoted(to)}`, detail: null };
    }
    case 'FOLDER_MOVED':
      return { title: 'Folder moved', detail: null };
    case 'FOLDER_DELETED': {
      const folders = count(metadata, 'folders');
      const files = count(metadata, 'files');
      const parts = [
        folders === null ? null : plural(folders, 'folder'),
        files === null ? null : plural(files, 'file'),
      ];
      const removed = parts.some((part) => part !== null) ? parts.join(', ') : null;
      return { title: `Folder${ofName(name)} deleted`, detail: removed };
    }
    case 'FILE_RENAMED': {
      const from = text(metadata, 'oldName');
      const to = text(metadata, 'newName');
      return { title: `File${ofName(from)} renamed to ${to === null ? 'a new name' : quoted(to)}`, detail: null };
    }
    case 'FILE_MOVED':
      return { title: 'File moved', detail: null };
    case 'FILE_DELETED':
      return { title: `File${ofName(name)} deleted`, detail: null };
    case 'UPLOAD_STARTED':
      return { title: `Upload of ${name === null ? 'a file' : quoted(name)} started`, detail: sizeDetail(metadata) };
    case 'UPLOAD_ABORTED':
      return { title: 'Upload cancelled', detail: null };
    case 'UPLOAD_EXPIRED':
      return { title: 'Upload expired', detail: null };
    case 'UPLOAD_FAILED':
      return { title: 'Upload failed', detail: null };
    case 'FILE_UPLOADED':
      return { title: `File${ofName(name)} uploaded`, detail: sizeDetail(metadata) };
    case 'SHARE_CREATED': {
      const target = resourceWord(text(metadata, 'resourceType'));
      const recipient = text(metadata, 'recipientEmail');
      return {
        title:
          text(metadata, 'kind') === 'LINK'
            ? `Link to a ${target} created`
            : `${capitalised(target)} shared with ${recipient ?? 'someone'}`,
        detail: null,
      };
    }
    case 'SHARE_REVOKED': {
      const target = resourceWord(text(metadata, 'resourceType'));
      return { title: `Share on ${target === 'item' ? 'an item' : `a ${target}`} revoked`, detail: null };
    }
    case 'FILE_VERSION_UPLOADED': {
      const version = count(metadata, 'versionNumber');
      return {
        title: `Version ${version ?? '?'} of ${name === null ? 'a file' : quoted(name)} uploaded`,
        detail: sizeDetail(metadata),
      };
    }
    case 'FILE_VERSION_RESTORED': {
      const version = count(metadata, 'toVersionNumber');
      return { title: version === null ? 'An earlier version restored' : `Version ${version} restored`, detail: null };
    }
    case 'FILE_RESTORED':
      return { title: `File${ofName(name)} restored from the recycle bin`, detail: null };
    case 'FOLDER_RESTORED':
      return { title: `Folder${ofName(name)} restored from the recycle bin`, detail: null };
    case 'FILE_PURGED':
      return { title: `File${ofName(name)} permanently deleted`, detail: bytesDetail(metadata) };
    case 'FOLDER_PURGED': {
      const folders = count(metadata, 'folders');
      const files = count(metadata, 'files');
      const parts = [
        folders === null ? null : plural(folders, 'folder'),
        files === null ? null : plural(files, 'file'),
      ];
      return {
        title: `Folder${ofName(name)} permanently deleted`,
        detail: parts.some((part) => part !== null) ? parts.join(', ') : null,
      };
    }
    case 'QUOTA_REPAIRED':
      return { title: 'Storage usage corrected', detail: null };
    default:
      return { title: event.action, detail: null };
  }
}
