# Architecture Decision Records

An ADR is required for any decision that changes a public contract (API, schema, interfaces) or
the architecture. Format: context, decision, alternatives, consequences, date. The next agent
follows the latest **Accepted** ADR, not a stale prompt.

| ID | Title | Status | Date |
|---|---|---|---|
| ADR-001 | Authentication transport: bearer access token + HttpOnly refresh cookie | Accepted | 2026-12-06 |
| ADR-002 | Folder semantics and root addressing | Accepted | 2026-12-06 |
| ADR-003 | API conventions: errors, pagination, strict JSON | Accepted | 2026-12-06 |
| ADR-004 | Integration tests run against real PostgreSQL | Accepted | 2026-12-06 |
| ADR-005 | Audit events from Phase 2/3 onwards | Accepted | 2026-12-06 |
| ADR-006 | Object storage: S3 API adapter, S3Mock as the local store | Accepted | 2026-12-06 |
| ADR-007 | Upload protocol: finalize-then-commit with quota reservations | Accepted | 2026-12-06 |
| ADR-008 | Redis is disposable: generation-keyed listing cache, fail-open rate limiting | Accepted | 2026-12-06 |
| ADR-009 | Share policy: read-only shares, hashed link tokens, live authorization | Accepted | 2026-12-06 |
| ADR-010 | Versions, recycle bin and what counts toward quota | Accepted | 2026-12-06 |
| ADR-011 | Durable background jobs: a PostgreSQL queue with leases and a fencing token | Accepted | 2026-12-06 |
| ADR-012 | Frontend foundation: React SPA with a typed client generated from the committed OpenAPI document | Accepted | 2026-12-12 |
| ADR-013 | Session renewal in the browser: in-memory access token, one refresh at a time across tabs | Accepted | 2026-12-12 |

### Decisions still open (record when the phase starts)

The decisions on direct multipart (ADR-007), quota policy (ADR-007, ADR-010), Redis outage
behaviour (ADR-008), share policy (ADR-009) and the recycle-bin window (ADR-010) are recorded.

| Topic | Needed by | Prompt |
|---|---|---|
| An `EDIT` share level: a recipient uploads a version | undecided | ADR-010 keeps shares read-only |

---

## ADR-001 — Authentication transport: bearer access token + HttpOnly refresh cookie

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 2

### Context

The blueprint requires a decision between a secure HttpOnly cookie session and a bearer access
token with a refresh token, with CSRF/XSS trade-offs documented. The client is a separate React
SPA; the blueprint also says not to keep long-lived secrets in `localStorage`.

### Decision

- Short-lived signed JWT access token (HS256, 15 minutes) returned in the response body and sent
  as `Authorization: Bearer`. The SPA keeps it in memory only.
- Opaque 256-bit refresh token in an `HttpOnly`, `SameSite=Lax` cookie (`Secure` in production)
  scoped to `/api/v1/auth`; only its SHA-256 hash is persisted (`auth_sessions`).
- Refresh rotates the token and detects reuse by revoking the whole session family.
- **Contract addition:** `POST /api/v1/auth/refresh`.
- Spring Security is configured as a stateless OAuth2 resource server; CSRF protection is disabled.

### Alternatives considered

- **Cookie session for every request.** Simplest, and immediately revocable, but requires CSRF
  tokens on every mutation, makes non-browser clients awkward, and puts a session lookup in front
  of every request.
- **JWT in `localStorage`.** No CSRF concern, but an XSS bug exposes a long-lived credential; the
  blueprint explicitly discourages it.
- **Opaque access token in a header + refresh cookie.** Same transport properties, but adds a
  database lookup for every request without giving the stateless verification a JWT provides.

### Consequences

- XSS can steal the in-memory access token but not the refresh token; the blast radius is bounded
  by the 15-minute lifetime.
- CSRF does not apply to header-authenticated calls. The two cookie-bearing endpoints are
  `POST`-only, use `SameSite=Lax`, and are covered by the CORS allowlist: a cross-site attacker
  cannot read the rotated access token (CORS) and cannot send the cookie at all (`SameSite`).
  A deployment that needs `SameSite=None` (API on a different registrable domain) must re-review
  this.
- The access token cannot be revoked individually; logout revokes the refresh family and the
  access token expires within 15 minutes. Per-request user lookup means suspension is immediate.
- The signing key must be at least 32 bytes and is required in production; rotating it invalidates
  all access tokens (sessions survive and can mint new ones).

---

## ADR-002 — Folder semantics and root addressing

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 3

### Context

The blueprint asks for a decision on folder semantics: cycles, move/delete behaviour and recursive
rules. The initial API only lists `GET /api/v1/folders/{id}/children`, which leaves the root
unaddressable.

### Decision

- **Virtual root.** The root is not a row. `parent_id IS NULL` / `folder_id IS NULL` mean "the
  user's root". The API exposes it as the literal path segment `root`
  (`GET /api/v1/folders/root/children`); DTOs use `id: null` and the name `My Drive`.
- **Names.** Trimmed, NFC-normalised, 1–255 characters, no `/`, `\`, control characters, and not
  only dots. A lower-cased `normalized_name` drives uniqueness and ordering.
- **Uniqueness.** Folder names are unique per owner and parent, case-insensitively, among
  non-deleted rows (two partial unique indexes). File names may repeat.
- **No cycles.** A folder cannot be moved into itself or a descendant. The check runs while
  holding a per-owner transaction-scoped advisory lock (`pg_advisory_xact_lock`), which also
  serialises structural changes and removes the A→B / B→A race.
- **Delete.** Soft delete; deleting a folder deletes its entire subtree (folders and files) in one
  statement. Deleted rows keep their names but are excluded from uniqueness, listings and search.
- **Restore** is Phase 8 (recycle bin) and must handle a name that was reused after deletion.

### Alternatives considered

- **Materialised root folder per user.** Uniform ids and breadcrumbs, but adds a row at
  registration, plus rules to protect the root from rename/move/delete and sharing.
- **Full path materialisation** (e.g. a `path` column). Cheap subtree queries, but every ancestor
  rename rewrites descendants and concurrent moves need locking anyway.
- **Uniqueness including deleted rows.** Simpler index, but blocks re-using a name after deleting
  the original and complicates restore.

### Consequences

- The API has one additional route (`/folders/root/children`); no existing route changes.
- Recursive CTE statements are used for subtree delete, ancestor breadcrumbs and cycle detection.
  PostgreSQL is a hard requirement.
- No maximum depth is enforced yet; it is a Phase 13 hardening item.

---

## ADR-003 — API conventions: errors, pagination, strict JSON

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 1–3

### Context

Frontend and backend work may run in parallel, so the wire conventions must be fixed up front.

### Decision

- **Errors:** RFC 9457 problem documents (`application/problem+json`) with `code`, `requestId`,
  `timestamp` and, for validation failures, `errors: [{field, message}]`. Every response carries
  `X-Request-Id`; a well-formed client-supplied id is echoed.
- **Not found vs forbidden:** resources the caller does not own return `404`, never `403`, so ids
  cannot be enumerated.
- **Pagination:** opaque Base64URL keyset cursors with `limit` (default 50, max 200); a cursor is
  bound to its listing (scope, sort, order) and rejected elsewhere.
- **Sorting:** `sort=name|createdAt`, `order=asc|desc`; folders always precede files.
- **PATCH semantics:** an omitted field means "unchanged"; an explicit `null` for `parentId` /
  `folderId` means "move to the root".
- **Strict JSON:** unknown request fields are rejected with `400 invalid_json` rather than ignored.

### Alternatives considered

- Offset pagination — simple but drifts when rows are inserted or deleted mid-scan and is slow on
  large offsets.
- A bespoke `{ error: { code, message } }` envelope — familiar, but not a standard; problem
  documents are already understood by tooling and OpenAPI.
- Permissive JSON — tolerant of typos, but a misspelled field in a PATCH would silently do
  nothing.

### Consequences

- Clients must send the exact field names and must treat `null` in PATCH bodies as meaningful.
- Listings are stable under concurrent inserts and deletes as long as the sort key does not
  change for a given row.

---

## ADR-004 — Integration tests run against real PostgreSQL

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 1

### Context

The quality gates ask for Testcontainers "where practical". The schema uses recursive CTEs,
advisory locks, trigram indexes and partial unique indexes, so an in-memory substitute would not
exercise the real behaviour. Some agent sandboxes and CI images do not have Docker.

### Decision

- Integration tests always run against a real PostgreSQL server.
- `CLOUDVAULT_TEST_DB` selects how it is started: `testcontainers` (Docker, `postgres:18-alpine`),
  `embedded` (PostgreSQL binaries started directly, no Docker), or `auto` (container when Docker is
  available, otherwise embedded).
- One instance per JVM, shared by all test classes; each test truncates the database first.
- CI runs both explicit modes as a matrix so neither path can rot.

### Alternatives considered

- **Testcontainers only.** Faithful to production images but unusable without Docker; a failed
  Docker daemon would look like a test failure.
- **H2 / HSQLDB in PostgreSQL mode.** Fast and dependency-free, but does not support the SQL this
  schema relies on; it would give false confidence.
- **A developer-managed PostgreSQL.** No extra dependencies, but not reproducible.

### Consequences

- Tests are slower than in-memory ones (a few seconds of start-up per JVM) but validate the real
  database behaviour, including constraints.
- The embedded mode must not run as root and needs the PostgreSQL binaries artifact
  (`embedded-postgres-binaries-bom`), which is a test-scope dependency only.
- Two database majors are covered: 18 (both modes) with the container image pinned explicitly.

---

## ADR-005 — Audit events from Phase 2/3 onwards

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 2–3

### Context

The security invariants require auditing sharing and destructive actions. No phase in the
blueprint owns the audit module, so the first destructive endpoints (Phase 3) could have shipped
unaudited.

### Decision

- Introduce `audit_events` in `V2` (identity migration) and an append-only `AuditService` that
  writes in the caller's transaction.
- Record authentication events from Phase 2 and all drive mutations from Phase 3.
- Implement the contract endpoint `GET /api/v1/activity` in Phase 3 (own events, newest first,
  cursor-paginated). No new contract is introduced.

### Alternatives considered

- **Defer audit to hardening (Phase 13).** Keeps early phases smaller, but leaves deletions and
  moves untraceable for most of the build and makes retrofitting harder.
- **Audit only destructive actions.** Smaller volume, but sign-in history is valuable for abuse
  detection and costs little.

### Consequences

- Every audited action and its event commit atomically; an action that rolls back leaves no
  event.
- Audit rows are written on the request path. Volume is low for metadata operations; Phase 13
  should revisit retention and archival.
- `actor_id` is nullable with `ON DELETE SET NULL` so that history survives account deletion.

---

## ADR-006 — Object storage: S3 API adapter, S3Mock as the local store

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 4

### Context

Phase 4 asks for a `StorageProvider` with MinIO running locally and S3-compatible deployment. Two
facts changed after the blueprint was written:

- MinIO withdrew `minio/minio` and `minio/mc` from Docker Hub on 2026-09-11 (the repositories now
  return 404), the quay.io copies require authentication, and the upstream repository is archived.
  CI and new developer machines can no longer pull a MinIO image.
- The blueprint's requirement is an object store behind an interface. Only the S3 protocol matters
  to the application; the product of the store is opaque.

### Decision

- `StorageProvider` is the only storage abstraction. Its implementation `S3StorageProvider` uses the
  **AWS SDK for Java v2** (`software.amazon.awssdk:s3`, pinned through the SDK BOM) and speaks plain
  S3, so AWS S3, a self-hosted MinIO build, or any other S3-compatible service is a configuration
  change (`cloudvault.storage.endpoint`, region, bucket, path-style).
- **Local development and integration tests use Adobe S3Mock** (`adobe/s3mock:5.2.3`), an S3
  emulator that implements the full multipart API and accepts presigned URLs. It replaces MinIO in
  `infra/docker-compose.yml` and in the test suite. This is a deviation from the blueprint's
  "MinIO locally" and is recorded here so it can be revisited.
- Object keys are random (`objects/<uuid>`); a file name never appears in a key.
- Presigned URLs are issued only by application code that has already authorised the caller, are
  scoped to one object and one action, and carry the configured short TTL.
- Credentials exist only in the `S3Client`/`S3Presigner` beans. A presigned URL contains the access
  key id (inherent to SigV4) but never the secret key.
- Bucket creation/verification runs at start-up. In `prod` a failure aborts start-up
  (`required-at-startup: true`); in `dev`/`test` it is logged so the rest of the application can run.
- Storage tests need Docker. Without it they are skipped with a clear assumption message instead of
  failing, so `mvn verify` still works on machines without Docker.

### Alternatives considered

- **Keep MinIO.** Impossible to pull anonymously; pinning an unavailable image would break CI and
  every new developer setup.
- **MinIO Java SDK instead of the AWS SDK.** Same protocol, but the AWS SDK's presigner and
  multipart model are the reference implementation the emulator is tested against, and the API has
  been stable across versions.
- **A filesystem-backed provider for tests.** Fast and Docker-free, but it would not exercise
  presigned URLs, multipart uploads or the real S3 error model, so the exit gate would be untested.
- **SeaweedFS or LocalStack as the local store.** Real S3-compatible servers, but larger and with
  more moving parts; S3Mock is purpose-built for exactly these tests and is also usable as the
  local development store.

### Consequences

- S3Mock does not validate presigned-URL signatures or expiry and does not implement bucket CORS.
  Tests assert the URL's scope and `X-Amz-Expires` instead of relying on the server to reject a
  stale URL. Browser-direct uploads in local development must be verified in Phase 11; the
  API-proxied part upload is the fallback.
- S3Mock keeps data in memory unless `COM_ADOBE_TESTING_S3MOCK_STORE_ROOT` is set, which the
  Compose file does.
- The storage tests add a container start to the integration suite and do not run on machines
  without Docker.
- Switching the local store again is a Compose/image change, not a code change.

---

## ADR-007 — Upload protocol: finalize-then-commit with quota reservations

**Status:** Accepted · **Date:** 2026-12-06 · **Phase:** 5

### Context

Phase 5 needs resumable multipart uploads in which quota is never exceeded, completion is
idempotent, the application never holds a whole file in memory, and a crash between object storage
and PostgreSQL leaves something that can be repaired rather than a reservation held forever.

### Decision

- **A file row is created only when an upload completes.** An upload in progress is an
  `upload_sessions` row, never a `files` row, so listings and search never show half-uploaded
  files and `files.state` keeps its Phase 3 meaning.
- **Quota is reserved, not spent, while an upload is in progress.** Creation reserves the declared
  size in the same transaction as the session row; abort, expiry and failure release it;
  completion turns it into `used_bytes`. Every change is one conditional `UPDATE`, and the database
  constraint `used_bytes + reserved_bytes <= quota_bytes` is the backstop.
- **Storage I/O happens outside database transactions.** A session is locked only to change its
  state. The durable `FINALIZING` state means "the object is being, or has been, assembled"; a later
  `complete` call, or the sweeper, finishes the job.
- **Parts are idempotent by session and part number.** Re-sending a part replaces it in the store
  and in `upload_parts` (`PRIMARY KEY (upload_session_id, part_number)`).
- **The application never buffers a whole file.** A part sent through the API is streamed in 8 KiB
  blocks to a temporary file that the store reads, with a hard limit of the expected part size;
  parts may also go straight to the store through a presigned URL.
- **Completion is idempotent.** A second `complete` returns the same file.
- **Failure policy.** A transient storage error leaves the session untouched (`503`, retry). A
  definitive failure — assembled size differs, declared SHA-256 does not match, the target folder is
  gone, nothing was assembled — ends the session as `FAILED`, releases the reservation and deletes
  the object. A mismatch that the client can fix (missing or wrong-sized parts) keeps the session
  `ACTIVE`.
- **Expiry is both lazy and scheduled.** Touching an expired session expires it
  (`410 upload.expired`); `UploadMaintenanceService` sweeps abandoned sessions every
  `sweep-interval` and finishes interrupted finalizations.
- **Duplicate file names stay allowed** (Phase 3 behaviour): an upload never overwrites an existing
  file. Uploading a new version of an existing file is Phase 8.

### Alternatives considered

- **Create the `files` row first, in `UPLOADING` state, and flip it to `ACTIVE` on completion.**
  Makes "my uploads" a listing query, but half-uploaded files leak into every listing and search,
  and a failed upload has to clean up a row users could already see.
- **Reserve quota in application memory or Redis.** The reservation is lost on restart, which is
  exactly when abandoned uploads need it most.
- **Assemble inside one database transaction.** Holds row locks for the length of a network call
  and leaves an ambiguous transaction after a crash; the two-phase approach with a durable
  intermediate state is recoverable.
- **Buffer each part in memory.** Simpler, but a 64 MiB part per concurrent request is not
  acceptable.

### Consequences

- A crash between assembly and the metadata commit leaves a `FINALIZING` session; the sweeper
  completes it, so the object is never orphaned silently.
- `upload_parts` records only parts streamed through the API. For direct uploads the store's
  `ListParts` is authoritative.
- Verifying a declared whole-file checksum costs one streamed read of the object at completion, and
  only when the client declared one.
- Deleting a file does not reduce `used_bytes` yet: soft-deleted items keep their bytes until the
  recycle bin and retention rules exist (Phase 8).


## ADR-008 — Redis is disposable: generation-keyed listing cache, fail-open rate limiting

**Status:** Accepted (2026-12-06, Phase 6)

### Context

PROJECT_SPEC §5 gives Redis key patterns: `cv:filemeta:{fileId}` for metadata, a worker lease
`cv:job:{jobId}:lease` with a fencing token, idempotency `cv:idem:{userId}:{key}`, Pub/Sub for
cache invalidation at-most-once, and no long-lived caching of authorisation decisions. Phase 6 has
to deliver a metadata cache, rate limiting and upload coordination, and the phase exit gate
requires documented, tested behaviour during a Redis outage.

The read-heavy paths are not single files: they are listing and search pages assembled from many
rows. The project also runs more than one backend instance in production (Phase 14), so an
in-memory cache or limiter would be wrong, and Pub/Sub invalidation is at-most-once.

### Decision

- **PostgreSQL stays authoritative; Redis is disposable.** No feature fails because Redis is
  unavailable, and no Redis key is the only copy of anything. Redis is excluded from the health
  endpoint (`management.health.redis.enabled: false`), so readiness never depends on it.
- **The listing cache is keyed by owner generation instead of `cv:filemeta:{fileId}`.** A page is
  cached under `cv:cache:listing:{ownerId}:{generation}:{hash(scope, sort, order, limit, cursor)}`.
  An owner's generation is bumped with `INCR cv:cache:gen:{ownerId}` after every folder or file
  mutation and every completed upload, which makes all of that owner's pages unreachable in one
  atomic step. The bump is deferred to after the transaction commits, and the generation is read
  before the query, so a reader cannot cache pre-commit data under the new generation. An owner
  without a counter is at generation 0, so the first bump is never a no-op.
- **Entries always expire.** Every page has a short TTL (30 s by default), which is the bound on
  staleness in the one case where a bump is lost: Redis failing at the moment a mutation commits.
- **Rate limiting fails open.** The counter is a fixed window incremented by one Lua script that
  also sets the expiry, keyed by scope, caller and window start. If Redis cannot be consulted the
  request is allowed and a sampled warning is logged. The limiter is abuse control, not an
  authorisation boundary. There is no in-memory fallback.
- **Upload coordination keys are hints.** `cv:upload:{sessionId}:coord` and
  `cv:upload:{sessionId}:progress` have a short TTL renewed on activity, are deleted when the
  session ends, and are reconstructed by the next activity. `GET /api/v1/uploads/{id}` omits the
  hint fields when they are missing.
- **Nothing about authorisation is cached.** Ownership is checked against PostgreSQL on every
  request, as before.

### Alternatives considered

- **Per-file cache with `DEL` on update (the literal spec key).** Correct for `GET /files/{id}`,
  which this phase does not add, but a listing page depends on many rows. Invalidating pages would
  need key scans or Pub/Sub, and a lost message leaves stale pages until the TTL.
- **Pub/Sub invalidation.** At-most-once by design, so every instance must still treat the TTL as
  the bound; it adds a second failure mode (a subscriber that stops) for no gain over a
  generation counter that every instance reads from Redis itself.
- **Fail closed for rate limiting.** A Redis outage would become a total API outage for a control
  that only limits abuse. Sign-in still requires the correct password, and the limiter is not what
  makes it safe.
- **Sliding window or token bucket.** Smoother at the boundary, but more state and more script
  complexity. A fixed window can admit up to twice the limit across a boundary, which is acceptable
  for abuse control at these limits.
- **Deferring invalidation to a background job.** Leaves a window in which every instance serves
  the old data; the generation bump is immediate and atomic.

### Consequences

- `cv:filemeta:{fileId}` is not used. File metadata is read from PostgreSQL on every request; if a
  per-file cache is needed later it must use the same generation scheme so one mechanism covers
  both.
- The worst case for stale listings is one TTL (30 s), and only when a mutation commits while Redis
  is unavailable. The outage test proves the more common case: with Redis unreachable, listings
  come from PostgreSQL and changes are visible at once.
- Keys of superseded generations are never deleted; they expire. A user who mutates constantly can
  hold a few generations' worth of pages for at most the TTL.
- A caller can send up to twice the configured limit in a burst across a window boundary. Limits
  are per user for authenticated calls and per remote address for anonymous ones; forwarded
  headers are not trusted until the deployment is configured for it (Phase 14).
- Every rate-limited response exposes the limit and the remaining budget, which helps legitimate
  clients back off and gives an attacker the same information. Acceptable at these limits.
- There is no account lockout. The `auth` scope (30 requests/min per remote address) is the only
  brute-force throttle, and it fails open while Redis is down. Lockout or progressive delay belongs
  in Phase 13 (hardening).
- Phase 9 must follow the same rules for `cv:job:{jobId}:lease`: the job row in PostgreSQL is
  authoritative, the lease is short-lived and carries a fencing token, and losing it only costs
  throughput.

## ADR-009 — Share policy: read-only shares, hashed link tokens, live authorization

**Status:** Accepted (2026-12-06, Phase 7)

### Context

PROJECT_SPEC §3 defines `Share` (resource type and id, creator, optional recipient e-mail, optional
token hash, permission, expiry, revocation), §4 requires that every file or folder operation
verifies ownership or an explicit share permission server-side, and §5 forbids caching
authorisation decisions for long periods. §15 asks for an ADR on share policy: link token entropy,
permission levels, expiration defaults and download limits. §6 lists three share endpoints
(`POST /api/v1/shares`, `GET /api/v1/shares/{token}`, `DELETE /api/v1/shares/{id}`), and the
frontend needs a share dialog and a way to see what other people shared.

The existing endpoints answer "not found" for anything the caller does not own. Phase 7 has to
open exactly the read paths a share grants, and no others, and it must do so on a system where
listing pages are cached (ADR-008).

### Decision

- **Two kinds of share, one row.** A share with a user stores the normalised recipient e-mail; a
  link share stores only the SHA-256 of its token. A database constraint enforces that exactly one
  of the two is present. The recipient does not need an account yet: the share becomes usable when
  somebody registers with that address.
- **Link tokens are 256 random bits** from `SecureRandom`, Base64URL without padding (43
  characters). The raw token is returned once, in the create response, and never stored, logged or
  audited; `RequestIdFilter` and the exception handler redact the token segment of the path.
- **Two read-only permission levels.** `VIEW` covers the item's metadata and, for a folder, listing
  what is inside it. `DOWNLOAD` adds fetching the content. No level grants a mutation: renaming,
  moving, deleting, uploading into, sharing and revoking stay owner-only, and a recipient who has
  no grant at all still gets `404 not_found` so ids cannot be probed. A `VIEW` recipient who tries
  to download gets `403 share.download_not_allowed`.
- **A folder share covers the folder and everything below it, live.** There is no snapshot and no
  copied ACL: access is computed from the current tree on every request, so a file moved into a
  shared folder becomes reachable, one moved out stops being reachable, and deleting the folder
  ends the share. Revoking a share ends it at once.
- **Expiry.** A share with a user never expires unless an expiry is given. A link expires after
  `cloudvault.share.default-link-ttl` (7 days) unless an expiry is given. No share may live longer
  than `cloudvault.share.max-ttl` (365 days), and an expiry in the past is rejected.
- **Revocation is a timestamp, not a delete.** `DELETE /api/v1/shares/{id}` sets `revoked_at`; the
  creator may revoke twice without error and the audit log records one event. Only the creator can
  revoke; anyone else gets `404`.
- **Link endpoints are public; everything else under `/api/v1/shares` is not.** `GET
  /api/v1/shares/{token}` and the paths below it need no access token, because the token is the
  credential. Unknown, malformed, revoked and expired tokens, and tokens whose item is deleted, all
  answer `404 share.not_found` with the same body. Anonymous calls to these paths are rate limited
  by remote address under a dedicated `share-link` policy.
- **Authorisation is evaluated per request and never cached.** A folder listing or a search result
  that can include shared items is read from PostgreSQL every time; only listings of the caller's
  own drive stay cached. This amends ADR-008: search results are no longer cached.
- **Endpoints beyond the spec's three.** `GET /api/v1/shares?resourceType=&resourceId=` (the shares
  the caller created for one item, for the share dialog), `GET /api/v1/shares/received` ("shared
  with me"), `GET /api/v1/shares/{token}/children`, `GET /api/v1/shares/{token}/download` and
  `GET /api/v1/shares/{token}/files/{fileId}/download` (the folder-link case).
- **Download limits:** none beyond rate limits in this phase.

### Alternatives considered

- **Public links that require sign-in.** Safer against a leaked link, but a link that only works
  for existing users is not a link; the product journey is "share through a revocable, expiring
  link".
- **An `EDIT` level** (rename, replace content, upload into a shared folder). It needs a decision
  on who owns a replacement version, what happens to quota, and what a recipient may delete;
  Phase 8 introduces versions and can add it with its own ADR. Read-only shares keep the security
  argument small: a share can only ever disclose.
- **Snapshotting the subtree into share rows** (one row per descendant). Copies permissions that
  then drift from the tree, and every move or delete has to rewrite them.
- **Caching the "may this user see this item" answer in Redis** for a few seconds. The spec forbids
  long-lived caching of authorisation and a revocation has to take effect immediately; the
  database query is cheap and indexed.
- **Keeping search cached and adding shares to it lazily.** A revoked share would keep leaking an
  item's name for up to the TTL. Losing the search cache costs one indexed query per search.
- **Slow KDF for link tokens.** Tokens are 256 random bits, not passwords; SHA-256 is enough to
  make a leaked database useless for opening links.
- **A download counter per link.** Useful for abuse detection, but it needs storage that survives
  restarts and a policy for what happens at the limit; deferred to Phase 13.

### Consequences

- A share never lets a recipient change or re-share the owner's data, which keeps the permission
  matrix small enough to test exhaustively (`SharePermissionMatrixIT`).
- Link tokens are bearer capabilities: anyone who obtains one has the permission it carries until
  it expires or is revoked. They travel in URLs, so the redaction in the logs matters, and referrer
  headers are a residual leak path the frontend must avoid (Phase 12).
- `cv:filemeta`-style caching of file metadata is still not used; `GET /api/v1/files/{id}` does not
  exist yet. When it does, it must not be served from a cache that outlives a revocation.
- Search is no longer cached. Listing pages of the caller's own drive are unaffected.
- Shares on a soft-deleted item stay in the table and become usable again if the item is restored
  from the recycle bin in Phase 8. That is the intended behaviour, but Phase 8 must decide what
  happens to shares on an item that is purged for good (the row has no foreign key to clean it up).
- An expiry is checked against the server clock; a link created just before an expiry boundary can
  be rejected as expired by the time it is opened. Clients should treat `share.not_found` as final.

## ADR-010 — Versions, recycle bin and what counts toward quota

**Status:** Accepted (2026-12-06, Phase 8)

### Context

PROJECT_SPEC §3 defines `FileVersion` (file id, version number, unique object key, size, checksum,
content type, created at; unique per file and version number). §4 requires staged deletion — "mark
metadata deleted, then asynchronously remove objects after retention/undo policy". §6 lists
`GET /api/v1/files/{id}/versions` and `POST /api/v1/files/{id}/versions/{versionId}/restore`. §10
makes "immutable version objects, restore, soft delete/retention" the scope of Phase 8, with the exit
gate "restore test and quota accounting invariant". §15 asks for decisions on quota policy ("count
current versions only or all retained versions") and on object deletion and retention ("immediate
vs recycle-bin retention; orphan cleanup grace period").

Until now every completed upload created a new file with version 1, a soft-deleted item was
invisible forever (no restore, no purge), and `used_bytes` only ever grew. ADR-009 left two
questions for this phase: what happens to shares when an item is restored, and what happens to them
when it is purged.

### Decision

**Versions**

- A new version is uploaded through the existing upload pipeline: `POST /api/v1/uploads` accepts an
  optional `fileId`. With `fileId` the session targets that file — owned by the caller, not deleted
  — instead of a folder. `folderId` must then be omitted and `fileName` is optional and ignored,
  because a new version never renames or moves the file. Reservation, parts, completion and
  idempotency are unchanged.
- Completion writes one new `file_versions` row with `version_number = max + 1` and moves
  `files.current_version_id` to it, under the per-owner tree lock the commit already takes. The
  unique `(file_id, version_number)` index is the backstop.
- A version row is immutable: it is inserted once and removed only together with its file. A
  database trigger rejects `UPDATE` on `file_versions`, so the invariant does not depend on
  application code.
- Restoring a version moves the pointer back. It does not copy the object and does not create a new
  version number, so history stays the list of versions that were uploaded and the current version
  number may move backwards. Restoring the version that is already current is a no-op.
- `GET /api/v1/files/{id}/versions` is readable by the owner and by anyone who holds an active
  share on the file or on a folder above it; it is keyset-paginated, newest first. Restore is
  owner-only; anybody else gets `404`.

**Recycle bin**

- `DELETE /api/v1/files/{id}` and `DELETE /api/v1/folders/{id}` keep their meaning: the item moves
  to the recycle bin. It stays there for `cloudvault.retention.trash-ttl` (30 days by default) and
  is then purged by a scheduled sweep every `cloudvault.retention.sweep-interval` (1 hour by
  default).
- `GET /api/v1/trash` lists what the caller deleted, newest first. An item is listed only when the
  folder containing it is not itself in the bin, so a deleted folder appears once rather than once
  per descendant. Each entry carries `purgeAt`.
- `POST /api/v1/files/{id}/restore` and `POST /api/v1/folders/{id}/restore` are owner-only.
  Restoring a folder restores its whole subtree. A restore fails with `409 restore.parent_deleted`
  when the containing folder is in the bin, and with `409 folder.name.duplicate` when a live
  sibling has taken the folder's name. Restoring something that is not in the caller's bin is
  `404`, like every other "not yours, not there" answer.
- Two folders inside one subtree can only collide when both were deleted, one after the other, with
  the same name. The first one restored wins and the other stays in the bin, where it can be
  restored once the first has been renamed; the alternative, failing the whole restore, would
  leave the parent unrestorable and its children unreachable.
- Purge deletes the rows in one transaction per item and removes the objects afterwards, best
  effort. Metadata goes first on purpose: a failed object deletion leaves an orphan that the
  Phase 9 reconciliation job can reclaim, whereas a row without its object would be a broken file.
  An item whose transaction fails is skipped and retried on the next run.
- Purging an item removes its share rows. It also ends the uploads that pointed at it: a session
  that still holds a reservation is expired and its reservation released, the completed session that
  created the item is deleted (its row would keep the file from going), and a session that had
  already ended is only detached from the item. Foreign keys are why none of the three can be left
  pointing at a row that is gone.
- There is no "empty the bin now" endpoint and no way to delete a single version in this phase.

**Shares** — A share on a soft-deleted item is inactive, as since Phase 7. Restoring the item makes
its still-active shares work again, because authorisation is computed from the current rows; a
share that was revoked or has expired stays dead. Purging the item deletes its shares.

**Quota**

- `used_bytes` counts every version of every file the user still has, including files in the
  recycle bin: `used_bytes = Σ file_versions.size_bytes` over the user's files. Reservations are
  unchanged. The invariant is stated once and checked by a test that runs the whole sequence of
  operations and compares the counters with the rows.
- Therefore uploading a version adds its size, restoring an older version changes nothing, moving
  an item to the bin or back changes nothing, and purge subtracts the sizes of the versions it
  removes. The invariant is one equality that a test checks after every operation.
- Deleting a file does not free quota; the bytes are released when the retention window ends.

### Alternatives considered

- **Count only the current version of live files.** A delete would free space at once, which looks
  generous, but every delete, restore, version upload and version restore would have to adjust
  `used_bytes`, a restore could fail for lack of quota, and the bin would hold bytes nobody pays
  for. Counting what is actually stored is simpler to prove and matches existing behaviour:
  soft-deleted items have always kept their bytes.
- **Count live files' versions but not the recycle bin.** Makes "delete" free quota immediately
  while the bytes are still stored for 30 days, and makes restore conditional on quota.
- **Restore by copying the old version into a new version** (linear history). It costs an object
  copy or a duplicate row and makes version numbers diverge from uploads; moving the pointer is
  enough to "make this the current content".
- **Purge objects before the rows.** A failed transaction would leave a restorable row whose object
  is gone.
- **Restore only what was deleted together with the folder.** Needs a deletion-batch id on every
  row; restoring the whole subtree is predictable and is what "restore folder" is expected to do.
- **Immediate hard delete behind `DELETE`.** Loses the undo window §4 asks for.
- **An `EDIT` share level** (a recipient uploads a new version). Still open: it needs a rule for who
  owns and pays for a version a recipient uploaded, and for what a recipient may delete. Shares
  stay read-only.

### Consequences

- Storage cost and quota stay in step: the recycle bin is a grace period, not free space. A user
  who needs space immediately cannot get it until purge; an "empty bin" action can be added later
  without changing the accounting.
- Old versions count. There is no way to drop one version and keep the rest; the file must be
  purged.
- `file_versions` can no longer be corrected in place by a migration; a fix is a new row or a
  delete and reinsert.
- The purge sweep is the first scheduled task that deletes user data. It works on trash roots only,
  re-checks each item under the owner's tree lock and commits one item at a time, so several
  instances can run it and a concurrent restore always wins.
- Purge leaves `FILE_PURGED` / `FOLDER_PURGED` audit events. A session that was still live when
  its target was purged stays in the table as an expired session without a target, so its
  `UPLOAD_EXPIRED` event and its state still make sense together.

## ADR-011 — Durable background jobs: a PostgreSQL queue with leases and a fencing token

**Status:** Accepted (2026-12-06, Phase 9)

### Context

PROJECT_SPEC §8 describes background work without a broker: a `BackgroundJob` table with
READY/RUNNING/RETRY/FAILED/DONE states, rows claimed in short transactions with
`SELECT … FOR UPDATE SKIP LOCKED`, a `lease_until`, attempts, a heartbeat for long jobs, backoff on
failure, terminal failures, and "Redis may provide fast wake-up hints or short lease, but periodic
DB polling prevents lost work". It lists the jobs: multipart cleanup, orphan reconciliation,
checksum/metadata extraction, quota repair, deleted-object purge, audit aggregation. §12 makes
"lease expiry, retry, duplicate execution, process restart tests" the quality gate for workers.

Phase 8 left two things behind on purpose. The purge sweep is an in-process scheduled task, and a
purge deletes objects best effort after the rows are gone, so an object can survive as an orphan.
The upload sweeper has the same shape. ADR-008 made Redis disposable, and ARCHITECTURE §9
sketched, before this phase existed, that a job would live in PostgreSQL with a short lease in
Redis (`cv:job:{jobId}:lease`).

### Decision

**The queue**

- `background_jobs` (`V7`): `id`, `type`, `state` (`READY`, `RUNNING`, `RETRY`, `DONE`, `FAILED`),
  `dedupe_key`, `attempts`, `max_attempts`, `next_run_at`, `lease_token`, `lease_until`,
  `heartbeat_at`, `last_error`, `created_at`, `updated_at`, `finished_at`. A CHECK constraint lists
  the job types.
- A job is claimed by one statement: `UPDATE … SET state = 'RUNNING', lease_token = ?,
  lease_until = ?, attempts = attempts + 1 WHERE id IN (SELECT id … WHERE (state IN ('READY',
  'RETRY') AND next_run_at <= now) OR (state = 'RUNNING' AND lease_until <= now) ORDER BY
  next_run_at, id LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING …`. The claim is its own short
  transaction; the handler runs outside any transaction.
- The lease is a time **and a fencing token**. `lease_token` is a fresh random value on every
  claim. Complete, retry, fail and heartbeat are `UPDATE … WHERE id = ? AND state = 'RUNNING' AND
  lease_token = ?`; a worker whose job was taken over updates nothing and gets a
  `LeaseLostException`. A lease that has merely expired without being taken over does not stop its
  owner from finishing — the work was done.
- Failure: `next_run_at = now + min(retry-max, retry-base × 2^(attempt − 1))`, state `RETRY`, until
  `attempts >= max_attempts`, then `FAILED`. A `RUNNING` job whose lease expired and whose attempts
  are exhausted is failed by the reaper instead of being handed out again, so a job that keeps
  killing its worker cannot loop forever.
- Dedupe: a partial unique index allows one unfinished job per `dedupe_key`. Periodic jobs use
  their type as the key and are enqueued with `ON CONFLICT DO NOTHING`.
- No payload: the type is the unit of work and every handler scans a bounded batch of rows, so
  there is nothing to carry. A handler that has to act on one entity would add a payload column in
  its own migration.
- Handlers are idempotent by contract, because side effects cannot be fenced: deleting an object
  twice, recomputing a counter and re-reading a checksum are all no-ops the second time. A handler
  that loses its lease stops at its next heartbeat.
- Redis is not part of the queue: no lease and no wake-up hint. The worker polls every
  `poll-interval` (1 s). The remark in ARCHITECTURE §9 about `cv:job:{jobId}:lease` is superseded.

**The work**

- The scheduled tasks that called the upload sweeper and the purge sweep now enqueue
  `UPLOAD_CLEANUP` and `TRASH_PURGE`. The two services are unchanged, so an interrupted run is
  retried and several instances can run it.
- `ORPHAN_RECONCILE` deletes objects that no `file_versions` row and no ACTIVE or FINALIZING upload
  session refers to. `UPLOAD_CLEANUP` additionally aborts multipart uploads that no live session
  refers to. Both skip anything younger than `orphan-grace` (25 h by default, longer than a session
  lives) and any key that is not `objects/<uuid>`. The grace period is what covers the moment in
  which a multipart upload exists but the session has not been given its storage id yet.
- `CHECKSUM_EXTRACT` computes the SHA-256 and detects the content type of the versions whose client
  declared no checksum, by streaming the object. The result goes to `file_version_metadata`, not to
  `file_versions`: a version row is immutable (ADR-010).
- `QUOTA_REPAIR` recomputes `used_bytes` and `reserved_bytes` from the rows, one account at a time
  with the account row locked, and writes `QUOTA_REPAIRED` when it corrects something.
- `AUDIT_AGGREGATE` recomputes per-day, per-action counts for the last two UTC days into
  `audit_daily_rollups`.
- An item that fails inside a handler does not stop the others. The job fails at the end if any
  item failed, so the failure is visible in the job row and retried.
- One worker thread per instance runs one job at a time and loops until nothing is due; scale by
  adding instances.

### Alternatives considered

- **A Redis lease with a fencing token**, as sketched in ARCHITECTURE §9 during Phase 6. Redis is
  disposable (ADR-008): a lease that can vanish is not a correctness mechanism. The lease belongs
  in the same row as the job, where claim and lease are one atomic statement.
- **Redis pub/sub or a key as a wake-up hint.** It would cut the latency of a poll from one second
  to almost nothing. Background work does not need that, and it would add a listener whose failure
  has to be handled; polling is the fallback in any case.
- **A payload per job and one job per entity**, for example one `CHECKSUM_EXTRACT` per version
  enqueued in the upload transaction. Nothing can be lost and nothing has to be scanned, but it
  couples the upload pipeline to the queue and writes a row per upload; a batch scan is one job per
  interval whatever the backlog.
- **Holding the `FOR UPDATE SKIP LOCKED` transaction open while the handler runs.** It holds a
  connection and row locks for the length of the job, which is what the lease exists to avoid.
- **Accepting a late completion from a stale worker**, or marking a job DONE before running it.
  Both let two workers write the same result; the fencing token makes the loser a no-op.
- **A thread pool per instance.** Not needed at this scale: a job that runs long is rare and
  bounded by its batch size.

### Consequences

- A crashed worker holds its job for at most the lease (2 min by default), and each crash costs an
  attempt, so a job that kills every worker ends `FAILED` after `max-attempts`.
- Reconciliation reads the whole object list and the whole set of referenced keys into memory.
  That is fine at the current scale and is a Phase 13 load-test item.
- `TRASH_PURGE` and `UPLOAD_CLEANUP` run through the queue, so a failure is retried with backoff and
  every run leaves a row that says what happened.
- An orphaned object is reclaimed after `orphan-grace` plus `reconcile-interval`, not at once.
- The job table grows with periodic jobs; finished rows are pruned after `finished-ttl`.

---

## ADR-012 — Frontend foundation: React SPA with a typed client generated from the committed OpenAPI document

**Status:** Accepted · **Date:** 2026-12-12 · **Phase:** 10

### Context

PROJECT_SPEC §9 asks for a React + TypeScript SPA that uses "React Query/TanStack Query or
equivalent for server state" and a "typed API client generated from OpenAPI if practical", and
§12 gates the frontend on lint/typecheck, error states, keyboard/accessibility and upload
recovery. The Phase 10 prompt adds routing, the app layout, sign-in, registration, sign-out and
expired-session handling, with the access token in memory.

The OpenAPI document springdoc derived from the controllers was not a usable source for a typed
client. It described only `200` responses, so every error was `unknown`; it took the required
properties of a schema from its validation annotations, so every property of a response DTO was
optional even though Jackson writes all components of a record; and it said nothing about `null`,
so a generated client had to guard every field.

### Decision

- **Stack.** React 19, TypeScript 5.9 (`strict`, `noUncheckedIndexedAccess`), Vite 8,
  react-router 8 (data router), TanStack Query 5 for server state, Vitest + Testing Library for
  tests, and oxlint with its type-aware rules (`oxlint-tsgolint`) for linting. Node 22.22 or newer.
- **The OpenAPI document is a committed contract.** `openapi/cloudvault-v1.json` is exported from
  the running application by `OpenApiDocumentIT`, which fails when the committed copy differs
  from what the API serves. A stale copy is attached to the test report, so the fix is to commit
  the export and regenerate the client.
- **The client is generated.** `openapi-typescript` turns the document into
  `frontend/src/api/schema.d.ts`; `openapi-fetch` is the typed client over it. CI checks that the
  generated file is current (`npm run check:api`).
- **The document describes responses precisely.** `OpenApiConfig` adds what springdoc cannot
  derive: a schema that is only ever a response lists every property as required; the response
  properties that can be `null` are listed in one table and typed `["…", "null"]` (a reference
  gets a `null` branch beside it); every operation documents a `default` response that is the
  `Problem` schema under `application/problem+json`. A schema that is also a request body keeps
  the requiredness of its validation annotations, where an omitted field means "unchanged"
  (ADR-003).
- **Errors are typed in the app.** A failed call becomes an `ApiError` with the problem's `code`,
  `message`, `requestId` and field errors; a response that is not a problem document (a proxy's
  HTML, for example) and a request that never reached the server get their own codes.
- **ESLint is not used.** The create-vite template has moved to oxlint; ESLint 9 is deprecated and
  its React and accessibility plugins do not yet support ESLint 10.
- **Browser end-to-end tests are Playwright tests against the real API** (Phase 11, ADR-014). The
  other frontend tests replace the network with an in-memory stand-in for the API and exercise
  the real client, session handling, router, pages and upload manager.

### Alternatives considered

- **Hand-written types and a hand-written fetch wrapper.** No generation step, but the types drift
  from the API silently; the snapshot test makes the drift a failing build.
- **`orval`, `openapi-generator` or RTK Query codegen.** They generate clients with their own
  shapes and, for the first two, a runtime or a Java toolchain. `openapi-typescript` emits types
  only, and `openapi-fetch` is a thin typed wrapper over `fetch`.
- **A framework with server rendering (Next.js, Remix).** The API is a separate Spring Boot
  service with its own session model; a server-rendered app would add a second deployment unit and
  a second place where tokens live.
- **Leaving the document as springdoc derived it and making the client defensive.** Every
  response field would stay optional, so the UI would need a fallback for values the API always
  sends.
- **Documenting nullability with annotations on every DTO.** More precise at the source, but it
  touches every record of the completed phases and adds an annotation that has no runtime effect.

### Consequences

- A response DTO that gains a nullable property must be added to `NULLABLE_PROPERTIES` in
  `OpenApiConfig`, or the generated type will not allow `null` for it.
- A backend change that alters the document fails `OpenApiDocumentIT` until the export is
  committed and `npm run gen:api` is run; the frontend job then checks the generated file.
- The document still names `200` as the only success status of all 34 operations although the API
  answers `201` or `204` for nine of them: the handlers build a `ResponseEntity` and carry no
  `@ResponseStatus`, so springdoc documents the default. The client accepts any 2xx.
  `docs/STATUS.md` records this as a known gap.
- The frontend has its own CI job (Node 22): generated types, lint, type-check, tests, build.

---

## ADR-013 — Session renewal in the browser: in-memory access token, one refresh at a time across tabs

**Status:** Accepted · **Date:** 2026-12-12 · **Phase:** 10

### Context

ADR-001 fixes the transport: a 15-minute JWT access token in `Authorization: Bearer` that the SPA
keeps in memory, and an opaque refresh token in an `HttpOnly` cookie scoped to `/api/v1/auth`.
The API rotates the refresh token on every use and, when a token that was already rotated is
presented again, revokes the whole session family and answers `401 auth.refresh_reused`.

Every tab of the same origin shares that cookie. A client that refreshes once per rejected request
or once per tab will therefore present the same token twice whenever two tabs refresh at the same
moment — two tabs opening together, or two tabs whose 15-minute tokens expire together — and the
API will sign the user out everywhere.

### Decision

- **The access token is a variable in the API client.** It is never written to `localStorage`,
  `sessionStorage` or a cookie the script can read. A reload keeps the user signed in by
  exchanging the refresh cookie on load.
- **One refresh at a time per tab.** Requests that see the expired token share one refresh.
- **Tabs take turns.** A refresh runs while holding a Web Locks lock (`cloudvault.refresh`), so a
  second tab reads the rotated cookie only after the first has finished. Browsers without the Web
  Locks API refresh without it; a single tab is still safe.
- **A `401` on a request that carried a token is retried once** after a successful refresh, with a
  copy of the original request and the new token. A `401` on a request that carried no token is
  the answer to that request, not an expired session.
- **A rejected refresh cookie ends the session.** The token is dropped, the TanStack Query cache
  is cleared, and the user is sent to the sign-in page with a notice and the page they came from.
- **Sign-out tells the server first.** If the call fails for any reason other than a `401` (the
  cookie is already gone), the session stays and the error is shown; a silent local sign-out would
  leave a valid cookie behind.

### Alternatives considered

- **The access token in `localStorage`.** Survives a reload without a refresh call, but an XSS bug
  exposes it; ADR-001 and the blueprint rule it out.
- **Refreshing on a timer from the token's `exp`.** Avoids the failed request, but every tab still
  has its own timer and the race is the same; the reactive refresh is the only one that has to be
  correct.
- **No cross-tab coordination and a lenient server.** The server would have to accept a refresh
  token twice within a grace period, which weakens reuse detection for a stolen token.
- **`BroadcastChannel` to share the token between tabs.** It would need its own protocol for
  "who refreshes", and a tab that is asleep when the message is sent still refreshes later; the
  lock makes the browser arbitrate.
- **Signing out locally when the server cannot be reached.** The refresh cookie would still be
  valid, so the next reload would sign the user back in.

### Consequences

- Without the Web Locks API (a non-secure origin other than `localhost`) two tabs that refresh at
  the same moment can still revoke the session; the user signs in again and nothing else is lost.
- A request body is copied so that the request can be retried; for a very large body that doubles
  the memory until the response arrives. Uploads go straight to object storage with a presigned
  URL (ADR-007), so this affects only JSON calls in practice.
- An access token stays valid until it expires (15 minutes) after sign-out in another tab; the
  next call from the first tab gets a `401`, the refresh fails and the tab returns to sign-in.

---

## ADR-014 — Uploads in the browser: parts through the API, the server's session as the resume state

**Status:** Accepted · **Date:** 2026-12-14 · **Phase:** 11

### Context

ADR-007 lets a client send the parts of an upload through the API or straight to object storage
with a presigned URL, and PROJECT_SPEC §12 gates the frontend on upload recovery. A browser can
report how much of a request body it has sent only through `XMLHttpRequest`; `fetch` has no
upload progress. A reload takes the bytes of a chosen file away — a page cannot keep a `File`
across a reload — so whatever the browser remembers about an unfinished upload is metadata.

### Decision

- **Parts go through the API** (`PUT /api/v1/uploads/{id}/parts/{n}`), one file and one part at a
  time, with `XMLHttpRequest` for progress. The chunk size is the server's; the client sends only
  the file's size.
- **The server's session is the resume state.** Before continuing, the client reads
  `GET /api/v1/uploads/{id}` and sends only the parts the session does not hold. The browser keeps
  the session id and the file's name, size and folder in `localStorage`
  (`cloudvault.uploads.<userId>`) — never the file's bytes and never the access token. After a
  reload the upload is paused until the user chooses a file with the same name and size.
- **A session the server cannot continue is reported, not retried in place.** `404`, `410` and
  `upload.not_active` end the session in the browser and the user starts the upload again. A
  session that is `FINALIZING` is completed without the file.
- **Pause, cancel and sign-out are decisive.** Pause abandons the part in flight; cancel removes
  the upload and aborts the session, which releases the quota it reserved; sign-out pauses every
  transfer before the token is dropped. A file the server finished assembling after the upload was
  cancelled is still listed.
- **Browser end-to-end tests are Playwright tests against the real API** (ADR-012): the dev server
  proxies `/api`, an `End-to-end` CI job starts the infrastructure and the backend, and a test
  that uploads, reloads, resumes and downloads is the exit gate of Phase 11.

### Alternatives considered

- **Presigned part URLs.** The browser would upload straight to object storage, which scales
  better for very large files. The local store does not enforce presigned URLs (S3Mock verifies
  no signature), presigning costs a request per part, and with one part in flight at a time there
  is little to gain. This stays an option for a later phase.
- **Several parts in parallel.** Faster on a high-latency link, but progress stops being a share
  of the file and pause and cancel stop being exact. One part at a time keeps the state simple.
- **Keeping the file for a resume** (a copy of its bytes in IndexedDB, or a stored `File` handle
  from the File System Access API). Only some browsers can do it, and a copy doubles the user's
  storage; the user choosing the file again works everywhere.
- **Remembering how many bytes were sent and resuming from that number.** The server stores whole
  parts; a client that trusts its own count would send a part again or skip one. Reading the
  session costs one request per resume.
- **Running the end-to-end tests against an in-memory API in the browser.** That is what the jsdom
  tests already do; the value of an end-to-end test is the real backend, the real object store and
  a real browser.

### Consequences

- A refresh in the middle of an upload asks the user to choose the file again. Nothing is lost on
  the server, and the parts already stored are not sent again.
- Uploads are serial: a folder of many small files goes one file at a time. A small concurrency
  could be added without changing the protocol.
- The browser stores upload metadata in `localStorage`, keyed by user id. It is not secret, but a
  shared browser profile shows the names of unfinished uploads to whoever signs in as that user.
- The `End-to-end` CI job needs Docker, a JDK and the Playwright browser download; it runs on
  every push and takes a few minutes.
