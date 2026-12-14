# CloudVault — Architecture

Living document. Last updated 2026-12-06 (end of Phase 9).
The product contract lives in [`PROJECT_SPEC.md`](PROJECT_SPEC.md); this file describes how the
system is actually built. Decisions are recorded in [`DECISIONS.md`](DECISIONS.md).

---

## 1. System context

```text
 ┌──────────────┐   HTTPS    ┌──────────────────────────────────┐   JDBC    ┌───────────────┐
 │  React SPA   │ ─────────▶ │  Spring Boot modular monolith    │ ────────▶ │  PostgreSQL   │
 │  (Phase 10)  │            │  identity · drive · audit        │           │  source of    │
 │        │ ◀───────── │  (+ upload, sharing, retention, jobs)  │ ◀──────── │  truth        │
 └──────────────┘   JSON     └──────────────────────────────────┘           └───────────────┘
                                              │                    │
                          presigned URLs      │                    │  cache / rate limit /
                          (Phase 4–5)         ▼                    ▼  coordination (Phase 6)
                                       ┌──────────────┐     ┌──────────────┐
                                       │ MinIO / S3   │     │    Redis     │
                                       │ objects      │     │ disposable   │
                                       └──────────────┘     └──────────────┘
```

- **PostgreSQL** is authoritative for users, sessions, metadata, permissions, quotas, upload state,
  versions and audit.
- **Object storage** holds binary data only, under random opaque keys.
- **Redis** is disposable coordination state: a listing cache, rate-limit counters and upload
  hints. Nothing in it is authoritative, and no response is incorrect without it.
- **No Kafka or other broker.** Durable background work uses a PostgreSQL job table and a
  worker in the same process (§12).

## 2. Backend module map

```text
com.cloudvault
├── CloudVaultApplication        Spring Boot entry point
├── common                       Errors (RFC 9457), request IDs, cursors, normalisation
├── config                       Typed configuration, security, JWT, OpenAPI, JSON, scheduling
├── identity                     Users, sessions, authentication, quota account, /me
├── drive                        Folders, files, listing, search, download URLs
├── storage                      StorageProvider over the S3 API; the only code that knows buckets
├── upload                       Upload sessions, parts, completion, expiry, coordination hints
├── cache                        Listing and search pages, cache-aside with per-owner generations
├── ratelimit                    Fixed-window rate limiting (one Lua script on Redis)
├── sharing                      User and link shares; live permission checks for the drive
├── retention                    Recycle-bin purge sweep (run as the TRASH_PURGE job)
├── jobs                         Durable background jobs: queue, worker, handlers (§12)
├── versions                     Immutable file versions
├── quota                        Atomic quota accounting
└── audit                        Append-only activity events and the activity feed
```

Later phases add `admin`.
Modules depend on `common` and `config`; they do not depend on each other's internals. Cross-module
interaction goes through services.

### Layering

```text
web (controllers, DTOs, validation)  →  service (transactions, authorisation, audit)
                                     →  repository (Spring Data JPA + JdbcTemplate)
```

- Controllers are thin: they bind and validate input, call one service method and map the result.
- Services own transaction boundaries (`@Transactional`) and every authorisation check.
- Entities never leave the service layer; controllers speak DTOs only.

## 3. Request pipeline

1. `RequestIdFilter` — accepts a well-formed `X-Request-Id` or generates one, puts it in the MDC,
   echoes it on the response and logs `method path status duration`.
2. Spring Security — CORS, then bearer-token authentication (stateless, no HTTP session).
3. `RateLimitInterceptor` — counts the request against the policy for its scope (§9) and
   rejects it with `429 rate_limited` once the window is exhausted.
4. Spring MVC — content negotiation, Jackson 3 (strict: unknown JSON fields are rejected).
5. Service — ownership/permission check, business logic, audit, transaction commit.
6. `GlobalExceptionHandler` — converts any failure into a `ProblemDetail` response.

## 4. Error model

All errors are RFC 9457 problem documents with `Content-Type: application/problem+json`.

```json
{
  "type": "urn:cloudvault:error:validation_error",
  "title": "Bad Request",
  "status": 400,
  "detail": "Request validation failed.",
  "instance": "/api/v1/folders",
  "code": "validation_error",
  "requestId": "0f1c9d1e-6f7e-4a44-9a6f-1a2b3c4d5e6f",
  "timestamp": "2026-12-06T13:16:00.123456Z",
  "errors": [{ "field": "name", "message": "Name must not be blank." }]
}
```

| `code` | Status | Meaning |
|---|---|---|
| `validation_error` | 400 | One or more fields are invalid; see `errors`. |
| `invalid_json` | 400 | Body is missing or is not well-formed JSON. |
| `invalid_parameter` / `missing_parameter` | 400 | Query or path parameter problem. |
| `invalid_cursor` | 400 | Pagination cursor is malformed or belongs to another listing. |
| `unauthorized` | 401 | No or invalid credentials. |
| `forbidden` | 403 | Authenticated but not allowed. |
| `not_found` | 404 | Resource does not exist **or is not owned by the caller** (prevents ID enumeration). |
| `folder.name.duplicate` | 409 | A folder with that name already exists in the parent. |
| `folder.invalid_move` | 409 | Move would create a cycle. |
| `auth.email_taken` | 409 | Registration email already registered. |
| `auth.invalid_credentials` | 401 | Wrong email or password (identical for both cases). |
| `auth.refresh_*` | 401 | Refresh token missing, invalid, expired or reused. |
| `conflict` | 409 | Generic integrity conflict. |
| `internal_error` | 500 | Unexpected failure; details are logged, never returned. |

## 5. Identity and authentication

Decision: [ADR-001](DECISIONS.md#adr-001--authentication-transport-bearer-access-token--httponly-refresh-cookie).

- **Access token** — short-lived (15 min) HS256 JWT sent as `Authorization: Bearer …`. The SPA
  keeps it in memory only. Claims: `iss`, `sub` (user id), `email`, `iat`, `exp`, `jti`.
- **Refresh token** — 256-bit opaque random value in an `HttpOnly`, `SameSite=Lax`, `Secure`
  (production) cookie scoped to `/api/v1/auth`. Only its SHA-256 hash is stored, in
  `auth_sessions`.
- **Rotation** — every refresh revokes the presented session and issues a new one in the same
  *family*. Presenting an already-revoked token revokes the whole family and is audited
  (`AUTH_REFRESH_REUSE_DETECTED`).
- **Per-request verification** — the JWT filter loads the user by id and rejects tokens for missing
  or non-`ACTIVE` accounts, so suspension takes effect immediately rather than at token expiry.
- **CSRF** — the API authenticates with a header, not a cookie, so CSRF tokens are not required.
  The two cookie-bearing endpoints (`refresh`, `logout`) are `POST`-only and protected by
  `SameSite` plus the CORS allowlist. Trade-offs are documented in ADR-001.
- **Passwords** — BCrypt (cost 12); 12–72 bytes. Login runs a dummy hash comparison when the email
  is unknown so that timing does not reveal account existence.

## 6. Drive metadata

Decision: [ADR-002](DECISIONS.md#adr-002--folder-semantics-and-root-addressing).

### Model

- Each user has a **virtual root**: `folders.parent_id IS NULL` and `files.folder_id IS NULL`.
  There is no root row to create, move or delete. The API addresses it as the literal path
  segment `root`; DTOs use `null` ids and the display name `My Drive`.
- Folder names are stored twice: `name` (NFC-normalised, trimmed, as typed) and `normalized_name`
  (lower-cased) which drives uniqueness and sorting.
- Files keep `display_name` / `normalized_name` but **allow duplicate names**, matching the
  behaviour of mainstream drives.
- `files.current_version_id` points at the file's current `file_versions` row (foreign key added
  in `V4`).
- File rows are created by the upload pipeline when an upload completes (§8). The Phase 3 tests
  still seed rows with SQL so that rename, move and delete are covered without an object store.

### Invariants

| Invariant | Where it is enforced |
|---|---|
| Unique folder name per owner + parent (case-insensitive), among live rows | Two partial unique indexes (`parent_id IS NULL` / `IS NOT NULL`, `deleted_at IS NULL`) |
| A folder is never its own ancestor | Service check under a per-owner `pg_advisory_xact_lock`, plus `CHECK (parent_id <> id)` |
| Every folder and file belongs to exactly one owner | `NOT NULL` FK to `users`; every query filters on `owner_id` |
| Deleted rows are invisible | `deleted_at IS NULL` in every query, `@SQLRestriction` on the entities |
| Deleting a folder deletes its whole subtree | One recursive-CTE statement updating folders and files atomically |

The advisory lock is what makes the cycle check safe: without it two concurrent moves (A → B and
B → A) could each pass validation and jointly create a cycle.

### Listing and pagination

`GET /api/v1/folders/{id}/children` and `GET /api/v1/folders/root/children` return one ordered
stream — folders first, then files — with keyset pagination:

- Sort keys: `name` (default, `normalized_name COLLATE "C"`) or `createdAt`; `order` is `asc`
  (default) or `desc`. The id breaks ties, so the order is total and stable.
- A cursor encodes `version | scope | sort | order | rank | id | key`, Base64URL-encoded. It is
  opaque, not a secret: authorisation is applied on every page. A cursor from another listing or
  with different sort parameters is rejected with `invalid_cursor`.
- `limit` defaults to 50 and is capped at 200 (a larger value is reduced, not rejected). The
  service fetches `limit + 1` rows to decide whether `nextCursor` is needed; there is no `OFFSET`.

Every entry is `{"type": "FOLDER", "folder": {…}}` or `{"type": "FILE", "file": {…}}`, so the
client branches on `type` and reads exactly one of the two objects. The response also echoes the
listed folder as `folder` (`id: null`, `name: "My Drive"` for the root).

### Search

`GET /api/v1/search?q=…&type=ALL|FOLDER|FILE` performs a case-insensitive substring match on
`normalized_name`, scoped to the caller's live rows and to the items currently shared with the
caller (§10), using GIN trigram indexes. Results use the same item shape and cursor pagination as
listings. Because the result depends on shares other users control, a search page is never cached.

## 7. Object storage

Decision: [ADR-006](DECISIONS.md#adr-006--object-storage-s3-api-adapter-s3mock-as-the-local-store).

`StorageProvider` is the only code that knows about buckets, endpoints or credentials.
`S3StorageProvider` implements it with the AWS SDK for Java v2 and plain S3 calls, so AWS S3, a
self-hosted MinIO build or any other S3-compatible service is a configuration change. Local
development and the integration tests use Adobe S3Mock (`adobe/s3mock:5.2.3`).

| Operation | Purpose |
|---|---|
| `ensureBucket` | Create the bucket, or verify that it is reachable |
| `put`, `stat`, `open`, `delete` | Single objects; `open` returns a stream |
| `createMultipartUpload`, `uploadPart`, `listParts`, `completeMultipartUpload`, `abortMultipartUpload` | Multipart uploads |
| `presignUploadPart`, `presignGet` | Short-lived URLs for one object and one action |
| `listObjects`, `listMultipartUploads` | Everything in the bucket, for reconciliation (§12) |

Rules:

- **Object keys are random and opaque**: `objects/<uuid>`. A file name never appears in a key, so
  renaming a file cannot orphan an object and names cannot leak through storage paths or logs.
- **The bucket is created or verified at start-up.** In `prod` a failure aborts start-up
  (`required-at-startup: true`); in `dev` and `test` it is logged and uploads then fail with
  `503 storage_error`.
- **Presigned URLs are minted only by application code that has already authorised the caller**,
  are scoped to one object and one HTTP action, and expire after `presign-ttl` (5 min) or
  `part-presign-ttl` (15 min). They are SigV4 query-signed, so they contain the access key id —
  that is inherent to the scheme — but never the secret key.
- **Credentials exist only in the `S3Client` / `S3Presigner` beans.** No DTO, log line or OpenAPI
  document contains them, and storage failures are reported without endpoint, bucket or key details.
- `public-endpoint` is the address the *browser* should use for presigned URLs when it differs from
  the address the application itself uses.

Failures: `ObjectNotFoundException` becomes `404 not_found`; any other `StorageException` becomes
`503 storage_error` (`StorageExceptionHandler`). The cause is logged, never returned.

S3Mock does not validate presigned signatures or expiry and implements no bucket CORS. Tests
therefore assert the scope and `X-Amz-Expires` of a URL at the application layer; proving that an
expired URL is rejected needs a stricter store.

## 8. Upload sessions

Decision: [ADR-007](DECISIONS.md#adr-007--upload-protocol-finalize-then-commit-with-quota-reservations).

### Endpoints

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/v1/uploads` | Validate, reserve quota, start a multipart upload (201) |
| `GET` | `/api/v1/uploads/{id}` | State and stored parts, for resuming |
| `PUT` | `/api/v1/uploads/{id}/parts/{partNo}` | Stream one part through the API |
| `POST` | `/api/v1/uploads/{id}/parts/{partNo}/presign` | Short-lived URL for one part, sent straight to the store |
| `POST` | `/api/v1/uploads/{id}/complete` | Validate, assemble, commit File + FileVersion |
| `POST` | `/api/v1/uploads/{id}/abort` | End the session and release the reservation (204) |
| `GET` | `/api/v1/files/{id}/download` | Authorise, then return a short-lived download URL |

A session is addressed by an opaque id and is only ever looked up together with the caller's user
id, so another user's session is reported as `404` exactly like one that does not exist.

`POST /api/v1/uploads` takes an optional `fileId` to upload a **new version of a file that already
exists** (§11). The file must be the caller's and must not be in the recycle bin; `folderId` then
has to be omitted and `fileName` is optional and ignored. The session's `targetFileId` says what it
is for; reservation, parts, presigned URLs and idempotent completion are unchanged.

### Chunk strategy

`chunkSize` is optional. When omitted the default is 8 MiB; when given it must be between 5 MiB
(the S3 minimum for every part but the last) and 64 MiB. `partCount = ceil(size / chunkSize)` and
may not exceed 10 000. A file smaller than the chunk size is a single part, and that part may be
smaller than 5 MiB. Every part except the last must be exactly `chunkSize` bytes.

### Lifecycle

```text
ACTIVE ──complete──▶ FINALIZING ──metadata commit──▶ COMPLETED
  └──abort / expiry / definitive failure──▶ ABORTED | EXPIRED | FAILED
```

`FINALIZING` is durable: the object is being (or has been) assembled in the store, so a crash
before the metadata commit can be finished by a later `complete` call or by the sweeper.

Completion, in order:

1. Read the session under `SELECT … FOR UPDATE`; a second call on a `COMPLETED` session returns the
   same file.
2. `ListParts` in the store — the authoritative list — and check that parts `1..partCount` exist
   with the expected sizes. If the client sent a `parts` list, every part number and eTag must
   match. Nothing is committed on a mismatch and the session stays `ACTIVE`.
3. Move the session to `FINALIZING` and release the lock.
4. Assemble the object, then verify its size and, when the client declared one, its SHA-256 (the
   object is streamed through the digest, never buffered).
5. In **one transaction**: insert the `files` row, insert its first `file_versions` row, point the
   file at that version, turn the reservation into `used_bytes`, mark the session `COMPLETED` and
   write the audit event. A version upload does the same without the new `files` row: it appends a
   `file_versions` row with the next version number and moves the file's pointer (§11).

### Quota

| Event | Effect on `quota_accounts` |
|---|---|
| Session created | `reserved_bytes += size`, conditional on `used + reserved + size <= quota` |
| Abort, expiry, failure | `reserved_bytes -= size`, exactly once |
| Completion | `reserved_bytes -= size`, `used_bytes += size` |

Each change is one conditional `UPDATE`, so the row lock makes check and change a single atomic
step; the database constraint `used_bytes + reserved_bytes <= quota_bytes` is the backstop. The
reservation and the session row commit together. A request that does not fit gets
`409 quota.exceeded` and reserves nothing.

### Streaming

A part uploaded through `PUT` is streamed from the request in 8 KiB blocks into a temporary file
that the store reads back; a stream that exceeds the expected part size is rejected without being
written out. The alternative is a presigned part URL, where the bytes never touch the application.
The application therefore never holds a whole file in memory, and the only per-request state is
one chunk on disk.

### Failure and recovery

| Situation | Result |
|---|---|
| Object storage unreachable or slow | `503 storage_error`; the session is unchanged and the client retries |
| Parts missing, wrong size, or eTag mismatch | `409`; the session stays `ACTIVE` so the client can fix it |
| Assembled size differs, declared checksum does not match, target folder gone, nothing assembled | `409`; the session becomes `FAILED`, the reservation is released and the object is deleted |
| Session past `expires_at` | `410 upload.expired` on access; the reservation is released lazily, or by the sweeper |
| Process dies between assembly and the metadata commit | Session stays `FINALIZING`; `complete` again, or the sweeper, commits it |

`UploadMaintenanceService` runs every `sweep-interval` (5 min by default) as the `UPLOAD_CLEANUP`
job (§12). It expires abandoned `ACTIVE` sessions and finishes interrupted `FINALIZING` ones,
selecting rows with
`FOR UPDATE SKIP LOCKED` so several instances can run it. The database transition commits first;
discarding the multipart upload in the store afterwards is best effort, because storage garbage
can be reclaimed later while a held reservation cannot.

### Error codes

`quota.exceeded` (409), `upload.too_many_active` (409), `upload.file_too_large` (413),
`upload.too_many_parts` (413), `upload.invalid_part_size` (400 from the API, 409 from completion),
`upload.checksum_mismatch` (400 for a part, 409 for the object), `upload.invalid_body` (400),
`upload.not_ready` (409), `upload.incomplete` (409), `upload.part_mismatch` (409),
`upload.unexpected_part` (409), `upload.not_active` (409), `upload.expired` (410),
`upload.finalizing` (409), `upload.already_completed` (409), `upload.finalization_failed` (409),
`upload.target_folder_missing` (409), `upload.target_file_missing` (409), `file.no_content` (409).

## 9. Redis: listing cache, rate limiting and coordination

Redis holds nothing that PostgreSQL cannot rebuild. Every use answers two questions — what if the
key is gone, and what if Redis is down — and the health endpoint ignores Redis
(`management.health.redis.enabled: false`) because no correct response depends on it.

| Use | Keys | Key gone | Redis down |
|---|---|---|---|
| Listing cache | `cv:cache:gen:{ownerId}`, `cv:cache:listing:{ownerId}:{generation}:{pageHash}` | Read PostgreSQL | Read PostgreSQL |
| Rate limiting | `cv:rl:{scope}:{identifier}:{windowStart}` | Counter restarts in the next window | Request allowed |
| Upload hints | `cv:upload:{sessionId}:coord`, `cv:upload:{sessionId}:progress` | No hints; the next activity rebuilds them | Uploads continue without hints |

### Listing cache

- Cache-aside around `GET /api/v1/folders/{id}/children` for the caller's **own** folders: look
  the page up, and on a miss query PostgreSQL and store the page for
  `cloudvault.cache.listing-ttl` (default 30 s). PostgreSQL is the authority; a miss, a value
  written by another version of the code, or an unreachable Redis all fall through to the
  database.
- Since Phase 7 two kinds of read are deliberately **not** cached: a folder reached through a
  share (authorised per request, §10) and search (its result depends on shares other users
  control). A revocation must be visible on the next request, not after a TTL.
- The key contains the owner id, the owner's **generation** and a hash of every parameter that
  changes the result (scope, sort, order, limit, cursor), so pages are never shared between users
  or between queries.
- Invalidating is `INCR cv:cache:gen:{ownerId}`: one atomic step makes every page of that owner
  unreachable, with no key scan and no key left behind. Pages of the old generation are left to
  expire by TTL.
- Every folder and file mutation, and every completed upload, calls `evictOwnerAfterCommit`. The
  bump is deferred until the transaction commits, and the generation is read *before* the query,
  so a concurrent reader can never store a pre-commit page under the new generation.
- An owner with no counter is at generation 0 and the first `INCR` yields 1, so even the first
  invalidation is not a no-op.
- **Bound on stale data:** the TTL, and only when Redis fails at the moment a mutation commits.
  While Redis is unreachable nothing is read from the cache, so a change is visible at once.

### Rate limiting

- Fixed windows on Redis. One Lua script does `INCR` and sets `PEXPIRE` when the key is new, so the
  counter and its expiry cannot interleave with another client and a counter never outlives its
  window. The window start is part of the key, so a new window is a new key and the old one expires
  on its own.
- Scopes and defaults (`cloudvault.rate-limit.*`): `auth` 30/min by remote address, `upload`
  120/min, `upload-part` (`PUT /api/v1/uploads/{id}/parts/{n}`) 1200/min, `share-link` 120/min by
  remote address for anonymous calls to the public link endpoints, and `api` (everything else
  under `/api/v1/**`) 600/min by user id. The interceptor runs after the security filter chain,
  so an authenticated caller is counted by user id and an anonymous one by address.
- Every response carries `X-RateLimit-Limit` and `X-RateLimit-Remaining`. A denied request gets
  `429`, a `Retry-After` header and the standard problem document with code `rate_limited`.
- **Failure policy: fail open.** If the counter cannot be consulted the request is allowed and a
  warning is logged (the first failure, then every hundredth). The limiter protects against abuse;
  it is not an authorisation boundary, and a Redis outage must not take the API down. There is no
  in-memory fallback, because it would silently multiply the limit by the number of instances.

### Upload coordination

- `cv:upload:{sessionId}:coord` (hash: `storageUploadId`, `lastPart`, `lastActivityAt`) and
  `cv:upload:{sessionId}:progress` (bytes streamed through the API) are written in one pipeline on
  session creation, on every part upload and on every part presign. Their TTL
  (`cloudvault.upload.coordination-ttl`, default 10 min) is renewed on each activity, and both keys
  are deleted when the session is completed, aborted, expired or failed.
- `GET /api/v1/uploads/{id}` adds `lastActivityAt` and `progressBytes` when a hint exists and omits
  them otherwise. The session row and the object store's part list stay authoritative, so a lost
  key costs a hint, never an upload.
- The job queue follows the same principle, one step further: the row in PostgreSQL is the only
  record of pending work and Redis is not involved at all (§12).

### Configuration

`spring.data.redis.*` (host, port, password, database, 500 ms command and connect timeouts),
`cloudvault.cache.enabled|listing-ttl`, `cloudvault.rate-limit.enabled` with one policy per scope,
and `cloudvault.upload.coordination-enabled|coordination-ttl`. The `test` profile turns all three
features off so that only the tests which exercise them touch Redis.

## 10. Sharing and permissions

A share grants one named user, or anybody holding a link token, read-only access to one file or
one folder. A share never copies data and never changes ownership: the owner keeps every mutation
right and a recipient can only read. The policy — permission levels, token entropy, expiry
defaults, revocation — is [ADR-009](DECISIONS.md#adr-009--share-policy-read-only-shares-hashed-link-tokens-live-authorization).

### Model

`shares` (`V5`): `id`, `resource_type` (`FILE` | `FOLDER`), `resource_id` (no foreign key, because
it is polymorphic), `creator_id`, `recipient_email` **or** `token_hash` (exactly one, enforced by
a CHECK), `permission` (`VIEW` | `DOWNLOAD`), `created_at`, `expires_at`, `revoked_at`. A partial
unique index allows one live share per resource and recipient while revoked rows stay for the
audit trail.

| | User share | Link share |
|---|---|---|
| Addressed by | the recipient's normalised e-mail | a 256-bit random token (43 characters, Base64URL) |
| Stored | `recipient_email` | `token_hash`, the SHA-256 of the token; the raw token is returned once at creation and never stored or logged |
| Expiry | none unless `expiresAt` is given | `cloudvault.share.default-link-ttl` (7 d) unless given; never longer than `cloudvault.share.max-ttl` (365 d) |
| Used by | the signed-in recipient | anyone; no account is needed |

`DOWNLOAD` includes `VIEW`: a downloader may also list the folder it was shared. There is no
`EDIT` level: Phase 8 kept shares read-only (ADR-010). A recipient may read the version history of
a shared file, but cannot upload a version, restore one, or restore an item from the bin.

### Endpoints

| Method | Path | Who | Purpose |
|---|---|---|---|
| `POST` | `/api/v1/shares` | owner | Share a file or folder with a user (`recipientEmail`) or create a link (no recipient). A link's token is in the response, once |
| `GET` | `/api/v1/shares?resourceType=&resourceId=` | owner | The caller's own shares for one item |
| `GET` | `/api/v1/shares/received` | recipient | Items shared with the caller, newest first, keyset-paginated |
| `DELETE` | `/api/v1/shares/{shareId}` | creator | Revoke; idempotent |
| `GET` | `/api/v1/shares/{token}` | anyone | Resolve a link to the item it shares |
| `GET` | `/api/v1/shares/{token}/children` | anyone | List a folder reached through a link |
| `GET` | `/api/v1/shares/{token}/download` | anyone | Download URL for the linked file |
| `GET` | `/api/v1/shares/{token}/files/{fileId}/download` | anyone | Download URL for a file inside the linked folder |

The four `/{token}` routes are the only application endpoints that need no access token, besides
the authentication endpoints and the health probes. The literal `/received` route is matched
first, so it is never treated as a token.

### Authorisation

- **Every request is authorised against the current rows.** `ShareAccessService` answers "what may
  this user do with this item" from PostgreSQL. Nothing is cached and no permission is copied into
  a token, so a revocation takes effect on the next request.
- **A share on a folder covers its whole subtree and follows moves.** A recursive CTE walks from
  the file or folder up to the root and takes the strongest active permission on the way. A file
  moved out of a shared folder loses the share; a folder moved into it gains the share.
- **The owner is never restricted by a share.** Rename, move, delete, upload into, share and
  revoke are owner-only. A recipient can list and, with `DOWNLOAD`, download.
- **A soft-deleted resource cannot be reached through a share**, even while the share is active.
  That includes a share made directly on a file and it includes the version history. Restoring the
  resource makes its still-active shares work again; purging it deletes them (§11).
- **Listing:** the owner's own folders are cached as before; a folder reached through a share is
  authorised and read from PostgreSQL on every request. Search covers the caller's own items and
  everything currently shared with them, and is never cached (§9).
- **Download:** `GET /api/v1/files/{id}/download` authorises first — owner, or an active
  `DOWNLOAD` share on the file or on a folder above it — and only then mints a presigned URL for
  the current version. A `VIEW` share gets `403 share.download_not_allowed`; anything else is
  reported exactly like a file that does not exist (`404 not_found`), so ids cannot be probed.
- **Links fail closed and all look the same.** An unknown, revoked, expired or malformed token, or
  a link to a deleted item, all answer `404 share.not_found` with the same body. A `VIEW` link can
  resolve and list but not download.
- **Token hygiene:** link tokens never reach the logs; `RequestPaths` replaces the token segment of
  a share path with `[redacted]` in the request-id filter and the error handler. A token is not a
  credential: it is rejected as a bearer token, as an API key header and as a query parameter.

### Rate limiting and audit

Anonymous calls to the link endpoints use their own `share-link` scope (120/min by remote
address), separate from the owner's `api` budget (§9). Creating and revoking a share write
`SHARE_CREATED` and `SHARE_REVOKED` audit events (resource type `SHARE`, with the target type and
the kind of share in the metadata) in the same transaction as the change.

## 11. Versions, recycle bin and retention

Decision: [ADR-010](DECISIONS.md#adr-010--versions-recycle-bin-and-what-counts-toward-quota).

### Versions

A file is a row in `files` plus a list of immutable rows in `file_versions`;
`files.current_version_id` says which one a download returns. Every completed upload has always
written one version row; Phase 8 lets an upload target a file that already exists.

- **Uploading a version.** `POST /api/v1/uploads` accepts an optional `fileId`. The file must be
  owned by the caller and must not be in the recycle bin; `folderId` then has to be omitted and
  `fileName` is optional and ignored, because a version neither renames nor moves the file. The
  session stores `target_file_id` (a `CHECK` allows a folder or a file, never both), reserves quota
  exactly as before and is completed the same way.
- **Completion** takes the per-owner tree lock, appends one row with `version_number = max + 1`,
  moves the pointer to it, turns the reservation into usage and writes `FILE_VERSION_UPLOADED`. The
  unique `(file_id, version_number)` index is the backstop. If the target file was deleted in the
  meantime the session becomes `FAILED`, the reservation is released and the answer is
  `409 upload.target_file_missing`.
- **Immutability.** A `file_versions` row is inserted once and removed only together with its file.
  A `BEFORE UPDATE` trigger (`V6`) rejects every change, so the invariant does not depend on
  application code.
- **Restore** (`POST /api/v1/files/{id}/versions/{versionId}/restore`, owner-only) moves the pointer
  back under the tree lock. Nothing is copied and no version number is created or reused, so the
  current version number may move backwards; restoring the version that is already current is a
  no-op. A version id that belongs to another file, and any file the caller does not own, are
  reported as `404`.
- **History** (`GET /api/v1/files/{id}/versions?limit=&cursor=`) is keyset-paginated, newest first,
  and readable by the owner and by anyone with an active share on the file or on a folder above it.
  A file in the bin, and one the caller cannot see, are `404`.

### Recycle bin

`DELETE` has not changed: the item is marked deleted and disappears from every listing, search and
share. What is new is that it can be listed, restored and — once the retention window has ended —
purged.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/api/v1/trash?type=&limit=&cursor=` | The caller's bin, most recently deleted first; `type` is `ALL`, `FOLDER` or `FILE` |
| `POST` | `/api/v1/files/{id}/restore` | Bring a file back |
| `POST` | `/api/v1/folders/{id}/restore` | Bring a folder and its whole subtree back |

- A deleted folder is **one** bin entry: an item is listed only when the folder containing it is
  not itself in the bin. Every entry carries `deletedAt` and `purgeAt`, which is `deletedAt` plus
  the configured window.
- Restore is owner-only and reports anything that is not in the caller's bin as `404`. It fails
  with `409 restore.parent_deleted` when the containing folder is in the bin, and with
  `409 folder.name.duplicate` when a live sibling has taken the folder's name. Restoring a folder
  restores its whole subtree; when two folders inside it were deleted one after the other under
  the same name, the first restored wins and the other stays in the bin.
- A restore evicts the owner's listing cache and writes `FILE_RESTORED` / `FOLDER_RESTORED`.
- The bin is private to its owner and is never cached.

### Retention sweep

`RetentionService.purgeExpired()` is announced every `cloudvault.retention.sweep-interval` (1 h) as
the `TRASH_PURGE` job and runs in the worker (§12). It removes what has been deleted for longer
than `cloudvault.retention.trash-ttl` (30 d), at most
`cloudvault.retention.batch-size` (200) folders and as many files per run.

1. Candidates are the **roots** of a bin — a deleted folder takes its subtree with it — and are
   read without a lock.
2. Each candidate is re-checked in **its own transaction** under the owner's tree lock, so a restore
   that committed first always wins and several instances can sweep at once.
3. In that transaction: end the upload sessions that still reserve bytes for the item (expire,
   release, audit `UPLOAD_EXPIRED` with `reason = target_purged`), delete the shares, delete the
   rows, subtract the sizes of the removed versions from `used_bytes` and write `FILE_PURGED` /
   `FOLDER_PURGED`.
4. After the commit, best effort: delete the objects of the purged versions and abort the multipart
   uploads of the sessions that were still open. Metadata goes first on purpose — a failed object
   deletion leaves an orphan that reconciliation (§12) can reclaim, while a row without its
   object would be a file that cannot be downloaded.
5. An item whose transaction fails is logged and skipped; it is still in the bin and the next run
   retries it.

Upload sessions are why a purge is more than a `DELETE`: `upload_sessions.target_folder_id` and
`target_file_id` reference the item. A session that still holds a reservation is expired, the
completed session that created a purged file is deleted, and a session that had already ended is
only detached from the item.

### Shares and quota

- **Shares.** A share on an item in the bin is inactive, including a share made directly on a file
  and including the version history. Restoring the item makes its still-active shares work again,
  because authorisation is computed from the current rows; a revoked or expired share stays dead.
  Purging the item deletes its share rows.
- **Quota.** `used_bytes = Σ file_versions.size_bytes` over all of the user's files, the bin
  included. Uploading a version adds its size; restoring a version, deleting an item and restoring
  it change nothing; a purge subtracts what it removed. Deleting a file therefore does not free
  quota — the bytes are released when the retention window ends.

## 12. Background jobs

Decision: [ADR-011](DECISIONS.md#adr-011--durable-background-jobs-a-postgresql-queue-with-leases-and-a-fencing-token).

Periodic work is announced in a PostgreSQL queue and run by a worker in the same process. Redis is
not part of it: the row is the only record of pending work, so nothing is lost when Redis is
unavailable or an instance restarts.

### The queue

`background_jobs` (`V7`): `id`, `type`, `state`, `dedupe_key`, `attempts`, `max_attempts`,
`next_run_at`, `lease_token`, `lease_until`, `heartbeat_at`, `last_error`, `created_at`,
`updated_at`, `finished_at`. States are `READY`, `RUNNING`, `RETRY`, `DONE` and `FAILED`; the
database checks the type and the state, and requires a lease on every `RUNNING` row.

| Step | Statement | Effect |
|---|---|---|
| Enqueue | `INSERT … ON CONFLICT DO NOTHING` | A `READY` job due at `next_run_at`; one unfinished job per `dedupe_key` |
| Claim | `UPDATE … WHERE id IN (SELECT … FOR UPDATE SKIP LOCKED) RETURNING …` | The oldest due job — or a `RUNNING` job whose lease expired — becomes `RUNNING`, `attempts + 1`, with a new `lease_token` and `lease_until` |
| Heartbeat | `UPDATE … WHERE id = ? AND state = 'RUNNING' AND lease_token = ?` | Extends the lease; no row updated means the job was taken over |
| Complete | same `WHERE` | `DONE`, lease cleared |
| Fail | same `WHERE` | `RETRY` after `min(retry-max, retry-base × 2^(attempt − 1))`, or `FAILED` once `attempts ≥ max_attempts` |
| Reap | `UPDATE … WHERE state = 'RUNNING' AND lease_until <= now AND attempts >= max_attempts` | `FAILED`, so a job that keeps killing its worker cannot loop |
| Prune | `DELETE … WHERE state IN ('DONE', 'FAILED') AND finished_at < cutoff` | Removes finished rows after `finished-ttl` |

- **One hand-out.** The claim is one statement in its own transaction and the handler runs outside
  any transaction, so two instances polling at once never get the same job.
- **A lease is a time and a fencing token.** `lease_token` changes with every claim and every later
  update presents it. A worker whose job was taken over updates nothing and gets a
  `LeaseLostException`; a lease that has merely expired, without anyone taking the job, does not
  stop its owner from finishing.
- **A crash costs an attempt.** A job that was `RUNNING` when the process died is claimed again once
  its lease expires (2 min by default), one attempt further.
- **No payload.** The type is the unit of work and every handler scans a bounded batch.
- **Dedupe.** Periodic jobs use their type as `dedupe_key`, so an interval that elapses while a job
  is still unfinished does not pile up more of it.

### The work

| Job | Does | Interval |
|---|---|---|
| `UPLOAD_CLEANUP` | Expires abandoned sessions, finishes interrupted finalizations (§8), aborts multipart uploads no live session refers to | `cloudvault.upload.sweep-interval` (5 min) |
| `TRASH_PURGE` | The retention sweep of §11 | `cloudvault.retention.sweep-interval` (1 h) |
| `ORPHAN_RECONCILE` | Deletes objects that no version row and no ACTIVE or FINALIZING session refers to | `cloudvault.jobs.reconcile-interval` (1 h) |
| `CHECKSUM_EXTRACT` | Streams the objects of versions without a client checksum; writes SHA-256 and detected content type to `file_version_metadata` | `cloudvault.jobs.extract-interval` (10 min) |
| `QUOTA_REPAIR` | Recomputes `used_bytes` and `reserved_bytes` from the rows, one locked account at a time; audits `QUOTA_REPAIRED` when it corrects something | `cloudvault.jobs.quota-repair-interval` (1 h) |
| `AUDIT_AGGREGATE` | Recomputes per-day, per-action counts for the last two UTC days into `audit_daily_rollups` | `cloudvault.jobs.audit-rollup-interval` (1 h) |

- **Idempotent by contract.** A handler may run twice for the same rows: deleting an object twice,
  recomputing a counter and re-reading a checksum are no-ops the second time. It heartbeats between
  items and stops at the first heartbeat that fails.
- **An item that fails does not stop the others.** The job fails at the end if any item failed, so
  the failure is in the job row and the run is retried with backoff.
- **Reconciliation is conservative.** It never touches a key that is not `objects/<uuid>`, anything
  a version row or a live session still refers to, or anything younger than `orphan-grace` (25 h,
  longer than a session lives). The grace period covers the moment in which a multipart upload
  exists but the session has not been given its storage id yet.
- **Measurements live beside the version.** A `file_versions` row is immutable (ADR-010), so the
  server's checksum and detected type go to `file_version_metadata`, written once per version. The
  type comes from the first bytes of the object; a declared type or a file name is not evidence.
- **One worker per instance.** A single scheduler thread claims and runs one job at a time until
  nothing is due, then polls again after `poll-interval` (1 s). Scale by adding instances.

### Configuration

`cloudvault.jobs.enabled`, `poll-interval`, `lease`, `max-attempts`, `retry-base`, `retry-max`,
`finished-ttl`, `orphan-grace`, `reconcile-interval`, `extract-interval`, `quota-repair-interval`,
`audit-rollup-interval`, `prune-interval`, `batch-size`. With `enabled: false` nothing is
scheduled; the `test` profile turns it off so that tests enqueue work and run the worker
themselves.

## 13. Audit

- `audit_events` is append-only: `id`, `actor_id`, `action`, `resource_type`, `resource_id`,
  `metadata` (JSONB), `created_at`. Writes use `JdbcTemplate` in the same transaction as the action
  they describe, so an action and its audit record commit or roll back together.
- Recorded now: registration, sign-in, sign-out, refresh, refresh-token reuse, folder
  create/rename/move/delete, file rename/move/delete, upload started/aborted/expired/failed,
  file uploaded, file version uploaded and restored, file and folder restored and purged,
  share created/revoked, and a quota counter corrected by the repair job (`QUOTA_REPAIRED`).
- `audit_daily_rollups` holds one row per UTC day and action, recomputed by the
  `AUDIT_AGGREGATE` job for the last two days (§12). The raw events stay the record.
- `GET /api/v1/activity` returns the caller's own events, newest first, keyset-paginated.

## 14. Configuration and profiles

Typed configuration lives under `cloudvault.*` and is bound to `CloudVaultProperties`
(validated at startup). Profiles:

| Profile | Purpose | Notable defaults |
|---|---|---|
| `dev` | Local development (default) | Development JWT secret, `Secure=false` cookie, CORS for `http://localhost:5173`, health details shown |
| `test` | Integration tests | Test-only secret, 1 MiB default quota, cache, rate limiting and upload hints off, Redis database 1, 3 database connections per context, quiet logging |
| `prod` | Deployment | Database URL/user/password and JWT secret are **required** environment variables; `Secure=true`; no health details; OpenAPI off by default |

Secrets are never committed. `.env.example` documents every variable; `.env` is ignored.

Redis is configured through `spring.data.redis.*` and the three feature switches described in
§9. The `prod` profile requires `CLOUDVAULT_REDIS_HOST`, because the base profile falls back to
`localhost`. The job queue is configured under `cloudvault.jobs.*` (§12) and the `test` profile
turns its scheduling off.

## 15. Database migrations

- Flyway, `classpath:db/migration`, validated on migrate; Hibernate runs with `ddl-auto: validate`
  so the mapping and the schema cannot drift silently.
- Migrations are scoped to the phase that needs them and are never edited after release:
  `V1` baseline (extensions), `V2` identity + audit, `V3` drive, `V4` upload sessions, parts and
  file versions, `V5` shares, `V6` version upload targets, the version-immutability trigger and
  the recycle-bin indexes, `V7` the job queue, version metadata and audit rollups. Phases 10+
  add `V8`, …
- Constraints that express invariants (uniqueness, non-negative quota, allowed states) live in the
  database, not only in application code.

## 16. Testing strategy

| Kind | Tooling | Runs in |
|---|---|---|
| Unit tests (`*Test`) | JUnit 5, AssertJ, plain objects | Surefire |
| Integration tests (`*IT`) | `@SpringBootTest` + `MockMvc` + real PostgreSQL | Failsafe |
| Frontend tests (`*.test.ts(x)`) | Vitest, Testing Library, user-event, jsdom | `npm run test` |
| Browser end-to-end tests (`e2e/*.spec.ts`) | Playwright, Chromium | `npm run test:e2e` |

- Integration tests never use an in-memory database substitute; the SQL relies on PostgreSQL
  features (recursive CTEs, advisory locks, trigram indexes, partial unique indexes).
- `TestDatabase` starts one PostgreSQL instance per JVM, either a Testcontainers container
  (`postgres:18-alpine`) or embedded PostgreSQL binaries, selected by `CLOUDVAULT_TEST_DB`
  (`auto` | `testcontainers` | `embedded`). See
  [ADR-004](DECISIONS.md#adr-004--integration-tests-run-against-real-postgresql).
- All integration tests share the same database and truncate it before each test.
- Tests that need object storage extend `AbstractStorageIntegrationTest`. `TestStorage` starts one
  S3Mock container (`adobe/s3mock:5.2.3`, overridable with `-Dcloudvault.test.s3-image`) per JVM;
  when Docker is unavailable those tests are skipped with a clear assumption message instead of
  failing, so `mvn verify` still works without Docker.
- Tests that need Redis extend `AbstractRedisIntegrationTest`, or
  `AbstractStorageRedisIntegrationTest` when they also need object storage. `TestRedis` starts
  one `redis:7.2.17-alpine3.22` container per JVM (overridable with
  `-Dcloudvault.test.redis-image`), used on database 1 and flushed before each test; without
  Docker those tests are skipped with an assumption message.
- `RedisOutageIT` points the application at a closed port and asserts the degraded behaviour of
  all three features, and the readiness probe stays `UP`.
- Authorisation is tested from the outside: every test uses HTTP requests with real tokens, and
  cross-user access must produce `404`.
- Sharing has its own permission-matrix suite (`SharePermissionMatrixIT`): owner, folder `VIEW`,
  folder `DOWNLOAD`, file `DOWNLOAD`, stranger, and users whose share was revoked, expired or
  points at a deleted item, each against listing, download, search, "shared with me" and every
  mutation. `LinkShareIT` proves that every dead link looks the same and that a token is not a
  credential.
- Phase 8 has four suites: `VersionIT` (a second upload becomes version 2 and moves the pointer, a
  version cannot be rewritten even by SQL, history pagination and cursors, a recipient may read but
  not restore), `TrashIT` (bin listing, restore of a file and of a subtree, name collisions, the bin
  is private, shares pause and resume, quota is unchanged by delete and restore), `RetentionIT`
  (nothing is purged inside the window, a purge removes rows, objects, shares and quota, uploads
  that target a purged folder end, a restore that committed first wins, a failed item is retried)
  and `QuotaInvariantIT` (after every operation `used_bytes` equals the sum of the stored version
  sizes).
- Phase 9 has nine suites: `JobQueueIT` is the worker gate (a job is handed to exactly one
  worker, two workers polling at once never get the same job, a lease that expires lets another
  worker take over while the first can no longer change the job, a failed run is retried after a
  backoff and then fails for good, a job that was running when the process died is run again,
  periodic jobs are deduplicated, finished jobs are pruned); `StorageReconciliationIT` (the store
  is a fake so that the age of an object can be chosen); `ChecksumExtractionIT`;
  `QuotaRepairIT`; `AuditRollupIT`; `PeriodicJobsIT` (the upload sweeper and the purge sweep run
  as jobs and every due job runs once per poll); `SchedulingConfigIT` and `SchedulingEnabledIT`
  (with jobs disabled nothing is scheduled at all; with them enabled the eight fixed-delay tasks
  are registered, each waiting one interval before its first run); and the unit test
  `ContentTypesTest`.
- Each test class that overrides properties gets its own application context, and Spring keeps
  every context alive for the whole run. The `test` profile therefore caps the connection pool at
  3 per context (`spring.datasource.hikari.maximum-pool-size`) and the container is started with
  `max_connections=200`, so the suite cannot exhaust the server's connections.

- The frontend tests replace the network, not the client: `src/test/fakeApi.ts` implements the
  API in memory (register, sign-in, refresh with a rotating cookie, sign-out, `/api/v1/me`, folder
  and file listing with cursors, folder and file changes, download URLs, upload sessions and
  parts, problem documents with the real status codes) and the real API client, session handling,
  router, pages and upload manager run against it. The client tests cover the token being
  attached, one refresh for a burst of rejected requests, the retry keeping the body, the
  cross-tab lock, and the session ending when the cookie is rejected.
- The browser end-to-end tests do not replace anything: Playwright drives Chromium against the
  running backend. One test uploads a file of several parts, reloads the page while a part is in
  flight, chooses the file again, checks that only the missing parts are sent, and downloads the
  file to compare its bytes; a second walks the folder, rename, move and delete dialogs. An
  uncaught exception in the page fails the test. Each test registers its own account, so the
  suite needs nothing but an empty database. A part is held in flight with request interception,
  so the reload cuts the upload at a known point whatever the speed of the machine.

## 17. Continuous integration

`.github/workflows/ci.yml` runs on every push and pull request:

- Java 21 (Temurin), Maven cache, `mvn verify`.
- A two-leg matrix (`testcontainers`, `embedded`) so both database modes stay working.
- The outcome is published as a check run (`backend-test-report (<mode>)`) containing test totals,
  failing tests, the application-side error records behind any `500`, and Maven error lines;
  Surefire/Failsafe reports are also uploaded as artifacts.
- A `Frontend` job runs on Node 22: `npm ci`, then `check:api` (the generated client types match
  `openapi/cloudvault-v1.json`), `lint`, `typecheck`, `test` and `build`.
- An `End-to-end` job starts PostgreSQL, Redis and S3Mock with `infra/docker-compose.yml`, runs
  the backend in the `dev` profile (`mvn spring-boot:run`), installs Chromium and runs
  `npm run test:e2e`; the Playwright report is uploaded as an artifact.
- `OpenApiDocumentIT` exports the document the API serves and fails when the committed copy
  differs; a stale copy is attached to the backend test report.

## 18. Frontend

The SPA in `frontend/` is a React 19 + TypeScript application built by Vite (ADR-012). It talks
to the API with a typed client generated from the committed OpenAPI document and keeps the access
token in memory (ADR-013).

### Structure

```text
frontend/src/
  api/              schema.d.ts (generated), client.ts, problem.ts
  app/              router.tsx, App.tsx, layout/, useDocumentTitle.ts, format.ts, signOutHooks.ts
  components/       TextField, Button, Alert, Spinner, StorageUsage, Dialog, SelectField
  features/activity/ ActivityPage, activityApi, queries, describe
  features/auth/    AuthProvider, authContext, authApi, RequireAuth, GuestOnly, SignInPage,
                    RegisterPage, validation, formErrors, redirect
  features/drive/   DrivePage, FolderTree, Breadcrumbs, ItemList, ItemDialogs, driveApi, queries,
                    entries, trail, useTrail, sort, validation, download
  features/sharing/ ShareDialog, LinkPage, LinkItemList, shareApi, queries, labels, shareStatus
  features/uploads/ uploadManager, uploadApi, uploadContext, UploadProvider, UploadPanel
  features/versions/ VersionsDialog, versionsApi, queries
  pages/            NotFoundPage, RouteErrorPage, ServiceUnavailablePage
  test/             setup.ts, fakeApi.ts, seed.ts, render.tsx
  styles/           index.css
e2e/                Playwright end-to-end tests
playwright.config.ts
```

### Typed client

- `openapi/cloudvault-v1.json` is the document exported from the running API. `npm run gen:api`
  generates `src/api/schema.d.ts` from it; CI runs `npm run check:api`.
- `createApiClient()` returns two `openapi-fetch` clients over those types: `auth` for register,
  sign-in, refresh and sign-out, and `api` for everything that needs the access token.
- `request()` returns the body of a call or throws an `ApiError`; `requestNoContent()` is used for
  the endpoints that answer with no content. Any 2xx status is a success.
- `send()` sends a body with `XMLHttpRequest` and reports how much of it has been sent, which
  `fetch` cannot do; `sendAuthorized()` adds the access token and, on a `401`, renews it once and
  sends the body again.
- An `ApiError` carries the problem document's `code`, message, `requestId` and field errors. A
  response that is not a problem document, and a request that never reached the server, get a
  client-side code (`server_unavailable`, `network_error`, …).

### Session

- The access token is a variable in the client. On load `AuthProvider` exchanges the `cv_refresh`
  cookie for a token and loads `/api/v1/me`; the states are `loading`, `authenticated`,
  `anonymous` and `unavailable` (the server could not be reached).
- A `401` on a request that carried a token triggers one refresh — shared by the requests that
  are waiting and serialised across tabs with a Web Locks lock — and one retry of the request.
- When the refresh cookie is rejected the session ends: the token is dropped, the TanStack Query
  cache is cleared and `RequireAuth` sends the user to `/sign-in?redirect=…` with a notice.
- Sign-out calls `POST /api/v1/auth/logout` first; a failure other than `401` leaves the session
  in place and shows the error.

### Routes and layout

| Path | Guard | Page |
|---|---|---|
| `/` | — | redirects to `/drive` |
| `/sign-in`, `/register` | `GuestOnly` (signed-in users go to `/drive`) | `SignInPage`, `RegisterPage` in `AuthLayout` |
| `/drive` | `RequireAuth` | `DrivePage` (the drive root) in `AppLayout` |
| `/drive/root` | `RequireAuth` | redirects to `/drive` |
| `/drive/:folderId` | `RequireAuth` | `DrivePage` (one folder) in `AppLayout` |
| `/activity` | `RequireAuth` | `ActivityPage` in `AppLayout` |
| `/s/:token` | — | `LinkPage`, outside `AppLayout` and both guards: the token in the address is what opens it |
| anything else | — | `NotFoundPage` |

`AppLayout` has the brand, the navigation, the storage meter and the account with sign-out, a skip
link to `#main` and a `<main>` landmark. A route that fails to render shows `RouteErrorPage`.
The upload provider and the upload panel sit inside `<main>`, beside the page, so an upload keeps
running while the user moves from folder to folder.

### Drive

- The sort and its order are search parameters (`sort`, `order`); the default (`name`, `asc`) is
  left out of the address. A folder listing is one infinite query per folder and order
  (`['folder', id, sort, order]`) over the API's cursor pages, and "Load more" fetches the next
  page. Every change and every finished upload invalidates all folder queries, so what is shown
  is read again from the server.
- The folder tree lists one level at a time, because the API lists the children of one folder, and
  opens the folders on the path to the folder being shown. That path (the breadcrumbs) is rebuilt
  from each folder's `parentId` and remembered in `sessionStorage`; a folder opened without that
  history shows the root and itself.
- Rename, move and delete are native `<dialog>` forms, so the browser supplies the focus trap and
  the top layer. The move dialog is the folder tree in select mode; the item itself and the
  folder it is already in cannot be chosen, and a subfolder that is only listed once its parent is
  opened is refused by the API (`folder.invalid_move`). The API's messages are shown as they are,
  with the request id.
- A download calls `GET /api/v1/files/{id}/download` and gives the URL it returns to the browser
  through a temporary `<a download>`; the API authorises first and the URL is short-lived.

### Sharing

- The share dialog opens from a file or a folder row. It lists the caller's own shares for the
  item — active, expired and revoked, each with its permission, expiry and status — and adds one
  for a recipient's address or as a link, with a permission (`VIEW` or `DOWNLOAD`) and an expiry
  (the server's default, or 1, 7, 30, 90 or 365 days from now). Every change is read back from
  the server; a refusal is shown with the server's message and request id, next to the field it
  names when there is one.
- A link's token is in the response to `POST /api/v1/shares` and nowhere else. The dialog shows
  the URL once, in a read-only field, and copies it with the Clipboard API; where that is not
  available it selects the text so that it can be copied by hand. Nothing is written to storage.
- `/s/:token` is the page a link opens, and it needs no account. It calls the four `/{token}`
  endpoints with `client.auth`, the client that never attaches an access token, so a link token is
  never sent as a credential. It shows who shared the item and what the link allows. A file link
  with `DOWNLOAD` has a download button; a folder link lists the folder's children, which can be
  downloaded but not opened.
- Every way a link can be dead — unknown, revoked, expired, malformed, or to an item that was
  deleted — is the same `404 share.not_found`, and the page shows one message for all of them. A
  request that did not reach the server is shown as a failure to open the link, with a way to try
  again.
- `index.html` asks robots not to index the app and sets the referrer policy to `no-referrer`,
  because a link carries its token in the address. The API sends no `Referrer-Policy` header.
- The frontend does not call `GET /api/v1/shares/received`. A share with a named recipient is
  reachable by that recipient through the API, not through a page of this app.

### Versions

- The version dialog opens from a file row and lists the file's versions newest first, with the
  size, the content type, the time and the start of the checksum; the version a download returns
  is marked, and the others have a restore action. Restoring only moves the file's pointer, so
  the list is read again afterwards and the number marked as current can move backwards.
- "Upload new version" hands a file to the upload manager as a version of the file that is open:
  the session is created with `fileId` and no folder, the file keeps its name and place, and the
  panel says which file the upload is a new version of. An unfinished version is remembered
  across a refresh like any other upload.
- The dialog is the owner's. The API lets a recipient read the history of a shared file, but
  restoring and uploading are owner-only, and the app has no page for a recipient.

### Activity

- `/activity` lists the caller's own audit events, newest first, one page at a time. Each event is
  turned into a sentence from its action and metadata; a field that is missing or of an unexpected
  kind makes the sentence plainer, and an action this version of the app does not know is shown as
  the server sent it.

### Uploads

- `UploadManager` owns the uploads of the signed-in user: one file and one part at a time, through
  `PUT /api/v1/uploads/{id}/parts/{n}` with `XMLHttpRequest`, which is the only browser API that
  reports how much of a body has been sent.
- The server's session is the source of truth. Before continuing, the session is read and only the
  parts it does not hold are sent; a session the server no longer has is reported and started
  again; a session that is `FINALIZING` is completed without the file. The chunk size is the
  server's.
- Unfinished uploads are kept in `localStorage` under `cloudvault.uploads.<userId>`: the session
  id and the file's name, size and folder — never its bytes, which a reload takes away. After a
  reload the upload is paused until the user chooses the same file again.
- Pause abandons the part being sent and the server keeps what it received; cancel removes the
  upload and aborts the session, which releases the quota it reserved; sign-out pauses everything.
  A file the server finished assembling after the upload was cancelled is still listed.

### Accessibility

Every field has a label and, when it has a hint or an error, an `aria-describedby`; a rejected
field is `aria-invalid`. Errors are announced with `role="alert"`, other outcomes through the
native status region `<output>`. The storage usage is a `<meter>` with `aria-valuetext`. The skip
link is the first focusable element and moves focus to the `<main>` landmark, which is not in the
tab order and is the only element whose focus outline is removed; everything else shows a
`:focus-visible` outline. The spinner is slowed to one rotation every 2.4 s under
`prefers-reduced-motion`. Each page sets the document title.

### Development

`npm run dev` serves the app on <http://localhost:5173> and proxies `/api` to
`http://localhost:8080` (`CLOUDVAULT_DEV_API_TARGET`); the backend's `dev` profile allows the
origin `http://localhost:5173`. `CLOUDVAULT_DEV_ALLOWED_HOSTS` adds hostnames the dev server
answers to, and `VITE_API_BASE_URL` points a production build at an API on another origin.

`npm run test:e2e` runs the Playwright suite. It needs the backend and its infrastructure
(`docker compose -f infra/docker-compose.yml up -d`, then `mvn spring-boot:run` in `backend/`);
Playwright starts the dev server itself and reuses one that is already running. Install the
browser once with `npx playwright install chromium`. `E2E_PORT` and `E2E_BASE_URL` move the
frontend; `E2E_FILE_SIZE` sets the size of the upload the resume test interrupts.

## 19. What comes next

| Phase | Adds |
|---|---|
| 13–14 | Hardening, then deployment, demo data and runbooks |
