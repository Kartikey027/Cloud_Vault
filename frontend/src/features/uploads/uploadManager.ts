import type { ApiClient } from '../../api/client';
import { ApiError, asApiError } from '../../api/problem';
import { abortUpload, completeUpload, createUpload, getUpload, uploadPart, type UploadSession } from './uploadApi';

export type UploadStatus =
  /** Waiting for its turn; the file is in memory. */
  | 'queued'
  /** Sending parts or asking the server to assemble the file. */
  | 'uploading'
  /** Stopped. It continues with `resume` while the file is in memory, with `provideFile` when it is not. */
  | 'paused'
  /** The last attempt failed; `resume` tries again. */
  | 'failed'
  /** The server has the file. */
  | 'completed';

export interface UploadItem {
  /** Identifies the upload in this browser. It is not the server's session id. */
  readonly id: string;
  readonly sessionId: string | null;
  readonly fileName: string;
  readonly size: number;
  readonly lastModified: number;
  readonly contentType: string | null;
  /** The folder the file goes to; `null` is the drive root. */
  readonly folderId: string | null;
  /** The file this upload adds a version to; `null` when it creates a new file. */
  readonly targetFileId: string | null;
  /** That file's name, shown next to the upload. */
  readonly targetFileName: string | null;
  readonly status: UploadStatus;
  /**
   * Whether the manager still holds the file's bytes. A reload loses them: a browser does not give
   * a page its files back, so the user has to choose the file again before the upload continues.
   */
  readonly hasFile: boolean;
  /** The bytes the server holds plus the bytes of the part being sent. */
  readonly uploadedBytes: number;
  readonly partCount: number | null;
  readonly chunkSize: number | null;
  /** The part being sent, or `null` while the server assembles the file. */
  readonly currentPart: number | null;
  readonly error: string | null;
  readonly requestId: string | null;
}

export interface KeyValueStorage {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

export interface UploadHost {
  client: ApiClient;
  userId: string;
  /** Called for every file the server accepted, so that listings and the quota can be read again. */
  onFileStored(fileId: string | null): void;
}

export interface UploadManagerOptions {
  /** Where unfinished uploads are remembered between reloads. `null` disables that. */
  storage?: KeyValueStorage | null;
  createId?: () => string;
}

type PendingStatus = Exclude<UploadStatus, 'completed'>;

interface StoredUpload {
  id: string;
  sessionId: string | null;
  fileName: string;
  size: number;
  lastModified: number;
  contentType: string | null;
  folderId: string | null;
  targetFileId: string | null;
  targetFileName: string | null;
  status: PendingStatus;
  uploadedBytes: number;
  partCount: number | null;
  chunkSize: number | null;
  error: string | null;
  requestId: string | null;
}

const STORAGE_PREFIX = 'cloudvault.uploads.';
const GONE_MESSAGE = 'This upload is no longer available on the server. It has to be started again.';

let fallbackCounter = 0;

function createUploadId(): string {
  const randomUuid = globalThis.crypto?.randomUUID;
  // `randomUUID` exists in secure contexts only. The id is local and never leaves the browser.
  return randomUuid
    ? randomUuid.call(globalThis.crypto)
    : `upload-${Date.now().toString(36)}-${(fallbackCounter += 1).toString(36)}`;
}

function browserStorage(): KeyValueStorage | null {
  try {
    return globalThis.localStorage ?? null;
  } catch {
    // Storage can be blocked outright, for example by a strict privacy setting.
    return null;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isNullableString(value: unknown): value is string | null {
  return value === null || typeof value === 'string';
}

function isNullableNumber(value: unknown): value is number | null {
  return value === null || typeof value === 'number';
}

/** A field that may be missing, because the entry was written before the field existed. */
function isOptionalNullableString(value: unknown): value is string | null | undefined {
  return value === undefined || isNullableString(value);
}

function isPendingStatus(value: unknown): value is PendingStatus {
  return value === 'queued' || value === 'uploading' || value === 'paused' || value === 'failed';
}

// What comes back from storage was written by an older version of the app or edited by hand, so
// every field is checked before it is used.
function isStoredUpload(value: unknown): value is StoredUpload {
  return (
    isRecord(value) &&
    typeof value.id === 'string' &&
    isNullableString(value.sessionId) &&
    typeof value.fileName === 'string' &&
    typeof value.size === 'number' &&
    typeof value.lastModified === 'number' &&
    isNullableString(value.contentType) &&
    isNullableString(value.folderId) &&
    isOptionalNullableString(value.targetFileId) &&
    isOptionalNullableString(value.targetFileName) &&
    isPendingStatus(value.status) &&
    typeof value.uploadedBytes === 'number' &&
    isNullableNumber(value.partCount) &&
    isNullableNumber(value.chunkSize) &&
    isNullableString(value.error) &&
    isNullableString(value.requestId)
  );
}

function isPending(item: UploadItem): item is UploadItem & { status: PendingStatus } {
  return item.status !== 'completed';
}

function isAbortError(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError';
}

function storedBytes(session: UploadSession): number {
  return session.parts.reduce((total, part) => total + part.size, 0);
}

/**
 * What the session is for, as the session tells it. A version keeps the name of the file it
 * extends, so the session's own file name is that file's name.
 */
function targetOf(session: UploadSession): Pick<UploadItem, 'targetFileId' | 'targetFileName'> {
  return {
    targetFileId: session.targetFileId,
    targetFileName: session.targetFileId === null ? null : session.fileName,
  };
}

/** A session that can still take parts, or be assembled again. */
function isOpen(session: UploadSession): boolean {
  return session.state === 'ACTIVE' || session.state === 'FINALIZING';
}

/**
 * Uploads files to the API, one file and one part at a time, and remembers unfinished uploads so
 * that they can be continued after a reload.
 *
 * The server's session is the source of truth for what has been stored: before continuing, the
 * session is read and only the parts it does not hold are sent. What is kept in the browser is the
 * session id and the file's identity — never its bytes, which a reload takes away.
 */
export class UploadManager {
  private items: readonly UploadItem[] = [];
  private readonly files = new Map<string, File>();
  /** Ids of uploads that were added before there was a user to upload them for. */
  private readonly unowned = new Set<string>();
  private readonly controllers = new Map<string, AbortController>();
  private readonly listeners = new Set<() => void>();
  private readonly storage: KeyValueStorage | null;
  private readonly createId: () => string;
  private host: UploadHost | null = null;
  private pumping = false;

  constructor(options: UploadManagerOptions = {}) {
    this.storage = options.storage === undefined ? browserStorage() : options.storage;
    this.createId = options.createId ?? createUploadId;
  }

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  getSnapshot = (): readonly UploadItem[] => this.items;

  /** Starts working for a user. The unfinished uploads of that user are read back from storage. */
  attach(host: UploadHost): void {
    const sameUser = this.host?.userId === host.userId;
    if (!sameUser) {
      // Files that were added before there was a user to upload them for are kept for this user.
      const early = this.items.filter((item) => this.unowned.has(item.id));
      const earlyFiles = early.flatMap((item) => {
        const file = this.files.get(item.id);
        return file ? [[item.id, file] as const] : [];
      });
      this.pauseAll();
      this.files.clear();
      for (const [id, file] of earlyFiles) {
        this.files.set(id, file);
      }
      const stored = this.load(host.userId).filter((item) => !this.unowned.has(item.id));
      this.items = [...stored, ...early];
      this.unowned.clear();
    }
    this.host = host;
    this.notify();
    if (!sameUser) {
      for (const item of this.items) {
        void this.reconcile(item.id);
      }
    }
    this.pump();
  }

  /** Stops every transfer. What was unfinished stays remembered for the same user. */
  detach(): void {
    this.pauseAll();
    this.host = null;
  }

  /**
   * Adds files to the folder. They are uploaded in the order they are given. Returns the names of
   * the files that were left out: the API stores nothing for an empty file.
   */
  addFiles(files: readonly File[], folderId: string | null): string[] {
    const rejected = files.filter((file) => file.size === 0).map((file) => file.name);
    for (const file of files.filter((candidate) => candidate.size > 0)) {
      this.enqueue(file, folderId, null);
    }
    return rejected;
  }

  /**
   * Uploads a new version of a file the user owns. The file keeps its name and its place; what a
   * download returns changes when the upload completes. Returns `false` for an empty file, which
   * the API stores nothing for.
   */
  addVersion(file: File, target: { id: string; name: string }): boolean {
    if (file.size === 0) {
      return false;
    }
    this.enqueue(file, null, target);
    return true;
  }

  private enqueue(file: File, folderId: string | null, target: { id: string; name: string } | null): void {
    const id = this.createId();
    this.files.set(id, file);
    const item: UploadItem = {
      id,
      sessionId: null,
      fileName: file.name,
      size: file.size,
      lastModified: file.lastModified,
      contentType: file.type || null,
      folderId,
      targetFileId: target?.id ?? null,
      targetFileName: target?.name ?? null,
      status: 'queued',
      hasFile: true,
      uploadedBytes: 0,
      partCount: null,
      chunkSize: null,
      currentPart: null,
      error: null,
      requestId: null,
    };
    if (!this.host) {
      // Nobody to upload them for yet. They wait until `attach` names the user.
      this.unowned.add(id);
    }
    this.items = [...this.items, item];
    this.save();
    this.notify();
    this.pump();
  }

  /** Stops an upload. A part that is being sent is abandoned; the server keeps what it received. */
  pause(id: string): void {
    const item = this.find(id);
    if (!item || (item.status !== 'uploading' && item.status !== 'queued')) {
      return;
    }
    this.patch(id, { status: 'paused', currentPart: null });
    this.controllers.get(id)?.abort();
    this.save();
  }

  /** Continues a paused or failed upload whose file is still in memory. */
  resume(id: string): void {
    const item = this.find(id);
    if (!item || !this.files.has(id) || (item.status !== 'paused' && item.status !== 'failed')) {
      return;
    }
    this.patch(id, { status: 'queued', error: null, requestId: null });
    this.save();
    this.pump();
  }

  /**
   * Continues an upload whose file was lost, typically by a reload. The file has to be the one the
   * upload was started with: same name, same size. Returns whether the upload was continued.
   */
  provideFile(id: string, file: File): boolean {
    const item = this.find(id);
    if (!item || this.files.has(id) || (item.status !== 'paused' && item.status !== 'failed')) {
      return false;
    }
    if (file.name !== item.fileName || file.size !== item.size) {
      this.patch(id, { error: `Choose “${item.fileName}” with the same size to continue this upload.` });
      this.save();
      return false;
    }
    this.files.set(id, file);
    this.patch(id, { status: 'queued', hasFile: true, error: null, requestId: null });
    this.save();
    this.pump();
    return true;
  }

  /** Gives up on an upload and ends its session on the server, which releases the quota it held. */
  cancel(id: string): void {
    const item = this.find(id);
    const client = this.host?.client;
    if (!item) {
      return;
    }
    this.remove(id);
    this.save();
    if (item.sessionId && client) {
      void abortUpload(client, item.sessionId).catch(() => undefined);
    }
  }

  clearFinished(): void {
    if (!this.items.some((item) => item.status === 'completed')) {
      return;
    }
    this.items = this.items.filter(isPending);
    this.notify();
  }

  /** Stops every transfer that is running or waiting. */
  pauseAll(): void {
    for (const controller of this.controllers.values()) {
      controller.abort();
    }
    this.controllers.clear();
    if (!this.items.some((item) => item.status === 'uploading' || item.status === 'queued')) {
      return;
    }
    this.items = this.items.map((item) =>
      item.status === 'uploading' || item.status === 'queued'
        ? Object.assign({}, item, { status: 'paused', currentPart: null })
        : item,
    );
    this.save();
    this.notify();
  }

  private find(id: string): UploadItem | undefined {
    return this.items.find((item) => item.id === id);
  }

  private isRunning(id: string): boolean {
    return this.find(id)?.status === 'uploading';
  }

  private patch(id: string, changes: Partial<UploadItem>): void {
    if (!this.find(id)) {
      return;
    }
    this.items = this.items.map((item) => (item.id === id ? Object.assign({}, item, changes) : item));
    this.notify();
  }

  private remove(id: string): void {
    this.controllers.get(id)?.abort();
    this.controllers.delete(id);
    this.files.delete(id);
    this.unowned.delete(id);
    this.items = this.items.filter((item) => item.id !== id);
    this.notify();
  }

  private notify(): void {
    for (const listener of this.listeners) {
      listener();
    }
  }

  private save(): void {
    const userId = this.host?.userId;
    if (!this.storage || !userId) {
      return;
    }
    const pending: StoredUpload[] = this.items.filter(isPending).map((item) => ({
      id: item.id,
      sessionId: item.sessionId,
      fileName: item.fileName,
      size: item.size,
      lastModified: item.lastModified,
      contentType: item.contentType,
      folderId: item.folderId,
      targetFileId: item.targetFileId,
      targetFileName: item.targetFileName,
      status: item.status,
      uploadedBytes: item.uploadedBytes,
      partCount: item.partCount,
      chunkSize: item.chunkSize,
      error: item.error,
      requestId: item.requestId,
    }));
    try {
      this.storage.setItem(`${STORAGE_PREFIX}${userId}`, JSON.stringify(pending));
    } catch {
      // Storage is full or blocked. The uploads still work; they are only not remembered.
    }
  }

  private load(userId: string): UploadItem[] {
    if (!this.storage) {
      return [];
    }
    let parsed: unknown;
    try {
      parsed = JSON.parse(this.storage.getItem(`${STORAGE_PREFIX}${userId}`) ?? 'null');
    } catch {
      return [];
    }
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed.filter(isStoredUpload).map((stored) =>
      // The file is gone, so nothing can be running until the user provides it again.
      Object.assign({}, stored, {
        targetFileId: stored.targetFileId ?? null,
        targetFileName: stored.targetFileName ?? null,
        status: stored.status === 'failed' ? 'failed' : 'paused',
        hasFile: false,
        currentPart: null,
      }),
    );
  }

  private pump(): void {
    if (this.pumping) {
      return;
    }
    this.pumping = true;
    void (async () => {
      try {
        // One upload at a time, each to the end: that is what makes a pause or a cancel decisive.
        /* oxlint-disable no-await-in-loop */
        for (;;) {
          const next = this.items.find((item) => item.status === 'queued');
          if (!next || !this.host) {
            break;
          }
          await this.run(next.id);
        }
        /* oxlint-enable no-await-in-loop */
      } finally {
        this.pumping = false;
      }
    })();
  }

  private async run(id: string): Promise<void> {
    const host = this.host;
    const item = this.find(id);
    if (!host || !item) {
      return;
    }
    const file = this.files.get(id);
    this.patch(id, { status: 'uploading', error: null, requestId: null });
    this.save();
    try {
      const existing = item.sessionId ? await getUpload(host.client, item.sessionId) : null;
      if (!this.find(id)) {
        return;
      }
      const session = existing ?? (await this.startSession(id, host.client, file));
      if (!session) {
        return;
      }
      if (session.state === 'COMPLETED') {
        this.finish(id, session.fileId);
        return;
      }
      if (!isOpen(session)) {
        this.fail(id, GONE_MESSAGE, null, true);
        return;
      }
      this.patch(id, {
        sessionId: session.id,
        chunkSize: session.chunkSize,
        partCount: session.partCount,
        uploadedBytes: storedBytes(session),
        ...targetOf(session),
      });
      this.save();
      if (!this.isRunning(id)) {
        return;
      }
      if (session.state === 'FINALIZING') {
        // The server has every part and only has to finish; the file is not needed any more.
        await this.finalize(id, host.client, session.id);
        return;
      }
      if (!file) {
        this.patch(id, { status: 'paused' });
        this.save();
        return;
      }
      await this.sendMissingParts(id, host.client, session, file);
      if (this.isRunning(id)) {
        await this.finalize(id, host.client, session.id);
      }
    } catch (error) {
      if (isAbortError(error)) {
        return;
      }
      this.fail(id, ...describeFailure(error));
    }
  }

  /** Creates the session. Resolves to `null` when the upload was cancelled while it was created. */
  private async startSession(id: string, client: ApiClient, file: File | undefined): Promise<UploadSession | null> {
    const item = this.find(id);
    if (!file || !item) {
      this.patch(id, { status: 'paused' });
      this.save();
      return null;
    }
    const session = await createUpload(
      client,
      item.targetFileId === null
        ? { fileName: item.fileName, folderId: item.folderId, size: item.size, contentType: item.contentType }
        : { targetFileId: item.targetFileId, size: item.size, contentType: item.contentType },
    );
    if (!this.find(id)) {
      // Cancelled before the session existed: it would otherwise hold quota until it expires.
      void abortUpload(client, session.id).catch(() => undefined);
      return null;
    }
    // Recorded even when the upload was paused meanwhile, so that the session is not lost.
    this.patch(id, { sessionId: session.id, chunkSize: session.chunkSize, partCount: session.partCount });
    this.save();
    return session;
  }

  private async sendMissingParts(
    id: string,
    client: ApiClient,
    session: UploadSession,
    file: File,
  ): Promise<void> {
    const stored = new Set(session.parts.map((part) => part.partNumber));
    let bytes = storedBytes(session);
    for (let partNumber = 1; partNumber <= session.partCount; partNumber += 1) {
      if (stored.has(partNumber)) {
        continue;
      }
      if (!this.isRunning(id)) {
        return;
      }
      const start = (partNumber - 1) * session.chunkSize;
      const body = file.slice(start, Math.min(start + session.chunkSize, file.size));
      const controller = new AbortController();
      this.controllers.set(id, controller);
      this.patch(id, { currentPart: partNumber });
      // Parts go one after another, so that progress is a share of the file and a pause is exact.
      /* oxlint-disable no-await-in-loop */
      let part;
      try {
        part = await uploadPart(client, session.id, partNumber, body, controller.signal, (loaded) => {
          if (this.isRunning(id)) {
            this.patch(id, { uploadedBytes: bytes + Math.min(loaded, body.size) });
          }
        });
      } finally {
        this.controllers.delete(id);
      }
      /* oxlint-enable no-await-in-loop */
      if (!this.find(id)) {
        return;
      }
      bytes += part.size;
      this.patch(id, { uploadedBytes: bytes, currentPart: null });
      this.save();
    }
  }

  private async finalize(id: string, client: ApiClient, sessionId: string): Promise<void> {
    this.patch(id, { currentPart: null });
    const file = await completeUpload(client, sessionId);
    if (this.find(id)) {
      this.finish(id, file.id);
    } else {
      // Cancelled while the server was assembling the file. The file exists, so it must be listed.
      this.host?.onFileStored(file.id);
    }
  }

  private finish(id: string, fileId: string | null): void {
    const item = this.find(id);
    if (!item) {
      return;
    }
    this.files.delete(id);
    this.patch(id, {
      status: 'completed',
      hasFile: false,
      uploadedBytes: item.size,
      currentPart: null,
      error: null,
      requestId: null,
    });
    this.save();
    this.host?.onFileStored(fileId);
  }

  private fail(id: string, message: string, requestId: string | null, sessionGone = false): void {
    const item = this.find(id);
    if (!item || item.status !== 'uploading') {
      return;
    }
    this.patch(id, {
      status: 'failed',
      currentPart: null,
      error: message,
      requestId,
      ...(sessionGone ? { sessionId: null, uploadedBytes: 0 } : {}),
    });
    this.save();
  }

  /** Reads what the server holds for an upload that was remembered from an earlier visit. */
  private async reconcile(id: string): Promise<void> {
    const host = this.host;
    const item = this.find(id);
    if (!host || !item?.sessionId) {
      return;
    }
    try {
      const session = await getUpload(host.client, item.sessionId);
      const current = this.find(id);
      if (!current) {
        return;
      }
      if (session.state === 'COMPLETED') {
        this.remove(id);
        this.save();
        host.onFileStored(session.fileId);
        return;
      }
      if (!isOpen(session)) {
        this.patch(id, {
          status: 'failed',
          sessionId: null,
          uploadedBytes: 0,
          error: GONE_MESSAGE,
          requestId: null,
        });
        this.save();
        return;
      }
      this.patch(id, {
        status: current.status === 'failed' ? 'failed' : 'paused',
        chunkSize: session.chunkSize,
        partCount: session.partCount,
        uploadedBytes: storedBytes(session),
        ...targetOf(session),
      });
      this.save();
      if (session.state === 'FINALIZING' && current.status !== 'failed') {
        this.patch(id, { status: 'queued' });
        this.save();
        this.pump();
      }
    } catch (error) {
      const failure = asApiError(error);
      if (failure instanceof ApiError && (failure.status === 404 || failure.status === 410)) {
        this.patch(id, {
          status: 'failed',
          sessionId: null,
          uploadedBytes: 0,
          error: GONE_MESSAGE,
          requestId: failure.requestId,
        });
        this.save();
      }
      // Anything else leaves the state unknown; it is read again when the upload is continued.
    }
  }
}

function describeFailure(error: unknown): [message: string, requestId: string | null, sessionGone: boolean] {
  const failure = asApiError(error);
  if (failure instanceof ApiError) {
    // A session that is gone, or that can no longer take parts, cannot be continued: the upload
    // has to start again with a new session.
    const gone = failure.status === 404 || failure.status === 410 || failure.code === 'upload.not_active';
    return [gone ? GONE_MESSAGE : failure.message, failure.requestId, gone];
  }
  return [failure.message, null, false];
}
