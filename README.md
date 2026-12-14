# CloudVault

CloudVault is a secure multi-user file storage and sharing service. Users upload, organise,
preview, version and share files. Binary objects live in object storage; metadata and
authorisation live in PostgreSQL. Redis supports short-lived coordination only — it is never the
source of truth. Kafka is deliberately excluded.

> **Status:** Phases 0–12 are complete (constitution, backend foundation, identity and security,
> drive metadata, object storage, upload sessions, Redis integration, sharing and permissions,
> versions and recycle bin, durable background jobs, frontend foundation, drive UI and uploads,
> sharing and version UI).
> See [`docs/STATUS.md`](docs/STATUS.md) for the current handoff and
> [`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) for the full product contract.

## What exists today

| Area | State |
|---|---|
| Constitution, ADRs, phase prompts, CI pipeline | Done (Phase 0) |
| Spring Boot 4.2 / Java 21 backend, Flyway migrations, RFC 9457 errors, health probes, OpenAPI | Done (Phase 1) |
| Registration, sign-in, sign-out, refresh-token rotation, `/api/v1/me`, JWT security | Done (Phase 2) |
| Folder tree, file metadata, cursor-paginated listing, rename / move / soft delete, search, activity | Done (Phase 3) |
| S3-compatible object storage behind `StorageProvider`, presigned URLs | Done (Phase 4) |
| Resumable multipart uploads, quota reservation, checksums, authorised downloads | Done (Phase 5) |
| Listing cache, rate limiting and upload coordination hints on Redis | Done (Phase 6) |
| User shares and link shares, live permission checks, audited sharing actions | Done (Phase 7) |
| File versions with history and restore, recycle bin with retention and purge | Done (Phase 8) |
| Durable background jobs: PostgreSQL queue with leases and retries, cleanup, orphan reconciliation, checksum extraction, quota repair, audit rollups | Done (Phase 9) |
| React + TypeScript SPA: routing, layout, typed API client, sign-in, registration, sign-out, session renewal | Done (Phase 10) |
| Drive UI: folder tree, breadcrumbs, grid and list views, sorting, cursor pagination, rename, move, delete, downloads | Done (Phase 11) |
| Upload manager: per-file progress, pause, retry, resume and cancel, resume after a refresh; Playwright end-to-end tests | Done (Phase 11) |
| Share dialog (recipient or link, permission, expiry, revoke, copy link) and the public page a link opens | Done (Phase 12) |
| Version history with restore and new-version upload; activity view of the account's audit trail | Done (Phase 12) |
| Hardening, deployment | Not started (Phases 13–14) |

## Repository layout

```text
.
├── backend/                      Spring Boot modular monolith (Java 21)
│   ├── src/main/java/com/cloudvault/
│   ├── src/main/resources/db/migration/   Flyway migrations (V1–V7)
│   └── src/test/java/                      Unit tests (*Test) and integration tests (*IT)
├── frontend/                     React + TypeScript SPA (Vite); `src/api/schema.d.ts` is generated
├── openapi/
│   └── cloudvault-v1.json        OpenAPI document exported from the running API
├── infra/
│   └── docker-compose.yml        Local PostgreSQL, Redis and S3Mock
├── docs/
│   ├── PROJECT_SPEC.md           Product and process contract
│   ├── ARCHITECTURE.md           How the system is built
│   ├── DECISIONS.md              Architecture decision records
│   ├── STATUS.md                 Current phase and handoff notes
│   └── phases/                   One implementation prompt per phase
├── .github/                      CI workflow and reporting script
└── .env.example                  Documented environment variables (never commit .env)
```

## Prerequisites

- JDK 21
- Maven 3.9+
- Node.js 22.22 or newer with npm — for the frontend
- Docker — optional. It is needed for the local PostgreSQL / Redis / object store, for the
  Testcontainers test mode and for the object-storage and Redis tests; the `embedded` database
  mode runs without it and those tests are then skipped.

## Quick start

```bash
# 1. Configure the environment (optional; defaults are fine for local development)
cp .env.example .env

# 2. Start PostgreSQL, Redis and the S3-compatible object store (adobe/s3mock)
docker compose -f infra/docker-compose.yml up -d

# 3. Run the backend (profile "dev" is the default)
cd backend
mvn spring-boot:run
```

- Health: <http://localhost:8080/actuator/health>
- OpenAPI document: <http://localhost:8080/v3/api-docs>
- Swagger UI: <http://localhost:8080/swagger-ui.html>

```bash
# 4. Run the frontend, from the repository root
#    (http://localhost:5173; /api is proxied to http://localhost:8080)
cd frontend
npm install
npm run dev
```

The `dev` profile uses a development-only JWT secret. Production (`prod` profile) requires
`CLOUDVAULT_DB_URL`, `CLOUDVAULT_DB_USER`, `CLOUDVAULT_DB_PASSWORD` and `CLOUDVAULT_JWT_SECRET`.

The backend creates the storage bucket at start-up. The Compose stack runs Adobe S3Mock because
MinIO's images were withdrawn in September 2026 ([ADR-006](docs/DECISIONS.md)); the application
only speaks the S3 API, so any other S3-compatible service works by pointing
`CLOUDVAULT_STORAGE_ENDPOINT` at it.

### Try the API

```bash
# Register
curl -s -X POST http://localhost:8080/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"ada@example.com","password":"correct horse battery staple","displayName":"Ada"}'

# Sign in (stores the refresh token in an HttpOnly cookie, returns an access token)
curl -s -c cookies.txt -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"ada@example.com","password":"correct horse battery staple"}'

TOKEN=... # accessToken from the previous response

# Create a folder and list the drive root
curl -s -X POST http://localhost:8080/api/v1/folders \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"Documents","parentId":null}'
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://localhost:8080/api/v1/folders/root/children?limit=50&sort=name&order=asc'
```

## Running the tests

```bash
cd backend
mvn verify
```

`mvn verify` runs unit tests (Surefire) and integration tests (Failsafe). Integration tests always
run against a real PostgreSQL server:

| `CLOUDVAULT_TEST_DB` | Behaviour |
|---|---|
| `auto` (default) | Uses Testcontainers when Docker is available, otherwise starts embedded PostgreSQL binaries. |
| `testcontainers` | Requires Docker; runs `postgres:18-alpine` in a container. |
| `embedded` | Never needs Docker; starts PostgreSQL binaries directly (must not run as root). |

The same matrix runs in CI on every push.

Tests that need object storage start an S3Mock container. Without Docker they are skipped with a
clear message rather than failing.

### Frontend

```bash
cd frontend
npm install
npm run lint        # oxlint, with the type-aware rules
npm run typecheck   # tsc -b
npm run test        # Vitest + Testing Library
npm run build       # type-check and production build
```

The end-to-end tests drive a real browser against the running backend, so start the
infrastructure and the backend first (see [Quick start](#quick-start)), then:

```bash
cd frontend
npx playwright install chromium   # once
npm run test:e2e                  # Playwright; starts the dev server itself
```

The `End-to-end` job in CI does the same: Compose for PostgreSQL, Redis and S3Mock, the backend
in the `dev` profile, then the suite.

The signed-in pages are `/drive` (and `/drive/:folderId` for one folder) and `/activity`; a share
link opens `/s/:token`, which needs no account.

`src/api/schema.d.ts` is generated from [`openapi/cloudvault-v1.json`](openapi/cloudvault-v1.json),
which is exported from the running API and checked by the backend build. After an API change,
copy the export from the failing backend test report (or `backend/target/openapi.json`) over the
committed document and run `npm run gen:api`; `npm run check:api` fails when the generated file is
out of date. The frontend job in CI runs all of the commands above.

## Implemented API (Phases 1–9)

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/v1/auth/register` | Create an account (201) |
| `POST` | `/api/v1/auth/login` | Sign in; returns an access token and sets the refresh cookie |
| `POST` | `/api/v1/auth/refresh` | Rotate the refresh token and issue a new access token |
| `POST` | `/api/v1/auth/logout` | Revoke the session family and clear the refresh cookie (204) |
| `GET` | `/api/v1/me` | Current profile and quota |
| `POST` | `/api/v1/folders` | Create a folder |
| `GET` | `/api/v1/folders/root/children` | List the drive root |
| `GET` | `/api/v1/folders/{id}/children` | List a folder (`limit`, `cursor`, `sort`, `order`) |
| `PATCH` | `/api/v1/folders/{id}` | Rename and/or move a folder |
| `DELETE` | `/api/v1/folders/{id}` | Soft-delete a folder and its subtree (204) |
| `PATCH` | `/api/v1/files/{id}` | Rename and/or move a file |
| `DELETE` | `/api/v1/files/{id}` | Soft-delete a file (204) |
| `GET` | `/api/v1/search` | Search authorised metadata (`q`, `type`, `limit`, `cursor`) |
| `GET` | `/api/v1/activity` | Paginated audit activity for the current user |
| `POST` | `/api/v1/uploads` | Create an upload session and reserve quota (201); `fileId` uploads a new version of an existing file |
| `GET` | `/api/v1/uploads/{id}` | Session state and stored parts, for resuming |
| `PUT` | `/api/v1/uploads/{id}/parts/{partNo}` | Upload one part through the API (raw body, optional `X-Content-SHA256`) |
| `POST` | `/api/v1/uploads/{id}/parts/{partNo}/presign` | Short-lived URL for uploading one part straight to object storage |
| `POST` | `/api/v1/uploads/{id}/complete` | Validate parts, assemble the object, create the file |
| `POST` | `/api/v1/uploads/{id}/abort` | Abort the upload and release the reservation (204) |
| `GET` | `/api/v1/files/{id}/download` | Authorise, then return a short-lived download URL |
| `GET` | `/api/v1/files/{id}/versions` | Version history, newest first (`limit`, `cursor`) |
| `POST` | `/api/v1/files/{id}/versions/{versionId}/restore` | Make an earlier version the current one |
| `GET` | `/api/v1/trash` | The caller's recycle bin, most recently deleted first (`type`, `limit`, `cursor`) |
| `POST` | `/api/v1/files/{id}/restore` | Restore a file from the recycle bin |
| `POST` | `/api/v1/folders/{id}/restore` | Restore a folder and everything below it |
| `POST` | `/api/v1/shares` | Share a file or folder with a user, or create a link (201; a link's token is returned once) |
| `GET` | `/api/v1/shares?resourceType=&resourceId=` | The caller's own shares for one item |
| `GET` | `/api/v1/shares/received` | Items shared with the caller (`limit`, `cursor`) |
| `DELETE` | `/api/v1/shares/{id}` | Revoke a share the caller created (204) |
| `GET` | `/api/v1/shares/{token}` | Public: resolve a link to the item it shares |
| `GET` | `/api/v1/shares/{token}/children` | Public: list a folder reached through a link |
| `GET` | `/api/v1/shares/{token}/download` | Public: download URL for the linked file |
| `GET` | `/api/v1/shares/{token}/files/{fileId}/download` | Public: download URL for a file inside the linked folder |

All errors are returned as `application/problem+json` with a stable `code`, a `requestId` and, for
validation failures, a list of field errors. Every response carries an `X-Request-Id` header.

A file is created by completing an upload: create a session (quota is reserved), send each part —
through the API or straight to object storage with a presigned URL — then call `complete`. Parts
are idempotent by part number, `complete` can be called again safely, and `GET /uploads/{id}`
lists the parts already stored so an interrupted upload can be resumed. The details are in
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) §8.

Sharing is read-only and checked on every request: a share names a user or carries a link token
(only its SHA-256 is stored), `VIEW` allows listing and `DOWNLOAD` also allows downloading, and a
share on a folder covers everything inside it. A revoked or expired share stops working on the
next request, and a download URL is issued only after the check. The details are in
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) §10.

Every upload writes an immutable version. Sending `fileId` when creating an upload session adds a
version to a file that already exists; `GET /files/{id}/versions` lists the history and
`POST /files/{id}/versions/{versionId}/restore` makes an earlier version current again without
copying anything. Deleting an item moves it to the recycle bin, where it stays restorable for
`CLOUDVAULT_RETENTION_TRASH_TTL` (30 days by default) before the `TRASH_PURGE` background job
purges it. Quota counts every stored version, the bin included, so deleting does not free space.
The details are in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) §11 and
[ADR-010](docs/DECISIONS.md#adr-010--versions-recycle-bin-and-what-counts-toward-quota).

Phase 9 adds no endpoints. Periodic work — upload cleanup, the recycle-bin purge, orphan
reconciliation, checksum and content-type extraction, quota repair and audit aggregation — is
announced in a PostgreSQL job queue and run by a worker in the backend process. A job is claimed
once with a lease and a fencing token, retried with backoff, and re-run if the process died while
it was running. The details are in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) §12 and
[ADR-011](docs/DECISIONS.md#adr-011--durable-background-jobs-a-postgresql-queue-with-leases-and-a-fencing-token).

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `CLOUDVAULT_DB_URL` | `jdbc:postgresql://localhost:5432/cloudvault` | JDBC URL |
| `CLOUDVAULT_DB_USER` / `CLOUDVAULT_DB_PASSWORD` | `cloudvault` / `cloudvault` | Database credentials |
| `CLOUDVAULT_JWT_SECRET` | dev profile only | HMAC key for access tokens (≥ 32 bytes) |
| `CLOUDVAULT_ACCESS_TOKEN_TTL` | `15m` | Access-token lifetime |
| `CLOUDVAULT_REFRESH_TOKEN_TTL` | `14d` | Refresh-token lifetime |
| `CLOUDVAULT_COOKIE_SECURE` | `false` (`true` in `prod`) | `Secure` flag on the refresh cookie |
| `CLOUDVAULT_CORS_ALLOWED_ORIGINS` | `http://localhost:5173` (dev) | Comma-separated allowed origins |
| `CLOUDVAULT_DEFAULT_QUOTA_BYTES` | `5368709120` | Quota assigned at registration |
| `CLOUDVAULT_STORAGE_ENDPOINT` | `http://localhost:9090` | S3 endpoint; empty uses AWS S3 |
| `CLOUDVAULT_STORAGE_PUBLIC_ENDPOINT` | (endpoint) | Address the browser uses for presigned URLs |
| `CLOUDVAULT_STORAGE_REGION` | `us-east-1` | S3 region |
| `CLOUDVAULT_STORAGE_BUCKET` | `cloudvault` | Bucket, created at start-up |
| `CLOUDVAULT_STORAGE_ACCESS_KEY` / `CLOUDVAULT_STORAGE_SECRET_KEY` | `minioadmin` / `change-me` | Object-store credentials (server-side only) |
| `CLOUDVAULT_STORAGE_PATH_STYLE` | `true` | Path-style addressing (required by most local stores) |
| `CLOUDVAULT_STORAGE_PRESIGN_TTL` | `5m` | Lifetime of download URLs |
| `CLOUDVAULT_UPLOAD_DEFAULT_CHUNK_SIZE` | `8388608` | Chunk size when the client does not choose one |
| `CLOUDVAULT_UPLOAD_MIN_CHUNK_SIZE` / `CLOUDVAULT_UPLOAD_MAX_CHUNK_SIZE` | `5242880` / `67108864` | Allowed chunk sizes |
| `CLOUDVAULT_UPLOAD_MAX_FILE_SIZE` | `5368709120` | Largest single upload |
| `CLOUDVAULT_UPLOAD_SESSION_TTL` | `24h` | How long an unfinished upload holds its reservation |
| `CLOUDVAULT_UPLOAD_MAX_ACTIVE` | `10` | Concurrent unfinished uploads per user |
| `CLOUDVAULT_UPLOAD_PART_PRESIGN_TTL` | `15m` | Lifetime of a part-upload URL |
| `CLOUDVAULT_UPLOAD_SWEEP_INTERVAL` | `5m` | How often the upload-cleanup job is announced |
| `CLOUDVAULT_RETENTION_TRASH_TTL` | `30d` | How long a deleted item stays restorable before it is purged |
| `CLOUDVAULT_RETENTION_SWEEP_INTERVAL` | `1h` | How often the recycle-bin purge job is announced |
| `CLOUDVAULT_RETENTION_BATCH_SIZE` | `200` | Items the sweep looks at per kind and per run |
| `CLOUDVAULT_JOBS_ENABLED` | `true` | Run the background worker and announce periodic jobs |
| `CLOUDVAULT_JOBS_POLL_INTERVAL` | `1s` | How often the worker looks for due jobs |
| `CLOUDVAULT_JOBS_LEASE` | `2m` | How long a claim is good for without a heartbeat |
| `CLOUDVAULT_JOBS_MAX_ATTEMPTS` | `5` | Attempts before a job fails for good |
| `CLOUDVAULT_JOBS_RETRY_BASE` / `CLOUDVAULT_JOBS_RETRY_MAX` | `5s` / `5m` | Backoff after a failed run, doubled per attempt |
| `CLOUDVAULT_JOBS_ORPHAN_GRACE` | `25h` | Objects and multipart uploads younger than this are never reclaimed |
| `CLOUDVAULT_JOBS_FINISHED_TTL` | `7d` | How long finished jobs are kept |
| `CLOUDVAULT_SHARE_DEFAULT_LINK_TTL` | `7d` | Lifetime of a link share when the client does not choose one |
| `CLOUDVAULT_SHARE_MAX_TTL` | `365d` | Longest expiry any share may request |
| `CLOUDVAULT_RATE_LIMIT_SHARE_LINK` / `CLOUDVAULT_RATE_LIMIT_SHARE_LINK_WINDOW` | `120` / `1m` | Anonymous calls to the public link endpoints, by remote address |
| `SPRING_PROFILES_ACTIVE` | `dev` | `dev`, `test` or `prod` |

Redis, cache and the other rate-limit scopes are configured the same way; every variable is
documented in [`.env.example`](.env.example).

## Working with multiple agents

Every agent reads `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/STATUS.md`,
`docs/DECISIONS.md` and the prompt for its phase in `docs/phases/` before editing anything.
Implement only the assigned phase, keep contracts stable, record design changes as ADRs, and update
`docs/STATUS.md` at handoff. The full protocol is in `docs/PROJECT_SPEC.md` §11.
