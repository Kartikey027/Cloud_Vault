# CloudVault — Architecture

Living document. Last updated 2026-12-06 (end of Phase 3).
The product contract lives in [`PROJECT_SPEC.md`](PROJECT_SPEC.md); this file describes how the
system is actually built. Decisions are recorded in [`DECISIONS.md`](DECISIONS.md).

---

## 1. System context

```text
 ┌──────────────┐   HTTPS    ┌──────────────────────────────────┐   JDBC    ┌───────────────┐
 │  React SPA   │ ─────────▶ │  Spring Boot modular monolith    │ ────────▶ │  PostgreSQL   │
 │  (Phase 10)  │            │  identity · drive · audit        │           │  source of    │
 │              │ ◀───────── │  (+ upload, sharing, jobs later) │ ◀──────── │  truth        │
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
- **Redis** (Phase 6) is disposable coordination state: cache, rate limits, short leases.
- **No Kafka or other broker.** Durable background work uses a PostgreSQL job table (Phase 9).

## 2. Backend module map

```text
com.cloudvault
├── CloudVaultApplication        Spring Boot entry point
├── common                       Errors (RFC 9457), request IDs, cursors, normalisation
├── config                       Typed configuration, security, JWT, OpenAPI, JSON
├── identity                     Users, sessions, authentication, quota account, /me
├── drive                        Folders, files, listing, search
└── audit                        Append-only activity events and the activity feed
```

Later phases add `storage`, `upload`, `sharing`, `versions`, `quota`, `jobs` and `admin`.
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
3. Spring MVC — content negotiation, Jackson 3 (strict: unknown JSON fields are rejected).
4. Service — ownership/permission check, business logic, audit, transaction commit.
5. `GlobalExceptionHandler` — converts any failure into a `ProblemDetail` response.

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
- `files.current_version_id` is a plain UUID until the `file_versions` table arrives (Phase 5).
- File rows are created by the upload pipeline (Phase 5). Until then `PATCH` / `DELETE` and the
  listings operate on rows that pipeline inserted; Phase 3 tests seed them with SQL.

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
`normalized_name`, scoped to the caller's live rows, using GIN trigram indexes. Results use the
same item shape and cursor pagination as listings.

## 7. Audit

- `audit_events` is append-only: `id`, `actor_id`, `action`, `resource_type`, `resource_id`,
  `metadata` (JSONB), `created_at`. Writes use `JdbcTemplate` in the same transaction as the action
  they describe, so an action and its audit record commit or roll back together.
- Recorded now: registration, sign-in, sign-out, refresh, refresh-token reuse, folder
  create/rename/move/delete, file rename/move/delete.
- `GET /api/v1/activity` returns the caller's own events, newest first, keyset-paginated.

## 8. Configuration and profiles

Typed configuration lives under `cloudvault.*` and is bound to `CloudVaultProperties`
(validated at startup). Profiles:

| Profile | Purpose | Notable defaults |
|---|---|---|
| `dev` | Local development (default) | Development JWT secret, `Secure=false` cookie, CORS for `http://localhost:5173`, health details shown |
| `test` | Integration tests | Test-only secret, 1 MiB default quota, quiet logging |
| `prod` | Deployment | Database URL/user/password and JWT secret are **required** environment variables; `Secure=true`; no health details; OpenAPI off by default |

Secrets are never committed. `.env.example` documents every variable; `.env` is ignored.

## 9. Database migrations

- Flyway, `classpath:db/migration`, validated on migrate; Hibernate runs with `ddl-auto: validate`
  so the mapping and the schema cannot drift silently.
- Migrations are scoped to the phase that needs them and are never edited after release:
  `V1` baseline (extensions), `V2` identity + audit, `V3` drive. Phases 4+ add `V4`, `V5`, …
- Constraints that express invariants (uniqueness, non-negative quota, allowed states) live in the
  database, not only in application code.

## 10. Testing strategy

| Kind | Tooling | Runs in |
|---|---|---|
| Unit tests (`*Test`) | JUnit 5, AssertJ, plain objects | Surefire |
| Integration tests (`*IT`) | `@SpringBootTest` + `MockMvc` + real PostgreSQL | Failsafe |

- Integration tests never use an in-memory database substitute; the SQL relies on PostgreSQL
  features (recursive CTEs, advisory locks, trigram indexes, partial unique indexes).
- `TestDatabase` starts one PostgreSQL instance per JVM, either a Testcontainers container
  (`postgres:18-alpine`) or embedded PostgreSQL binaries, selected by `CLOUDVAULT_TEST_DB`
  (`auto` | `testcontainers` | `embedded`). See
  [ADR-004](DECISIONS.md#adr-004--integration-tests-run-against-real-postgresql).
- All integration tests share the same database and truncate it before each test.
- Authorisation is tested from the outside: every test uses HTTP requests with real tokens, and
  cross-user access must produce `404`.

## 11. Continuous integration

`.github/workflows/ci.yml` runs on every push and pull request:

- Java 21 (Temurin), Maven cache, `mvn verify`.
- A two-leg matrix (`testcontainers`, `embedded`) so both database modes stay working.
- The outcome is published as a check run (`backend-test-report (<mode>)`) containing test totals,
  failing tests and Maven error lines; Surefire/Failsafe reports are also uploaded as artifacts.

## 12. What comes next

| Phase | Adds |
|---|---|
| 4 | `StorageProvider`, MinIO locally, presigned operations |
| 5 | Upload sessions, chunking, quota reservations, checksums |
| 6 | Redis cache-aside, rate limiting, ephemeral upload coordination |
| 7 | Shares (recipients and hashed link tokens), permission matrix |
| 8 | Immutable versions, restore, recycle bin and retention |
| 9 | PostgreSQL job queue with leases and retries; cleanup/reconciliation |
| 10–12 | React SPA: foundation, drive and uploads, sharing and versions |
| 13–14 | Hardening, then deployment, demo data and runbooks |
