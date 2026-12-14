/**
 * An in-memory stand-in for the API. Tests run the real client, the real session handling and the
 * real pages against it, so only the network is replaced. It follows the contract of the endpoints
 * the app uses — paths, status codes, problem documents, keyset cursors and upload sessions — and
 * nothing else; the rules of the backend live in the backend.
 */
import type { XhrLike } from '../api/client';
import { normalizeItemName, validateItemName } from '../features/drive/validation';

export interface SeedUser {
  email: string;
  password: string;
  displayName?: string;
}

export interface RecordedRequest {
  method: string;
  path: string;
  authorization: string | null;
}

export interface FakeApiOptions {
  /** The chunk size of new upload sessions. The real API's default is 8 MiB. */
  chunkSize?: number;
  /** The quota every account has. */
  quotaBytes?: number;
  /** The bytes an account has used before it stores anything. */
  usedBytes?: number;
  maxFileSize?: number;
  maxActiveUploads?: number;
}

export type ShareResourceType = 'FILE' | 'FOLDER';
export type SharePermission = 'VIEW' | 'DOWNLOAD';

export interface SeedShare {
  resourceType: ShareResourceType;
  resourceId: string;
  /** The recipient's address. Left out, or `null`, for a link that anybody can use. */
  recipientEmail?: string | null;
  permission: SharePermission;
  /** When the share ends. A seeded share may already have ended, which the API would not allow. */
  expiresAt?: string | null;
}

export interface SeedActivity {
  action: string;
  resourceType?: string;
  resourceId?: string | null;
  metadata?: Record<string, unknown>;
  createdAt?: string;
}

export interface FakeApi {
  fetch: (input: Request) => Promise<Response>;
  /** An `XMLHttpRequest` that talks to this stand-in, for `createApiClient({ createXhr })`. */
  createXhr: () => XhrLike;
  /** Every request the client made, in order. */
  requests: RecordedRequest[];
  /** Signs in outside the app, which leaves a valid refresh cookie behind. */
  signIn(email: string, password: string): Promise<void>;
  /** Invalidates every access token issued so far, as if they had expired. */
  expireAccessTokens(): void;
  /** Removes the refresh cookie, as a sign-out in another tab would. */
  dropRefreshCookie(): void;
  /** Makes every request fail the way `fetch` fails when the server cannot be reached. */
  setOffline(offline: boolean): void;
  /** The newest access token of a user, for requests a test makes itself. */
  accessTokenOf(email: string): string;
  /** Holds every part upload after part number `after` until the returned function is called. */
  holdParts(after?: number): () => void;
  /** Holds every completion until the returned function is called. */
  holdCompletions(): () => void;
  /** Makes the next `count` part uploads fail the way a server error does. */
  failParts(count: number): void;
  /** Ends a session the way the sweeper does when a session is abandoned. */
  expireUpload(uploadId: string): void;
  uploadState(uploadId: string): string | null;
  /** The session that was created last, for a test that never sees the response itself. */
  latestUploadId(): string | null;
  /** What is stored for a file, or `null` when the file has no content or does not exist. */
  contentOf(fileId: string): Uint8Array | null;
  /** Stores a share for an owner without the checks the API makes, and returns its id and link token. */
  seedShare(owner: string, share: SeedShare): { shareId: string; token: string | null };
  /** Adds an event to a user's activity and returns its id. */
  seedActivity(user: string, event: SeedActivity): string;
  /** The version a file's downloads return. */
  currentVersionOf(fileId: string): string | null;
  /** The ids of a file's versions, oldest first. */
  versionIdsOf(fileId: string): string[];
}

interface StoredUser {
  id: string;
  email: string;
  password: string;
  displayName: string | null;
  createdAt: string;
}

interface StoredFolder {
  id: string;
  ownerId: string;
  parentId: string | null;
  name: string;
  createdAt: string;
  updatedAt: string;
  deleted: boolean;
}

interface StoredFile {
  id: string;
  ownerId: string;
  folderId: string | null;
  displayName: string;
  state: string;
  currentVersionId: string | null;
  createdAt: string;
  updatedAt: string;
  deleted: boolean;
  contentType: string | null;
  content: Bytes | null;
}

type UploadState = 'ACTIVE' | 'FINALIZING' | 'COMPLETED' | 'ABORTED' | 'EXPIRED' | 'FAILED';

interface StoredUpload {
  id: string;
  ownerId: string;
  fileName: string;
  folderId: string | null;
  targetFileId: string | null;
  size: number;
  chunkSize: number;
  partCount: number;
  contentType: string;
  state: UploadState;
  parts: Map<number, Bytes>;
  fileId: string | null;
  createdAt: string;
  expiresAt: string;
}

interface StoredVersion {
  id: string;
  fileId: string;
  versionNumber: number;
  content: Bytes;
  sha256: string;
  contentType: string | null;
  createdAt: string;
}

interface StoredShare {
  id: string;
  resourceType: ShareResourceType;
  resourceId: string;
  creatorId: string;
  recipientEmail: string | null;
  /** The link's token. The API stores only its hash; the stand-in keeps the token to resolve it. */
  token: string | null;
  permission: SharePermission;
  createdAt: string;
  expiresAt: string | null;
  revokedAt: string | null;
  /** The order rows were stored in, which decides between rows with the same creation time. */
  ordinal: number;
}

interface StoredActivity {
  id: string;
  userId: string;
  action: string;
  resourceType: string;
  resourceId: string | null;
  metadata: Record<string, unknown>;
  createdAt: string;
  ordinal: number;
}

type Entry = { kind: 'folder'; record: StoredFolder } | { kind: 'file'; record: StoredFile };

/** File content as `fetch` and `Blob` accept it. */
type Bytes = Uint8Array<ArrayBuffer>;

interface Gate {
  promise: Promise<void>;
  release: () => void;
  /** Part numbers up to this one go through; the ones after it wait. */
  after: number;
}

const BASE_URL = 'http://api.test';
const REQUEST_ID = 'req-fake';
const DEFAULT_CHUNK_SIZE = 1024;
const TITLES: Readonly<Record<number, string>> = {
  400: 'Bad Request',
  401: 'Unauthorized',
  403: 'Forbidden',
  404: 'Not Found',
  409: 'Conflict',
  410: 'Gone',
  413: 'Payload Too Large',
  500: 'Internal Server Error',
};
const FOLDER_CHILDREN = /^\/api\/v1\/folders\/([^/]+)\/children$/;
const FOLDER_ITEM = /^\/api\/v1\/folders\/([^/]+)$/;
const FILE_ITEM = /^\/api\/v1\/files\/([^/]+)$/;
const FILE_DOWNLOAD = /^\/api\/v1\/files\/([^/]+)\/download$/;
const OBJECT = /^\/api\/v1\/_objects\/([^/]+)$/;
const UPLOAD_ITEM = /^\/api\/v1\/uploads\/([^/]+)$/;
const UPLOAD_PART = /^\/api\/v1\/uploads\/([^/]+)\/parts\/(\d+)$/;
const UPLOAD_COMPLETE = /^\/api\/v1\/uploads\/([^/]+)\/complete$/;
const UPLOAD_ABORT = /^\/api\/v1\/uploads\/([^/]+)\/abort$/;
const SHARE_ITEM = /^\/api\/v1\/shares\/([^/]+)$/;
const LINK_CHILDREN = /^\/api\/v1\/shares\/([^/]+)\/children$/;
const LINK_DOWNLOAD = /^\/api\/v1\/shares\/([^/]+)\/download$/;
const LINK_FILE_DOWNLOAD = /^\/api\/v1\/shares\/([^/]+)\/files\/([^/]+)\/download$/;
const FILE_VERSIONS = /^\/api\/v1\/files\/([^/]+)\/versions$/;
const VERSION_RESTORE = /^\/api\/v1\/files\/([^/]+)\/versions\/([^/]+)\/restore$/;
const LINK_TOKEN = /^[A-Za-z0-9_-]{43}$/;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const DEFAULT_LINK_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const MAX_TTL_MS = 365 * 24 * 60 * 60 * 1000;
const MAX_TTL_DAYS = 365;
const DEFAULT_PAGE_SIZE = 50;
const MAX_PAGE_SIZE = 200;

function problem(status: number, code: string, detail: string, path: string, errors?: unknown[]): Response {
  return new Response(
    JSON.stringify({
      type: `urn:cloudvault:error:${code}`,
      title: TITLES[status] ?? 'Error',
      status,
      detail,
      instance: path,
      code,
      requestId: REQUEST_ID,
      timestamp: '2026-01-01T00:00:00Z',
      ...(errors ? { errors } : {}),
    }),
    { status, headers: { 'Content-Type': 'application/problem+json', 'X-Request-Id': REQUEST_ID } },
  );
}

function validation(path: string, errors: { field: string; message: string }[]): Response {
  return problem(400, 'validation_error', 'Request validation failed.', path, errors);
}

/** Every way a link can be dead looks the same, so a token cannot be probed for existence. */
function linkNotFound(path: string): Response {
  return problem(
    404,
    'share.not_found',
    'The link is invalid, expired or revoked, or the shared item no longer exists.',
    path,
  );
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'X-Request-Id': REQUEST_ID },
  });
}

function noContent(): Response {
  return new Response(null, { status: 204, headers: { 'X-Request-Id': REQUEST_ID } });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

/** The state as it is now: reading the field directly would keep the narrowing of an earlier check. */
function stateOf(upload: StoredUpload): UploadState {
  return upload.state;
}

function compare(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

function idOf(entry: Entry): string {
  return entry.record.id;
}

function nameOf(entry: Entry): string {
  return entry.kind === 'folder' ? entry.record.name : entry.record.displayName;
}

function createdAtOf(entry: Entry): string {
  return entry.record.createdAt;
}

function readName(
  body: Record<string, unknown>,
  field: string,
  label: string,
  path: string,
): { name: string } | { problem: Response } {
  const raw = body[field];
  if (typeof raw !== 'string') {
    return { problem: validation(path, [{ field, message: `${label} is required.` }]) };
  }
  const message = validateItemName(raw, label);
  if (message) {
    return { problem: validation(path, [{ field, message }]) };
  }
  return { name: normalizeItemName(raw) };
}

/** Folders first, then files; each group in the order asked for, with the id as a tie-breaker. */
function orderEntries(entries: Entry[], sort: string, order: string): Entry[] {
  const direction = order === 'desc' ? -1 : 1;
  const rank = (entry: Entry) => (entry.kind === 'folder' ? 0 : 1);
  const key = (entry: Entry) => (sort === 'name' ? nameOf(entry).toLowerCase() : createdAtOf(entry));
  return entries.toSorted(
    (a, b) =>
      rank(a) - rank(b) ||
      direction * compare(key(a), key(b)) ||
      direction * compare(idOf(a), idOf(b)),
  );
}

/** Where a page continues: after the entry the cursor names. `null` when the cursor does not fit. */
function positionAfterCursor(ordered: Entry[], cursor: string, sort: string, order: string): number | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(atob(cursor));
  } catch {
    return null;
  }
  if (!isRecord(parsed) || parsed.s !== sort || parsed.o !== order || typeof parsed.i !== 'string') {
    return null;
  }
  const position = ordered.findIndex((entry) => idOf(entry) === parsed.i);
  return position === -1 ? null : position + 1;
}

/** Where a page continues: after the row the cursor names, within the listing the cursor was made for. */
function positionAfter(ordered: readonly { id: string }[], cursor: string, scope: string): number | null {
  let parsed: unknown;
  try {
    parsed = JSON.parse(atob(cursor));
  } catch {
    return null;
  }
  if (!isRecord(parsed) || parsed.scope !== scope || typeof parsed.id !== 'string') {
    return null;
  }
  const position = ordered.findIndex((row) => row.id === parsed.id);
  return position === -1 ? null : position + 1;
}

interface ListingPage<T> {
  items: T[];
  nextCursor: string | null;
}

/** One page of a list that is already in the order its endpoint returns. */
function pageOf<T extends { id: string }>(
  ordered: T[],
  cursor: string | null,
  limit: number,
  scope: string,
  path: string,
): ListingPage<T> | { problem: Response } {
  let start = 0;
  if (cursor !== null) {
    const position = positionAfter(ordered, cursor, scope);
    if (position === null) {
      return { problem: problem(400, 'invalid_cursor', 'The cursor is not valid for this listing.', path) };
    }
    start = position;
  }
  const items = ordered.slice(start, start + limit);
  const last = items.at(-1);
  const nextCursor = last && start + limit < ordered.length ? btoa(JSON.stringify({ scope, id: last.id })) : null;
  return { items, nextCursor };
}

/** The page size a listing asks for. The API caps a page instead of refusing a large one. */
function readLimit(query: URLSearchParams, path: string): { limit: number } | { problem: Response } {
  const raw = query.get('limit');
  if (raw === null) {
    return { limit: DEFAULT_PAGE_SIZE };
  }
  const parsed = Number(raw);
  if (!Number.isInteger(parsed) || parsed < 1) {
    return { problem: validation(path, [{ field: 'limit', message: 'Limit must be at least 1.' }]) };
  }
  return { limit: Math.min(parsed, MAX_PAGE_SIZE) };
}

/** Newest first; rows stored with the same creation time stay in reverse order of storage. */
function newestFirst(a: { createdAt: string; ordinal: number }, b: { createdAt: string; ordinal: number }): number {
  return compare(b.createdAt, a.createdAt) || b.ordinal - a.ordinal;
}

async function sha256Hex(content: Bytes): Promise<string> {
  const digest = await globalThis.crypto.subtle.digest('SHA-256', content);
  return [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, '0')).join('');
}

function openGate(after: number): Gate {
  let release: (() => void) | undefined;
  const promise = new Promise<void>((resolve) => {
    release = resolve;
  });
  return {
    promise,
    after,
    release: () => {
      release?.();
    },
  };
}

export function createFakeApi(seed: readonly SeedUser[] = [], options: FakeApiOptions = {}): FakeApi {
  const chunkSize = options.chunkSize ?? DEFAULT_CHUNK_SIZE;
  const quotaBytes = options.quotaBytes ?? 10_000_000_000;
  const baseUsed = options.usedBytes ?? 1_200_000_000;
  const maxFileSize = options.maxFileSize ?? 64 * 1024 * 1024;
  const maxActiveUploads = options.maxActiveUploads ?? 10;

  const users = new Map<string, StoredUser>();
  const tokenOwners = new Map<string, string>();
  const newestTokens = new Map<string, string>();
  const folders = new Map<string, StoredFolder>();
  const files = new Map<string, StoredFile>();
  const uploads = new Map<string, StoredUpload>();
  const objectTokens = new Map<string, string>();
  const versions = new Map<string, StoredVersion>();
  const shares = new Map<string, StoredShare>();
  const activity: StoredActivity[] = [];
  const requests: RecordedRequest[] = [];
  let sessionId: string | null = null;
  let refreshOwner: string | null = null;
  let issued = 0;
  let sequence = 0;
  let ticks = 0;
  let offline = false;
  let partGate: Gate | null = null;
  let completionGate: Gate | null = null;
  let partFailures = 0;

  for (const user of seed) {
    store({ email: user.email, password: user.password, displayName: user.displayName ?? null });
  }

  /** Creation times increase with every call, so that sorting by date is deterministic. */
  function now(): string {
    ticks += 1;
    return new Date(Date.UTC(2026, 0, 1, 0, 0, ticks)).toISOString();
  }

  function nextId(kind: number): string {
    sequence += 1;
    return `${kind}0000000-0000-4000-8000-${String(sequence).padStart(12, '0')}`;
  }

  function store(input: { email: string; password: string; displayName: string | null }): StoredUser {
    const email = input.email.trim().toLowerCase();
    const user: StoredUser = {
      id: `00000000-0000-4000-8000-${String(users.size + 1).padStart(12, '0')}`,
      email,
      password: input.password,
      displayName: input.displayName,
      createdAt: '2026-01-01T00:00:00Z',
    };
    users.set(email, user);
    return user;
  }

  /** Adds an event to a user's activity, as the API's audit trail does for everything it changes. */
  function record(
    userId: string,
    action: string,
    resourceType: string,
    resourceId: string | null,
    metadata: Record<string, unknown>,
  ): void {
    activity.push({
      id: nextId(8),
      userId,
      action,
      resourceType,
      resourceId,
      metadata,
      createdAt: now(),
      ordinal: sequence,
    });
  }

  function issueAccessToken(email: string): string {
    issued += 1;
    const token = `access-${issued}`;
    tokenOwners.set(token, email);
    newestTokens.set(email, token);
    return token;
  }

  function authResponse(user: StoredUser): Response {
    return json({
      accessToken: issueAccessToken(user.email),
      tokenType: 'Bearer',
      expiresIn: 900,
      user: { id: user.id, email: user.email, displayName: user.displayName },
    });
  }

  function userOf(authorization: string | null): StoredUser | undefined {
    const token = authorization?.startsWith('Bearer ') ? authorization.slice('Bearer '.length) : '';
    const email = tokenOwners.get(token);
    return email ? users.get(email) : undefined;
  }

  function quotaOf(user: StoredUser) {
    const used = [...files.values()]
      .filter((file) => file.ownerId === user.id)
      .reduce((total, file) => total + (file.content?.length ?? 0), 0);
    const reserved = [...uploads.values()]
      .filter((upload) => upload.ownerId === user.id && (upload.state === 'ACTIVE' || upload.state === 'FINALIZING'))
      .reduce((total, upload) => total + upload.size, 0);
    return {
      quotaBytes,
      usedBytes: baseUsed + used,
      reservedBytes: reserved,
      availableBytes: Math.max(0, quotaBytes - baseUsed - used - reserved),
    };
  }

  function profile(user: StoredUser, status = 200): Response {
    return json(
      {
        id: user.id,
        email: user.email,
        displayName: user.displayName,
        status: 'ACTIVE',
        createdAt: user.createdAt,
        quota: quotaOf(user),
      },
      status,
    );
  }

  function register(body: Record<string, unknown>, path: string): Response {
    const email = typeof body.email === 'string' ? body.email.trim().toLowerCase() : '';
    const password = typeof body.password === 'string' ? body.password : '';
    const displayName = typeof body.displayName === 'string' ? body.displayName.trim() || null : null;
    const errors: { field: string; message: string }[] = [];
    if (!email) {
      errors.push({ field: 'email', message: 'must not be blank' });
    }
    if (password.length < 12) {
      errors.push({ field: 'password', message: 'Password must be at least 12 characters long.' });
    } else if (new TextEncoder().encode(password).length > 72) {
      errors.push({ field: 'password', message: 'Password must not exceed 72 bytes when encoded as UTF-8.' });
    }
    if (errors.length > 0) {
      return validation(path, errors);
    }
    if (users.has(email)) {
      return problem(409, 'auth.email_taken', 'An account with this email already exists.', path);
    }
    const user = store({ email, password, displayName });
    record(user.id, 'AUTH_REGISTER', 'USER', user.id, { email: user.email });
    return profile(user, 201);
  }

  function login(body: Record<string, unknown>, path: string): Response {
    const email = typeof body.email === 'string' ? body.email.trim().toLowerCase() : '';
    const password = typeof body.password === 'string' ? body.password : '';
    const user = users.get(email);
    if (!user || user.password !== password) {
      return problem(401, 'auth.invalid_credentials', 'Invalid email or password.', path);
    }
    refreshOwner = user.email;
    sessionId = nextId(9);
    record(user.id, 'AUTH_LOGIN', 'USER', user.id, { sessionId });
    return authResponse(user);
  }

  function refresh(path: string): Response {
    const user = refreshOwner ? users.get(refreshOwner) : undefined;
    if (!user) {
      return problem(401, 'auth.refresh_missing', 'The refresh token is missing.', path);
    }
    record(user.id, 'AUTH_REFRESH', 'USER', user.id, { sessionId });
    return authResponse(user);
  }

  // ---- Drive ----------------------------------------------------------------------------------

  function folderDto(folder: StoredFolder | null) {
    return folder
      ? {
          id: folder.id,
          parentId: folder.parentId,
          name: folder.name,
          createdAt: folder.createdAt,
          updatedAt: folder.updatedAt,
        }
      : { id: null, parentId: null, name: 'My Drive', createdAt: null, updatedAt: null };
  }

  function fileDto(file: StoredFile) {
    return {
      id: file.id,
      folderId: file.folderId,
      displayName: file.displayName,
      state: file.state,
      currentVersionId: file.currentVersionId,
      createdAt: file.createdAt,
      updatedAt: file.updatedAt,
    };
  }

  function driveItem(entry: Entry) {
    return entry.kind === 'folder'
      ? { type: 'FOLDER', folder: folderDto(entry.record), file: null }
      : { type: 'FILE', folder: null, file: fileDto(entry.record) };
  }

  function ownedFolder(user: StoredUser, folderId: string): StoredFolder | undefined {
    const folder = folders.get(folderId);
    return folder && folder.ownerId === user.id && !folder.deleted ? folder : undefined;
  }

  function ownedFile(user: StoredUser, fileId: string): StoredFile | undefined {
    const file = files.get(fileId);
    return file && file.ownerId === user.id && !file.deleted ? file : undefined;
  }

  function ownedUpload(user: StoredUser, uploadId: string): StoredUpload | undefined {
    const upload = uploads.get(uploadId);
    return upload && upload.ownerId === user.id ? upload : undefined;
  }

  function liveFile(fileId: string): StoredFile | undefined {
    const file = files.get(fileId);
    return file && !file.deleted ? file : undefined;
  }

  function liveFolder(folderId: string): StoredFolder | undefined {
    const folder = folders.get(folderId);
    return folder && !folder.deleted ? folder : undefined;
  }

  function userById(userId: string): StoredUser | undefined {
    return [...users.values()].find((user) => user.id === userId);
  }

  /** A folder and every folder above it. */
  function folderChain(folderId: string | null): string[] {
    const chain: string[] = [];
    for (let current = folderId; current !== null; ) {
      const folder = folders.get(current);
      if (!folder) {
        break;
      }
      chain.push(folder.id);
      current = folder.parentId;
    }
    return chain;
  }

  function isActive(share: StoredShare): boolean {
    return share.revokedAt === null && (share.expiresAt === null || Date.parse(share.expiresAt) > Date.now());
  }

  /** The strongest permission a user's active shares give on the items `covers` selects. */
  function bestPermission(email: string, covers: (share: StoredShare) => boolean): SharePermission | null {
    let best: SharePermission | null = null;
    for (const share of shares.values()) {
      if (share.recipientEmail !== email || !isActive(share) || !covers(share)) {
        continue;
      }
      if (share.permission === 'DOWNLOAD') {
        return 'DOWNLOAD';
      }
      best = 'VIEW';
    }
    return best;
  }

  /** The strongest permission a user holds on a file: a share on it or on any folder above it. */
  function permissionOnFile(email: string, fileId: string): SharePermission | null {
    const file = liveFile(fileId);
    if (!file) {
      return null;
    }
    const chain = folderChain(file.folderId);
    return bestPermission(email, (share) =>
      share.resourceType === 'FILE' ? share.resourceId === fileId : chain.includes(share.resourceId),
    );
  }

  /** The strongest permission a user holds on a folder: a share on it or on any folder above it. */
  function permissionOnFolder(email: string, folderId: string): SharePermission | null {
    if (!liveFolder(folderId)) {
      return null;
    }
    const chain = folderChain(folderId);
    return bestPermission(email, (share) => share.resourceType === 'FOLDER' && chain.includes(share.resourceId));
  }

  /** True when a live file is inside the live subtree of a folder. */
  function fileIsInFolder(folderId: string, fileId: string): boolean {
    const file = liveFile(fileId);
    return file !== undefined && liveFolder(folderId) !== undefined && folderChain(file.folderId).includes(folderId);
  }

  function hasSiblingFolder(user: StoredUser, parentId: string | null, name: string, excludeId: string): boolean {
    const normalized = name.toLowerCase();
    return [...folders.values()].some(
      (folder) =>
        folder.ownerId === user.id &&
        !folder.deleted &&
        folder.parentId === parentId &&
        folder.id !== excludeId &&
        folder.name.toLowerCase() === normalized,
    );
  }

  /**
   * Lists a folder for a caller. A folder that was shared with the caller is listed for its owner
   * and checked on every request; a folder the caller may not see is reported exactly like one
   * that does not exist.
   */
  function listChildren(user: StoredUser, folderId: string | null, query: URLSearchParams, path: string): Response {
    if (folderId === null) {
      return childrenOf(user.id, null, query, path);
    }
    const folder = liveFolder(folderId);
    if (!folder || (folder.ownerId !== user.id && permissionOnFolder(user.email, folderId) === null)) {
      return problem(404, 'not_found', 'Folder not found.', path);
    }
    return childrenOf(folder.ownerId, folderId, query, path);
  }

  /** Lists a folder's children for its owner, who has already been authorised. */
  function childrenOf(ownerId: string, folderId: string | null, query: URLSearchParams, path: string): Response {
    let folder: StoredFolder | null = null;
    if (folderId !== null) {
      const found = liveFolder(folderId);
      if (!found) {
        return problem(404, 'not_found', 'Folder not found.', path);
      }
      folder = found;
    }
    const sort = query.get('sort') ?? 'name';
    const order = query.get('order') ?? 'asc';
    if (sort !== 'name' && sort !== 'createdAt') {
      return problem(400, 'invalid_parameter', "sort must be 'name' or 'createdAt'.", path);
    }
    if (order !== 'asc' && order !== 'desc') {
      return problem(400, 'invalid_parameter', "order must be 'asc' or 'desc'.", path);
    }
    let limit = 50;
    const rawLimit = query.get('limit');
    if (rawLimit !== null) {
      const parsed = Number(rawLimit);
      if (!Number.isInteger(parsed) || parsed < 1) {
        return problem(400, 'invalid_parameter', 'limit must be a positive integer.', path);
      }
      limit = Math.min(parsed, 200);
    }
    const children: Entry[] = [
      ...[...folders.values()]
        .filter((candidate) => candidate.ownerId === ownerId && !candidate.deleted && candidate.parentId === folderId)
        .map((row) => ({ kind: 'folder' as const, record: row })),
      ...[...files.values()]
        .filter((candidate) => candidate.ownerId === ownerId && !candidate.deleted && candidate.folderId === folderId)
        .map((row) => ({ kind: 'file' as const, record: row })),
    ];
    const ordered = orderEntries(children, sort, order);
    let start = 0;
    const cursor = query.get('cursor');
    if (cursor !== null) {
      const position = positionAfterCursor(ordered, cursor, sort, order);
      if (position === null) {
        return problem(400, 'invalid_cursor', 'The cursor is not valid for this listing.', path);
      }
      start = position;
    }
    const page = ordered.slice(start, start + limit);
    const last = page.at(-1);
    const nextCursor =
      last && start + limit < ordered.length
        ? btoa(JSON.stringify({ s: sort, o: order, i: idOf(last) }))
        : null;
    return json({ folder: folderDto(folder), items: page.map(driveItem), nextCursor });
  }

  function createFolder(user: StoredUser, body: Record<string, unknown>, path: string): Response {
    const read = readName(body, 'name', 'Name', path);
    if ('problem' in read) {
      return read.problem;
    }
    const parentId = typeof body.parentId === 'string' ? body.parentId : null;
    if (parentId !== null && !ownedFolder(user, parentId)) {
      return problem(404, 'not_found', 'Folder not found.', path);
    }
    if (hasSiblingFolder(user, parentId, read.name, '')) {
      return problem(409, 'folder.name.duplicate', 'A folder with this name already exists in the destination folder.', path);
    }
    const createdAt = now();
    const folder: StoredFolder = {
      id: nextId(1),
      ownerId: user.id,
      parentId,
      name: read.name,
      createdAt,
      updatedAt: createdAt,
      deleted: false,
    };
    folders.set(folder.id, folder);
    record(user.id, 'FOLDER_CREATED', 'FOLDER', folder.id, { name: folder.name, parentId });
    return json(folderDto(folder), 201);
  }

  function patchFolder(user: StoredUser, folderId: string, body: Record<string, unknown>, path: string): Response {
    const folder = ownedFolder(user, folderId);
    if (!folder) {
      return problem(404, 'not_found', 'Folder not found.', path);
    }
    const hasName = 'name' in body;
    const hasParent = 'parentId' in body;
    if (!hasName && !hasParent) {
      return validation(path, [{ field: 'body', message: "At least one of 'name' or 'parentId' must be provided." }]);
    }
    let name = folder.name;
    if (hasName) {
      const read = readName(body, 'name', 'Name', path);
      if ('problem' in read) {
        return read.problem;
      }
      name = read.name;
    }
    let parentId = folder.parentId;
    if (hasParent) {
      if (body.parentId !== null && typeof body.parentId !== 'string') {
        return validation(path, [{ field: 'parentId', message: 'must be a UUID or null.' }]);
      }
      parentId = body.parentId;
      if (parentId !== null && !ownedFolder(user, parentId)) {
        return problem(404, 'not_found', 'Folder not found.', path);
      }
      // A folder cannot end up inside itself: walk from the new parent up to the root.
      for (let ancestor = parentId; ancestor !== null; ) {
        if (ancestor === folder.id) {
          return problem(
            409,
            'folder.invalid_move',
            'A folder cannot be moved into itself or one of its descendants.',
            path,
          );
        }
        ancestor = ownedFolder(user, ancestor)?.parentId ?? null;
      }
    }
    if (hasSiblingFolder(user, parentId, name, folder.id)) {
      return problem(409, 'folder.name.duplicate', 'A folder with this name already exists in the destination folder.', path);
    }
    if (name !== folder.name) {
      record(user.id, 'FOLDER_RENAMED', 'FOLDER', folder.id, { oldName: folder.name, newName: name });
    }
    if (parentId !== folder.parentId) {
      record(user.id, 'FOLDER_MOVED', 'FOLDER', folder.id, { oldParentId: folder.parentId, newParentId: parentId });
    }
    folder.name = name;
    folder.parentId = parentId;
    folder.updatedAt = now();
    return json(folderDto(folder));
  }

  function deleteFolder(user: StoredUser, folderId: string, path: string): Response {
    if (!ownedFolder(user, folderId)) {
      return problem(404, 'not_found', 'Folder not found.', path);
    }
    const removed = new Set<string>([folderId]);
    // The subtree goes with the folder; repeat until nothing new is found.
    for (let changed = true; changed; ) {
      changed = false;
      for (const folder of folders.values()) {
        if (
          folder.ownerId === user.id &&
          !folder.deleted &&
          folder.parentId !== null &&
          removed.has(folder.parentId) &&
          !removed.has(folder.id)
        ) {
          removed.add(folder.id);
          changed = true;
        }
      }
    }
    for (const id of removed) {
      const folder = folders.get(id);
      if (folder) {
        folder.deleted = true;
      }
    }
    let fileCount = 0;
    for (const file of files.values()) {
      if (file.ownerId === user.id && file.folderId !== null && removed.has(file.folderId)) {
        file.deleted = true;
        fileCount += 1;
      }
    }
    record(user.id, 'FOLDER_DELETED', 'FOLDER', folderId, {
      name: folders.get(folderId)?.name ?? '',
      folders: removed.size,
      files: fileCount,
    });
    return noContent();
  }

  function patchFile(user: StoredUser, fileId: string, body: Record<string, unknown>, path: string): Response {
    const file = ownedFile(user, fileId);
    if (!file) {
      return problem(404, 'not_found', 'File not found.', path);
    }
    const hasName = 'displayName' in body;
    const hasFolder = 'folderId' in body;
    if (!hasName && !hasFolder) {
      return validation(path, [
        { field: 'body', message: "At least one of 'displayName' or 'folderId' must be provided." },
      ]);
    }
    if (hasName) {
      const read = readName(body, 'displayName', 'Display name', path);
      if ('problem' in read) {
        return read.problem;
      }
      if (read.name !== file.displayName) {
        record(user.id, 'FILE_RENAMED', 'FILE', file.id, { oldName: file.displayName, newName: read.name });
      }
      file.displayName = read.name;
    }
    if (hasFolder) {
      if (body.folderId !== null && typeof body.folderId !== 'string') {
        return validation(path, [{ field: 'folderId', message: 'must be a UUID or null.' }]);
      }
      if (body.folderId !== null && !ownedFolder(user, body.folderId)) {
        return problem(404, 'not_found', 'Folder not found.', path);
      }
      if (body.folderId !== file.folderId) {
        record(user.id, 'FILE_MOVED', 'FILE', file.id, { oldFolderId: file.folderId, newFolderId: body.folderId });
      }
      file.folderId = body.folderId;
    }
    file.updatedAt = now();
    return json(fileDto(file));
  }

  function deleteFile(user: StoredUser, fileId: string, path: string): Response {
    const file = ownedFile(user, fileId);
    if (!file) {
      return problem(404, 'not_found', 'File not found.', path);
    }
    record(user.id, 'FILE_DELETED', 'FILE', file.id, { name: file.displayName, folderId: file.folderId });
    file.deleted = true;
    return noContent();
  }

  /**
   * Issues a download URL. The owner may always download. Anybody else needs an active share with
   * download permission on the file or on a folder above it: a share that only allows viewing is
   * refused, and no share at all is reported exactly like a file that does not exist.
   */
  function download(user: StoredUser, fileId: string, path: string): Response {
    const file = liveFile(fileId);
    if (!file) {
      return problem(404, 'not_found', 'File not found.', path);
    }
    if (file.ownerId !== user.id) {
      const permission = permissionOnFile(user.email, fileId);
      if (permission === null) {
        return problem(404, 'not_found', 'File not found.', path);
      }
      if (permission !== 'DOWNLOAD') {
        return problem(403, 'share.download_not_allowed', 'Your share on this file does not allow downloads.', path);
      }
    }
    return issueDownload(file, path);
  }

  /** Issues the URL for a file the caller has already been authorised for. */
  function issueDownload(file: StoredFile, path: string): Response {
    if (!file.content) {
      return problem(409, 'file.no_content', 'The file has no uploaded content.', path);
    }
    // Stands in for a presigned URL: valid for one object, for a short time, and useless without it.
    const token = `object-${objectTokens.size + 1}`;
    objectTokens.set(token, file.id);
    return json({
      fileId: file.id,
      versionId: file.currentVersionId,
      fileName: file.displayName,
      size: file.content.length,
      contentType: file.contentType,
      url: `${BASE_URL}/api/v1/_objects/${file.id}?token=${token}`,
      expiresAt: '2026-01-01T00:05:00Z',
    });
  }

  function object(fileId: string, token: string | null, path: string): Response {
    const file = files.get(fileId);
    if (!file?.content || token === null || objectTokens.get(token) !== fileId) {
      return problem(404, 'not_found', 'The requested resource does not exist.', path);
    }
    // The bytes themselves: a `Blob` of the page's realm is not a body this environment's `Response` takes.
    return new Response(new Uint8Array(file.content), {
      status: 200,
      headers: {
        'Content-Type': file.contentType ?? 'application/octet-stream',
        'Content-Disposition': `attachment; filename="${file.displayName.replaceAll('"', '')}"`,
      },
    });
  }

  // ---- Uploads --------------------------------------------------------------------------------

  function uploadDto(upload: StoredUpload) {
    const parts = [...upload.parts.entries()]
      .toSorted(([a], [b]) => a - b)
      .map(([partNumber, content]) => ({
        partNumber,
        size: content.length,
        checksum: null,
        eTag: `"${upload.id}-${partNumber}"`,
      }));
    return {
      id: upload.id,
      folderId: upload.folderId,
      targetFileId: upload.targetFileId,
      fileName: upload.fileName,
      state: upload.state,
      size: upload.size,
      chunkSize: upload.chunkSize,
      partCount: upload.partCount,
      checksumSha256: null,
      contentType: upload.contentType,
      createdAt: upload.createdAt,
      expiresAt: upload.expiresAt,
      fileId: upload.fileId,
      parts,
      lastActivityAt: null,
      progressBytes: parts.reduce((total, part) => total + part.size, 0),
    };
  }

  function createUpload(user: StoredUser, body: Record<string, unknown>, path: string): Response {
    const size = body.size;
    if (typeof size !== 'number' || !Number.isInteger(size) || size <= 0) {
      return validation(path, [{ field: 'size', message: 'Size must be a positive number of bytes.' }]);
    }
    const folderId = typeof body.folderId === 'string' ? body.folderId : null;
    const targetFileId = typeof body.fileId === 'string' ? body.fileId : null;
    if (folderId !== null && targetFileId !== null) {
      return validation(path, [{ field: 'folderId', message: 'A new version of a file must not name a folder.' }]);
    }
    let fileName: string;
    if (targetFileId !== null) {
      const target = ownedFile(user, targetFileId);
      if (!target) {
        return problem(404, 'not_found', 'File not found.', path);
      }
      fileName = target.displayName;
    } else {
      const read = readName(body, 'fileName', 'File name', path);
      if ('problem' in read) {
        return read.problem;
      }
      fileName = read.name;
    }
    if (size > maxFileSize) {
      return problem(
        413,
        'upload.file_too_large',
        `The file exceeds the maximum upload size of ${maxFileSize} bytes.`,
        path,
      );
    }
    if (folderId !== null && !ownedFolder(user, folderId)) {
      return problem(404, 'not_found', 'Folder not found.', path);
    }
    const active = [...uploads.values()].filter(
      (upload) => upload.ownerId === user.id && upload.state === 'ACTIVE',
    ).length;
    if (active >= maxActiveUploads) {
      return problem(409, 'upload.too_many_active', 'Too many uploads are already in progress. Finish or abort one first.', path);
    }
    const quota = quotaOf(user);
    if (quota.usedBytes + quota.reservedBytes + size > quotaBytes) {
      return problem(409, 'quota.exceeded', 'The upload does not fit in the remaining storage quota.', path);
    }
    const createdAt = now();
    const upload: StoredUpload = {
      id: nextId(3),
      ownerId: user.id,
      fileName,
      folderId,
      targetFileId,
      size,
      chunkSize,
      partCount: Math.ceil(size / chunkSize),
      contentType: typeof body.contentType === 'string' ? body.contentType : 'application/octet-stream',
      state: 'ACTIVE',
      parts: new Map(),
      fileId: null,
      createdAt,
      expiresAt: '2026-01-02T00:00:00Z',
    };
    uploads.set(upload.id, upload);
    record(user.id, 'UPLOAD_STARTED', 'UPLOAD', upload.id, {
      name: upload.fileName,
      folderId: upload.folderId,
      targetFileId: upload.targetFileId,
      size: upload.size,
      partCount: upload.partCount,
    });
    return json(uploadDto(upload), 201);
  }

  /** The answer for a session that can no longer take parts. */
  function notActive(upload: StoredUpload, path: string): Response {
    return problem(409, 'upload.not_active', `The upload session is ${upload.state.toLowerCase()}.`, path);
  }

  function expectedPartSize(upload: StoredUpload, partNumber: number): number {
    return partNumber < upload.partCount ? upload.chunkSize : upload.size - upload.chunkSize * (upload.partCount - 1);
  }

  async function putPart(
    user: StoredUser,
    uploadId: string,
    partNumber: number,
    input: Request,
    path: string,
    cancelled: () => boolean,
  ): Promise<Response> {
    const upload = ownedUpload(user, uploadId);
    if (!upload) {
      return problem(404, 'not_found', 'Upload session not found.', path);
    }
    if (upload.state !== 'ACTIVE') {
      return notActive(upload, path);
    }
    if (partNumber < 1 || partNumber > upload.partCount) {
      return validation(path, [
        { field: 'partNumber', message: `Part number must be between 1 and ${upload.partCount}.` },
      ]);
    }
    const expected = expectedPartSize(upload, partNumber);
    const content = new Uint8Array(await input.arrayBuffer());
    if (content.length !== expected) {
      return problem(400, 'upload.invalid_part_size', `Part ${partNumber} must be exactly ${expected} bytes.`, path);
    }
    if (partGate && partNumber > partGate.after) {
      await partGate.promise;
    }
    // A client that gave up is not known to the server, which only sees a request that stopped.
    if (cancelled()) {
      return new Response(null, { status: 499 });
    }
    if (partFailures > 0) {
      partFailures -= 1;
      return problem(500, 'server_error', 'The upload could not be stored.', path);
    }
    if (upload.state !== 'ACTIVE') {
      return notActive(upload, path);
    }
    upload.parts.set(partNumber, content);
    return json({ partNumber, size: expected, checksum: null, eTag: `"${upload.id}-${partNumber}"` });
  }

  async function completeUpload(
    user: StoredUser,
    uploadId: string,
    path: string,
    cancelled: () => boolean,
  ): Promise<Response> {
    const upload = ownedUpload(user, uploadId);
    if (!upload) {
      return problem(404, 'not_found', 'Upload session not found.', path);
    }
    if (upload.state === 'COMPLETED') {
      const stored = upload.fileId ? files.get(upload.fileId) : undefined;
      return stored ? json(fileDto(stored)) : problem(404, 'not_found', 'File not found.', path);
    }
    if (upload.state === 'EXPIRED') {
      return problem(410, 'upload.expired', 'The upload session has expired.', path);
    }
    if (upload.state !== 'ACTIVE' && upload.state !== 'FINALIZING') {
      return problem(409, 'upload.not_active', `The upload session is ${upload.state.toLowerCase()}.`, path);
    }
    const missing: number[] = [];
    for (let partNumber = 1; partNumber <= upload.partCount; partNumber += 1) {
      if (!upload.parts.has(partNumber)) {
        missing.push(partNumber);
      }
    }
    if (missing.length > 0) {
      return problem(409, 'upload.incomplete', `Parts are missing: ${missing.join(', ')}.`, path);
    }
    upload.state = 'FINALIZING';
    await completionGate?.promise;
    if (cancelled()) {
      return new Response(null, { status: 499 });
    }
    if (stateOf(upload) === 'COMPLETED') {
      // Another call finished the job while this one waited.
      const finished = upload.fileId ? files.get(upload.fileId) : undefined;
      return finished ? json(fileDto(finished)) : problem(404, 'not_found', 'File not found.', path);
    }
    const content = new Uint8Array(upload.size);
    let offset = 0;
    for (let partNumber = 1; partNumber <= upload.partCount; partNumber += 1) {
      const part = upload.parts.get(partNumber);
      if (part) {
        content.set(part, offset);
        offset += part.length;
      }
    }
    const updatedAt = now();
    const versionId = nextId(4);
    const sha256 = await sha256Hex(content);
    const target = upload.targetFileId ? ownedFile(user, upload.targetFileId) : undefined;
    if (upload.targetFileId !== null && !target) {
      // The file this version belongs to is gone: nothing is stored and the session has failed.
      upload.state = 'FAILED';
      record(user.id, 'UPLOAD_FAILED', 'UPLOAD', upload.id, { reason: 'target_file_missing' });
      return problem(409, 'upload.target_file_missing', 'The file this version belongs to no longer exists.', path);
    }
    if (target) {
      const versionNumber = nextVersionNumber(target.id);
      versions.set(versionId, {
        id: versionId,
        fileId: target.id,
        versionNumber,
        content,
        sha256,
        contentType: upload.contentType,
        createdAt: updatedAt,
      });
      target.content = content;
      target.contentType = upload.contentType;
      target.currentVersionId = versionId;
      target.updatedAt = updatedAt;
      upload.fileId = target.id;
      record(user.id, 'FILE_VERSION_UPLOADED', 'FILE', target.id, {
        name: target.displayName,
        size: upload.size,
        versionId,
        versionNumber,
        uploadSessionId: upload.id,
      });
    } else {
      const file: StoredFile = {
        id: nextId(2),
        ownerId: user.id,
        folderId: upload.folderId,
        displayName: upload.fileName,
        state: 'ACTIVE',
        currentVersionId: versionId,
        createdAt: updatedAt,
        updatedAt,
        deleted: false,
        contentType: upload.contentType,
        content,
      };
      files.set(file.id, file);
      versions.set(versionId, {
        id: versionId,
        fileId: file.id,
        versionNumber: 1,
        content,
        sha256,
        contentType: upload.contentType,
        createdAt: updatedAt,
      });
      upload.fileId = file.id;
      record(user.id, 'FILE_UPLOADED', 'FILE', file.id, {
        name: upload.fileName,
        folderId: upload.folderId,
        size: upload.size,
        versionId,
        uploadSessionId: upload.id,
      });
    }
    upload.state = 'COMPLETED';
    const stored = upload.fileId ? files.get(upload.fileId) : undefined;
    return stored ? json(fileDto(stored)) : problem(404, 'not_found', 'File not found.', path);
  }

  function abortUpload(user: StoredUser, uploadId: string, path: string): Response {
    const upload = ownedUpload(user, uploadId);
    if (!upload) {
      return problem(404, 'not_found', 'Upload session not found.', path);
    }
    if (upload.state === 'COMPLETED') {
      return problem(409, 'upload.already_completed', 'The upload has already completed.', path);
    }
    if (upload.state === 'FINALIZING') {
      return problem(409, 'upload.finalizing', 'The upload is being finalized and can no longer be aborted.', path);
    }
    upload.state = 'ABORTED';
    record(user.id, 'UPLOAD_ABORTED', 'UPLOAD', upload.id, { reason: 'client' });
    return noContent();
  }

  // ---- Sharing --------------------------------------------------------------------------------

  function resourceName(type: ShareResourceType, id: string): string | null {
    return type === 'FILE' ? (liveFile(id)?.displayName ?? null) : (liveFolder(id)?.name ?? null);
  }

  function shareDto(share: StoredShare, name: string) {
    return {
      id: share.id,
      resourceType: share.resourceType,
      resourceId: share.resourceId,
      resourceName: name,
      kind: share.token === null ? 'USER' : 'LINK',
      recipientEmail: share.recipientEmail,
      permission: share.permission,
      createdAt: share.createdAt,
      expiresAt: share.expiresAt,
      revokedAt: share.revokedAt,
    };
  }

  function insertShare(creatorId: string, input: SeedShare): StoredShare {
    const id = nextId(5);
    const recipient = input.recipientEmail ?? null;
    const share: StoredShare = {
      id,
      resourceType: input.resourceType,
      resourceId: input.resourceId,
      creatorId,
      recipientEmail: recipient === null ? null : recipient.trim().toLowerCase(),
      token: recipient === null ? `link-${String(sequence).padStart(38, '0')}` : null,
      permission: input.permission,
      createdAt: now(),
      expiresAt: input.expiresAt ?? null,
      revokedAt: null,
      ordinal: sequence,
    };
    shares.set(share.id, share);
    return share;
  }

  /** Only the owner of an item can share it. A link's token is returned once and never again. */
  function createShare(user: StoredUser, body: Record<string, unknown>, path: string): Response {
    const resourceType = body.resourceType;
    const resourceId = typeof body.resourceId === 'string' ? body.resourceId : '';
    if (resourceType !== 'FILE' && resourceType !== 'FOLDER') {
      return validation(path, [{ field: 'resourceType', message: "must be 'FILE' or 'FOLDER'." }]);
    }
    const permission = body.permission;
    if (permission !== 'VIEW' && permission !== 'DOWNLOAD') {
      return validation(path, [{ field: 'permission', message: "must be 'VIEW' or 'DOWNLOAD'." }]);
    }
    const owned = resourceType === 'FILE' ? ownedFile(user, resourceId) : ownedFolder(user, resourceId);
    if (!owned) {
      return problem(404, 'not_found', resourceType === 'FILE' ? 'File not found.' : 'Folder not found.', path);
    }
    const name = resourceName(resourceType, resourceId) ?? '';

    const link = body.recipientEmail === undefined || body.recipientEmail === null;
    let expiresAt: string | null = null;
    if (body.expiresAt !== undefined && body.expiresAt !== null) {
      const requested = typeof body.expiresAt === 'string' ? Date.parse(body.expiresAt) : Number.NaN;
      const nowMs = Date.now();
      if (Number.isNaN(requested)) {
        return validation(path, [{ field: 'expiresAt', message: 'must be a valid date-time.' }]);
      }
      if (requested <= nowMs) {
        return validation(path, [{ field: 'expiresAt', message: 'Expiration must be in the future.' }]);
      }
      if (requested > nowMs + MAX_TTL_MS) {
        return validation(path, [
          { field: 'expiresAt', message: `Expiration must be at most ${MAX_TTL_DAYS} days from now.` },
        ]);
      }
      expiresAt = new Date(requested).toISOString();
    } else if (link) {
      // A link always ends. A share with a person lasts until it is revoked.
      expiresAt = new Date(Date.now() + DEFAULT_LINK_TTL_MS).toISOString();
    }

    let recipientEmail: string | null = null;
    if (!link) {
      const raw = typeof body.recipientEmail === 'string' ? body.recipientEmail.trim().toLowerCase() : '';
      if (!EMAIL.test(raw) || raw.length > 254) {
        return validation(path, [{ field: 'recipientEmail', message: 'Recipient must be a valid email address.' }]);
      }
      if (raw === user.email) {
        return validation(path, [{ field: 'recipientEmail', message: 'An item cannot be shared with yourself.' }]);
      }
      const existing = [...shares.values()].find(
        (share) =>
          share.resourceType === resourceType &&
          share.resourceId === resourceId &&
          share.recipientEmail === raw &&
          share.revokedAt === null,
      );
      if (existing) {
        if (isActive(existing)) {
          return problem(409, 'share.already_exists', 'This item is already shared with that user.', path);
        }
        // Expired but never revoked: the row is retired so that the new share can take its place.
        existing.revokedAt = now();
      }
      recipientEmail = raw;
    }

    const share = insertShare(user.id, { resourceType, resourceId, recipientEmail, permission, expiresAt });
    record(user.id, 'SHARE_CREATED', 'SHARE', share.id, {
      resourceType,
      resourceId,
      kind: link ? 'LINK' : 'USER',
      recipientEmail,
      permission,
      expiresAt,
    });
    return json({ share: shareDto(share, name), token: share.token }, 201);
  }

  /** Every share the caller created for one item, newest first. Only the item's owner may ask. */
  function listOwnShares(user: StoredUser, query: URLSearchParams, path: string): Response {
    const resourceType = query.get('resourceType');
    const resourceId = query.get('resourceId') ?? '';
    if (resourceType !== 'FILE' && resourceType !== 'FOLDER') {
      return validation(path, [{ field: 'resourceType', message: "must be 'FILE' or 'FOLDER'." }]);
    }
    const owned = resourceType === 'FILE' ? ownedFile(user, resourceId) : ownedFolder(user, resourceId);
    if (!owned) {
      return problem(404, 'not_found', resourceType === 'FILE' ? 'File not found.' : 'Folder not found.', path);
    }
    const name = resourceName(resourceType, resourceId) ?? '';
    const own = [...shares.values()]
      .filter(
        (share) =>
          share.creatorId === user.id && share.resourceType === resourceType && share.resourceId === resourceId,
      )
      .toSorted(newestFirst);
    return json(own.map((share) => shareDto(share, name)));
  }

  /** Revokes a share the caller created. Revoking twice is not an error and is recorded once. */
  function revokeShare(user: StoredUser, shareId: string, path: string): Response {
    const share = shares.get(shareId);
    if (!share || share.creatorId !== user.id) {
      return problem(404, 'not_found', 'Share not found.', path);
    }
    if (share.revokedAt === null) {
      share.revokedAt = now();
      record(user.id, 'SHARE_REVOKED', 'SHARE', share.id, {
        resourceType: share.resourceType,
        resourceId: share.resourceId,
      });
    }
    return noContent();
  }

  /** The share a link token stands for, when the token is well formed, known and still active. */
  function activeLink(token: string): StoredShare | null {
    if (!LINK_TOKEN.test(token)) {
      return null;
    }
    for (const share of shares.values()) {
      if (share.token === token) {
        return isActive(share) ? share : null;
      }
    }
    return null;
  }

  function resolveLink(token: string, path: string): Response {
    const share = activeLink(token);
    const owner = share ? userById(share.creatorId) : undefined;
    if (!share || !owner) {
      return linkNotFound(path);
    }
    if (share.resourceType === 'FILE') {
      const file = liveFile(share.resourceId);
      if (!file) {
        return linkNotFound(path);
      }
      const version = file.currentVersionId === null ? undefined : versions.get(file.currentVersionId);
      return json({
        shareId: share.id,
        resourceType: 'FILE',
        resourceId: file.id,
        name: file.displayName,
        permission: share.permission,
        expiresAt: share.expiresAt,
        ownerDisplayName: owner.displayName,
        size: version?.content.length ?? null,
        contentType: version?.contentType ?? null,
      });
    }
    const folder = liveFolder(share.resourceId);
    if (!folder) {
      return linkNotFound(path);
    }
    return json({
      shareId: share.id,
      resourceType: 'FOLDER',
      resourceId: folder.id,
      name: folder.name,
      permission: share.permission,
      expiresAt: share.expiresAt,
      ownerDisplayName: owner.displayName,
      size: null,
      contentType: null,
    });
  }

  /** Lists a folder reached through a link. Only a folder link has children. */
  function linkChildren(token: string, query: URLSearchParams, path: string): Response {
    const share = activeLink(token);
    const folder = share?.resourceType === 'FOLDER' ? liveFolder(share.resourceId) : undefined;
    if (!share || !folder) {
      return linkNotFound(path);
    }
    return childrenOf(folder.ownerId, folder.id, query, path);
  }

  /** Issues a download URL for a file reached through a link: the linked file, or one inside the linked folder. */
  function linkDownload(token: string, fileId: string | null, path: string): Response {
    const share = activeLink(token);
    if (!share) {
      return linkNotFound(path);
    }
    let file: StoredFile | undefined;
    if (share.resourceType === 'FILE') {
      if (fileId !== null && fileId !== share.resourceId) {
        return linkNotFound(path);
      }
      file = liveFile(share.resourceId);
    } else {
      if (fileId === null || !fileIsInFolder(share.resourceId, fileId)) {
        return linkNotFound(path);
      }
      file = liveFile(fileId);
    }
    if (!file) {
      return linkNotFound(path);
    }
    if (share.permission !== 'DOWNLOAD') {
      return problem(403, 'share.download_not_allowed', 'This link does not allow downloads.', path);
    }
    return issueDownload(file, path);
  }

  // ---- Versions -------------------------------------------------------------------------------

  function versionsOf(fileId: string): StoredVersion[] {
    return [...versions.values()].filter((version) => version.fileId === fileId);
  }

  function nextVersionNumber(fileId: string): number {
    return versionsOf(fileId).reduce((highest, version) => Math.max(highest, version.versionNumber), 0) + 1;
  }

  function versionDto(version: StoredVersion, current: boolean) {
    return {
      id: version.id,
      versionNumber: version.versionNumber,
      sizeBytes: version.content.length,
      sha256: version.sha256,
      contentType: version.contentType,
      createdAt: version.createdAt,
      current,
    };
  }

  /**
   * The versions of one file, newest first. The owner may always read them; anybody else needs an
   * active share on the file or on a folder above it.
   */
  function listVersions(user: StoredUser, fileId: string, query: URLSearchParams, path: string): Response {
    const limit = readLimit(query, path);
    if ('problem' in limit) {
      return limit.problem;
    }
    const file = liveFile(fileId);
    if (file?.ownerId !== user.id && permissionOnFile(user.email, fileId) === null) {
      return problem(404, 'not_found', 'File not found.', path);
    }
    const ordered = versionsOf(fileId).toSorted((a, b) => b.versionNumber - a.versionNumber);
    const page = pageOf(ordered, query.get('cursor'), limit.limit, `versions:${fileId}`, path);
    if ('problem' in page) {
      return page.problem;
    }
    return json({
      items: page.items.map((version) => versionDto(version, file?.currentVersionId === version.id)),
      nextCursor: page.nextCursor,
    });
  }

  /** Makes an earlier version the current one. Owner-only; nothing is copied. */
  function restoreVersion(user: StoredUser, fileId: string, versionId: string, path: string): Response {
    const file = ownedFile(user, fileId);
    if (!file) {
      return problem(404, 'not_found', 'File not found.', path);
    }
    const version = versions.get(versionId);
    if (!version || version.fileId !== fileId) {
      return problem(404, 'not_found', 'Version not found.', path);
    }
    if (file.currentVersionId !== versionId) {
      const previous = file.currentVersionId;
      file.currentVersionId = versionId;
      file.content = version.content;
      file.contentType = version.contentType;
      file.updatedAt = now();
      record(user.id, 'FILE_VERSION_RESTORED', 'FILE', fileId, {
        fromVersionId: previous,
        toVersionId: versionId,
        toVersionNumber: version.versionNumber,
      });
    }
    return json(fileDto(file));
  }

  // ---- Activity -------------------------------------------------------------------------------

  /** The caller's own audit events, newest first. */
  function listActivity(user: StoredUser, query: URLSearchParams, path: string): Response {
    const limit = readLimit(query, path);
    if ('problem' in limit) {
      return limit.problem;
    }
    const own = activity.filter((event) => event.userId === user.id).toSorted(newestFirst);
    const page = pageOf(own, query.get('cursor'), limit.limit, 'activity', path);
    if ('problem' in page) {
      return page.problem;
    }
    return json({
      items: page.items.map((event) => ({
        id: event.id,
        action: event.action,
        resourceType: event.resourceType,
        resourceId: event.resourceId,
        metadata: event.metadata,
        createdAt: event.createdAt,
      })),
      nextCursor: page.nextCursor,
    });
  }

  // ---- Dispatch -------------------------------------------------------------------------------

  async function dispatch(input: Request, cancelled: () => boolean): Promise<Response> {
    if (offline) {
      throw new TypeError('Failed to fetch');
    }
    const url = new URL(input.url);
    const path = url.pathname;
    const method = input.method.toUpperCase();
    const authorization = input.headers.get('Authorization');
    requests.push({ method, path, authorization });

    if (method === 'POST' && path === '/api/v1/auth/register') {
      return register(await readJson(input), path);
    }
    if (method === 'POST' && path === '/api/v1/auth/login') {
      return login(await readJson(input), path);
    }
    if (method === 'POST' && path === '/api/v1/auth/refresh') {
      return refresh(path);
    }
    if (method === 'POST' && path === '/api/v1/auth/logout') {
      const user = refreshOwner ? users.get(refreshOwner) : undefined;
      if (user) {
        record(user.id, 'AUTH_LOGOUT', 'USER', user.id, { familyId: sessionId });
      }
      refreshOwner = null;
      sessionId = null;
      return noContent();
    }

    const objectMatch = OBJECT.exec(path);
    if (method === 'GET' && objectMatch?.[1]) {
      return object(decodeURIComponent(objectMatch[1]), url.searchParams.get('token'), path);
    }

    // The endpoints of a link share need no account: the token in the path is the only thing that
    // opens them. `received` is an authenticated endpoint and is matched before the token routes.
    if (method === 'GET' && path.startsWith('/api/v1/shares/') && path !== '/api/v1/shares/received') {
      const fileDownload = LINK_FILE_DOWNLOAD.exec(path);
      if (fileDownload?.[1] && fileDownload[2]) {
        return linkDownload(decodeURIComponent(fileDownload[1]), decodeURIComponent(fileDownload[2]), path);
      }
      const children = LINK_CHILDREN.exec(path);
      if (children?.[1]) {
        return linkChildren(decodeURIComponent(children[1]), url.searchParams, path);
      }
      const linkedFile = LINK_DOWNLOAD.exec(path);
      if (linkedFile?.[1]) {
        return linkDownload(decodeURIComponent(linkedFile[1]), null, path);
      }
      const resolve = SHARE_ITEM.exec(path);
      if (resolve?.[1]) {
        return resolveLink(decodeURIComponent(resolve[1]), path);
      }
    }

    const user = userOf(authorization);
    if (!user) {
      return problem(401, 'unauthorized', 'Authentication is required to access this resource.', path);
    }
    if (method === 'GET' && path === '/api/v1/me') {
      return profile(user);
    }

    if (method === 'POST' && path === '/api/v1/shares') {
      return createShare(user, await readJson(input), path);
    }
    if (method === 'GET' && path === '/api/v1/shares') {
      return listOwnShares(user, url.searchParams, path);
    }
    const shareMatch = SHARE_ITEM.exec(path);
    if (method === 'DELETE' && shareMatch?.[1]) {
      return revokeShare(user, decodeURIComponent(shareMatch[1]), path);
    }
    if (method === 'GET' && path === '/api/v1/activity') {
      return listActivity(user, url.searchParams, path);
    }
    const versionsMatch = FILE_VERSIONS.exec(path);
    if (method === 'GET' && versionsMatch?.[1]) {
      return listVersions(user, decodeURIComponent(versionsMatch[1]), url.searchParams, path);
    }
    const restoreMatch = VERSION_RESTORE.exec(path);
    if (method === 'POST' && restoreMatch?.[1] && restoreMatch[2]) {
      return restoreVersion(user, decodeURIComponent(restoreMatch[1]), decodeURIComponent(restoreMatch[2]), path);
    }

    const childrenMatch = FOLDER_CHILDREN.exec(path);
    if (method === 'GET' && childrenMatch?.[1]) {
      const folderId = decodeURIComponent(childrenMatch[1]);
      return listChildren(user, folderId === 'root' ? null : folderId, url.searchParams, path);
    }
    const folderMatch = FOLDER_ITEM.exec(path);
    if (folderMatch?.[1]) {
      const folderId = decodeURIComponent(folderMatch[1]);
      if (method === 'PATCH') {
        return patchFolder(user, folderId, await readJson(input), path);
      }
      if (method === 'DELETE') {
        return deleteFolder(user, folderId, path);
      }
    }
    if (method === 'POST' && path === '/api/v1/folders') {
      return createFolder(user, await readJson(input), path);
    }
    const downloadMatch = FILE_DOWNLOAD.exec(path);
    if (method === 'GET' && downloadMatch?.[1]) {
      return download(user, decodeURIComponent(downloadMatch[1]), path);
    }
    const fileMatch = FILE_ITEM.exec(path);
    if (fileMatch?.[1]) {
      const fileId = decodeURIComponent(fileMatch[1]);
      if (method === 'PATCH') {
        return patchFile(user, fileId, await readJson(input), path);
      }
      if (method === 'DELETE') {
        return deleteFile(user, fileId, path);
      }
    }

    if (method === 'POST' && path === '/api/v1/uploads') {
      return createUpload(user, await readJson(input), path);
    }
    const partMatch = UPLOAD_PART.exec(path);
    if (method === 'PUT' && partMatch?.[1] && partMatch[2]) {
      return putPart(user, decodeURIComponent(partMatch[1]), Number(partMatch[2]), input, path, cancelled);
    }
    const completeMatch = UPLOAD_COMPLETE.exec(path);
    if (method === 'POST' && completeMatch?.[1]) {
      return completeUpload(user, decodeURIComponent(completeMatch[1]), path, cancelled);
    }
    const abortMatch = UPLOAD_ABORT.exec(path);
    if (method === 'POST' && abortMatch?.[1]) {
      return abortUpload(user, decodeURIComponent(abortMatch[1]), path);
    }
    const uploadMatch = UPLOAD_ITEM.exec(path);
    if (method === 'GET' && uploadMatch?.[1]) {
      const upload = ownedUpload(user, decodeURIComponent(uploadMatch[1]));
      return upload ? json(uploadDto(upload)) : problem(404, 'not_found', 'Upload session not found.', path);
    }
    return problem(404, 'not_found', 'The requested resource does not exist.', path);
  }

  function createXhr(): XhrLike {
    const listeners = new Map<string, Set<() => void>>();
    const progressListeners = new Set<(event: ProgressEvent) => void>();
    let method = 'GET';
    let url = '';
    let aborted = false;
    const requestHeaders = new Headers();
    const responseHeaders = new Headers();

    function emit(type: string) {
      for (const listener of listeners.get(type) ?? []) {
        listener();
      }
    }

    const xhr: XhrLike = {
      status: 0,
      statusText: '',
      responseText: '',
      upload: {
        addEventListener(_type, listener) {
          progressListeners.add(listener);
        },
        removeEventListener(_type, listener) {
          progressListeners.delete(listener);
        },
      },
      open(requestMethod, requestUrl) {
        method = requestMethod;
        url = requestUrl;
      },
      setRequestHeader(name, value) {
        requestHeaders.set(name, value);
      },
      getAllResponseHeaders() {
        return [...responseHeaders].map(([name, value]) => `${name}: ${value}`).join('\r\n');
      },
      addEventListener(type, listener) {
        const existing = listeners.get(type) ?? new Set();
        existing.add(listener);
        listeners.set(type, existing);
      },
      removeEventListener(type, listener) {
        listeners.get(type)?.delete(listener);
      },
      send(body) {
        const init: RequestInit = { method, headers: requestHeaders };
        if (method !== 'GET' && method !== 'HEAD') {
          init.body = body;
        }
        void (async () => {
          try {
            // A browser reports what it has sent before it has an answer; half, then all of it.
            for (const loaded of [Math.floor(body.size / 2), body.size]) {
              if (aborted) {
                return;
              }
              const event = new ProgressEvent('progress', { lengthComputable: true, loaded, total: body.size });
              for (const listener of progressListeners) {
                listener(event);
              }
            }
            const response = await dispatch(new Request(url, init), () => aborted);
            if (aborted) {
              return;
            }
            const text = await response.text();
            if (aborted) {
              return;
            }
            for (const [name, value] of response.headers) {
              responseHeaders.append(name, value);
            }
            Object.assign(xhr, { status: response.status, statusText: response.statusText, responseText: text });
            emit('load');
          } catch {
            if (!aborted) {
              emit('error');
            }
          }
        })();
      },
      abort() {
        if (!aborted) {
          aborted = true;
          emit('abort');
        }
      },
    };
    return xhr;
  }

  return {
    fetch: (input) => dispatch(input, () => false),
    createXhr,
    requests,
    async signIn(email, password) {
      const response = await dispatch(
        new Request(`${BASE_URL}/api/v1/auth/login`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ email, password }),
        }),
        () => false,
      );
      if (!response.ok) {
        throw new Error(`The fake API rejected the sign-in (${response.status}).`);
      }
    },
    expireAccessTokens() {
      tokenOwners.clear();
    },
    dropRefreshCookie() {
      refreshOwner = null;
    },
    setOffline(value) {
      offline = value;
    },
    accessTokenOf(email) {
      return newestTokens.get(email.trim().toLowerCase()) ?? '';
    },
    holdParts(after = 0) {
      const gate = openGate(after);
      partGate = gate;
      return () => {
        if (partGate === gate) {
          partGate = null;
        }
        gate.release();
      };
    },
    holdCompletions() {
      const gate = openGate(0);
      completionGate = gate;
      return () => {
        if (completionGate === gate) {
          completionGate = null;
        }
        gate.release();
      };
    },
    failParts(count) {
      partFailures = count;
    },
    expireUpload(uploadId) {
      const upload = uploads.get(uploadId);
      if (upload?.state === 'ACTIVE') {
        upload.state = 'EXPIRED';
      }
    },
    uploadState(uploadId) {
      return uploads.get(uploadId)?.state ?? null;
    },
    latestUploadId() {
      return [...uploads.keys()].at(-1) ?? null;
    },
    contentOf(fileId) {
      return files.get(fileId)?.content ?? null;
    },
    seedShare(owner, input) {
      const user = users.get(owner.trim().toLowerCase());
      if (!user) {
        throw new Error(`The fake API has no user ${owner}.`);
      }
      const share = insertShare(user.id, input);
      return { shareId: share.id, token: share.token };
    },
    seedActivity(user, event) {
      const found = users.get(user.trim().toLowerCase());
      if (!found) {
        throw new Error(`The fake API has no user ${user}.`);
      }
      const id = nextId(8);
      activity.push({
        id,
        userId: found.id,
        action: event.action,
        resourceType: event.resourceType ?? 'FILE',
        resourceId: event.resourceId ?? null,
        metadata: event.metadata ?? {},
        createdAt: event.createdAt ?? now(),
        ordinal: sequence,
      });
      return id;
    },
    currentVersionOf(fileId) {
      return files.get(fileId)?.currentVersionId ?? null;
    },
    versionIdsOf(fileId) {
      return versionsOf(fileId)
        .toSorted((a, b) => a.versionNumber - b.versionNumber)
        .map((version) => version.id);
    },
  };
}

async function readJson(input: Request): Promise<Record<string, unknown>> {
  const text = await input.text();
  if (!text) {
    return {};
  }
  const parsed: unknown = JSON.parse(text);
  return isRecord(parsed) ? parsed : {};
}
