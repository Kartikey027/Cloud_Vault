# CloudVault — Status

> Updated at every phase handoff using the template in `docs/PROJECT_SPEC.md` §11.
> This file is the first thing the next agent should read after the specification.

```text
PROJECT: CloudVault
CURRENT PHASE: 3 — Drive metadata (Phases 0–3 complete)
PHASE STATUS: complete
LAST VERIFIED COMMIT: 8699a29 (CI green: 81 tests in both database modes)
CURRENT BRANCH: arena/c3d94cc9-cloud-vault
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: see below
FILES CHANGED: see below
TESTS RUN: see below
KNOWN BUGS / RISKS: see below
CONTRACTS THAT MUST NOT CHANGE: see below
NEXT TASK: Phase 4 — Object storage adapter (docs/phases/phase-04.md)
ACCEPTANCE CRITERIA: see below
DO NOT: introduce Kafka, rewrite completed phases, invent test results, or change public contracts without an ADR.
```

## Phase status

| Phase | Status | Exit gate | Evidence |
|---|---|---|---|
| 0 — Constitution & repo | complete | README, architecture docs, layout, CI skeleton | `docs/`, `.github/workflows/ci.yml`, ADRs 001–005 |
| 1 — Backend foundation | complete | App starts; migration and integration test pass | `ApplicationHealthIT`, `MigrationIT`, `ErrorModelIT` |
| 2 — Identity & security | complete | Auth tests; no unauthenticated private endpoints | `AuthIT`, `SecurityIT` |
| 3 — Drive metadata | complete | DB-backed integration tests and authorization cases | `FolderIT`, `FileIT`, `ListingIT`, `ActivityIT` |
| 4–14 | not started | — | prompts in `docs/phases/` |

## Implemented

- **Phase 0** — repository layout, `README.md`, `docs/PROJECT_SPEC.md` (v1.1), `docs/ARCHITECTURE.md`,
  `docs/DECISIONS.md` (ADR-001…005), one prompt per phase, GitHub Actions CI with a two-leg
  database matrix and a check-run test report.
- **Phase 1** — Spring Boot 4.2 / Java 21 backend, `dev`/`test`/`prod` profiles, Flyway (`V1`),
  RFC 9457 problem documents with stable `code` and `requestId`, request-id filter, health probes,
  OpenAPI, strict JSON.
- **Phase 2** — registration, sign-in, refresh rotation with reuse detection, sign-out, `/api/v1/me`;
  HS256 access tokens (15 min) in `Authorization: Bearer`, opaque refresh tokens in an HttpOnly
  cookie with only their SHA-256 hash stored; BCrypt (cost 12); deny-by-default stateless security;
  per-request account check; `V2` (users, quota_accounts, auth_sessions, audit_events).
- **Phase 3** — folder create/list/rename/move/soft-delete (recursive subtree), file
  rename/move/soft-delete, keyset pagination with folders before files, search, activity feed;
  `V3` (folders, files) with partial unique indexes, listing indexes and GIN trigram indexes;
  per-owner advisory lock for structural changes; audit events for every drive mutation.

## Files changed

| Area | Paths |
|---|---|
| Migrations | `backend/src/main/resources/db/migration/V1__baseline.sql`, `V2__identity.sql`, `V3__drive.sql` |
| Configuration | `backend/pom.xml`, `backend/src/main/resources/application*.yml` |
| Shared | `backend/src/main/java/com/cloudvault/common/`, `…/config/` |
| Identity | `backend/src/main/java/com/cloudvault/identity/` |
| Drive | `backend/src/main/java/com/cloudvault/drive/` |
| Audit | `backend/src/main/java/com/cloudvault/audit/` |
| Tests | `backend/src/test/java/com/cloudvault/` |
| CI | `.github/workflows/ci.yml`, `.github/scripts/ci_report.py` |
| Docs | `README.md`, `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/DECISIONS.md`, `docs/STATUS.md`, `docs/phases/` |

## Tests run

The authoring sandbox has no JDK, Maven or Docker and cannot reach Maven Central, so nothing was
run locally. Verification happened in GitHub Actions (workflow `CI`).

| Command (run by CI) | Commit | `CLOUDVAULT_TEST_DB` | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | `8699a29` | `testcontainers` (`postgres:18-alpine`) | 81 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | `8699a29` | `embedded` | 81 run, 0 failures, 0 errors, 0 skipped |

CI run `47658909853`; reports are the `backend-test-report (<mode>)` check runs on the commit.
To reproduce locally: `cd backend && mvn verify` (auto mode), or
`CLOUDVAULT_TEST_DB=embedded mvn verify` without Docker.

Test methods per class: `ApplicationHealthIT` 4, `ErrorModelIT` 6, `MigrationIT` 5, `AuthIT` 15,
`SecurityIT` 9, `FolderIT` 14 (one is parameterised over 7 names), `FileIT` 6, `ListingIT` 11,
`ActivityIT` 5. All are integration tests; there are no unit tests (`*Test`) yet.

Earlier commits on this branch were red and were fixed; `git log` shows the history. The commit
that updates this file changes documentation only.

## Known bugs / risks

- **No file creation endpoint.** File rows are created by the upload pipeline (Phase 5). Phase 3
  file tests seed rows with SQL, so `PATCH`/`DELETE` and listings are covered but the creation path
  is not implemented or tested yet.
- **Not run against the local Compose stack.** The application has only been exercised by CI
  against real PostgreSQL (container and embedded). `dev` profile and `infra/docker-compose.yml`
  have not been started end to end by an agent.
- **No unit tests.** Logic such as cursor encoding, name normalisation and the listing page
  assembly is only covered through integration tests.
- **`limit` above 200 is capped silently** (per ADR-003 wording), rather than rejected.
- **Short search queries do not use the trigram index.** A query of fewer than 3 characters falls
  back to a scan of the caller's rows; revisit with load tests in Phase 13.
- **No maximum folder depth** (ADR-002 defers this to Phase 13).
- **`files.state` only allows `ACTIVE` and `UPLOADING`**, and `files.current_version_id` has no
  foreign key. Phase 5 must extend both in a new migration, never by editing `V3`.
- **Access tokens cannot be revoked individually** (ADR-001): sign-out revokes the refresh family
  and the access token expires within 15 minutes.
- **Audit rows are written on the request path.** Volume is low now; retention is a Phase 13 item.

## Contracts that must not change

- The API paths and methods in `docs/PROJECT_SPEC.md` §6, including the v1.1 additions
  `POST /api/v1/auth/refresh` and `GET /api/v1/folders/root/children`.
- The error `code` values and the problem-document shape (`docs/ARCHITECTURE.md` §4).
- The `users`, `quota_accounts`, `auth_sessions`, `audit_events`, `folders` and `files` columns and
  constraints created by `V2`/`V3`; later phases add migrations, they do not edit these.
- The refresh-cookie attributes (`HttpOnly`, `SameSite=Lax`, path `/api/v1/auth`) and the rule
  that only token hashes are stored.
- Cursor strings are opaque to clients; the internal encoding may change, the behaviour may not.
- Virtual root addressing (`root` path segment, `id: null`, name `My Drive`) and the PATCH rule that
  an omitted field is unchanged while an explicit `null` moves an item to the root.

## Next task

Implement **Phase 4 — Object storage adapter** from `docs/phases/phase-04.md`: a `StorageProvider`
interface with a MinIO implementation, bucket creation/verification at start-up, random opaque
object keys, short-lived presigned URLs issued only after authorisation, and an upload/download
smoke test. Record the open decision "direct-to-object-storage multipart vs API-proxied streaming"
as an ADR before Phase 5 starts.

## Acceptance criteria (Phase 3)

- [x] Folders can be created, listed, renamed, moved and soft-deleted; files can be renamed, moved
      and soft-deleted — `FolderIT`, `FileIT`.
- [x] Listing is cursor-paginated, folders precede files, and sorting is stable — `ListingIT`.
- [x] Folder names are unique per owner and parent; cycles are impossible; deleting a folder deletes
      its subtree — `FolderIT`, `MigrationIT` (index and check constraints).
- [x] Another user cannot read or modify a resource by guessing its id (404) — `FolderIT`,
      `FileIT`; every documented endpoint rejects anonymous callers — `SecurityIT`.
- [x] Search returns only the caller's live metadata; destructive actions are audited and visible in
      `GET /api/v1/activity` — `ListingIT`, `ActivityIT`.
- [x] DB-backed integration tests and authorization cases pass — CI, 81 tests per database mode.
