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

### Decisions still open (record when the phase starts)

| Topic | Needed by | Prompt |
|---|---|---|
| Direct-to-object-storage multipart vs API-proxied streaming | Phase 4/5 | Prefer direct multipart when supported |
| Quota policy: which bytes count; reservation accounting | Phase 5 | Count current versions; reserve on session creation |
| Redis outage behaviour: fail closed vs degrade, per feature | Phase 6 | Rate limits and auth-sensitive paths fail closed; cache bypasses |
| Share policy: token entropy, permissions, expiry, download limits | Phase 7 | — |
| Object deletion and retention: recycle-bin window, orphan grace period | Phase 8/9 | — |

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
