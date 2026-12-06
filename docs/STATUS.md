# CloudVault — Status

> Updated at every phase handoff using the template in `docs/PROJECT_SPEC.md` §11.
> This file is the first thing the next agent should read after the specification.

```text
PROJECT: CloudVault
CURRENT PHASE: 5 — Upload sessions (Phases 0–5 complete)
PHASE STATUS: complete
LAST VERIFIED COMMIT: b6138b9 (CI green: 128 tests in both database modes)
CURRENT BRANCH: arena/c3d94cc9-cloud-vault
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: see below
FILES CHANGED: see below
TESTS RUN: see below
KNOWN BUGS / RISKS: see below
CONTRACTS THAT MUST NOT CHANGE: see below
NEXT TASK: Phase 6 — Redis integration (docs/phases/phase-06.md)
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
| 4 — Object storage adapter | complete | Upload/download smoke test; credentials server-side | `StorageProviderIT`, ADR-006 |
| 5 — Upload sessions | complete | Retry/resume/duplicate completion tests; no whole-file buffering | `UploadSessionIT`, `UploadQuotaIT`, `UploadRecoveryIT`, `DownloadIT`, ADR-007 |
| 6–14 | not started | — | prompts in `docs/phases/` |

Phases 0–3 were merged into `main` through PR #1; Phases 4–5 are on
`arena/c3d94cc9-cloud-vault`, which is a fast-forward of `main` plus two phases.

## Implemented

- **Phase 0** — repository layout, `README.md`, `docs/PROJECT_SPEC.md` (v1.1), `docs/ARCHITECTURE.md`,
  `docs/DECISIONS.md`, one prompt per phase, GitHub Actions CI with a two-leg database matrix and a
  check-run test report.
- **Phase 1** — Spring Boot 4.2 / Java 21 backend, `dev`/`test`/`prod` profiles, Flyway (`V1`),
  RFC 9457 problem documents with stable `code` and `requestId`, request-id filter, health probes,
  OpenAPI, strict JSON.
- **Phase 2** — registration, sign-in, refresh rotation with reuse detection, sign-out, `/api/v1/me`;
  HS256 access tokens (15 min) in `Authorization: Bearer`, opaque refresh tokens in an HttpOnly
  cookie with only their SHA-256 hash stored; BCrypt (cost 12); deny-by-default stateless security;
  per-request account check; `V2` (users, quota_accounts, auth_sessions, audit_events).
- **Phase 3** — folder create/list/rename/move/soft-delete (recursive subtree), file
  rename/move/soft-delete, keyset pagination with folders before files, search, activity feed;
  `V3` (folders, files); per-owner advisory lock for structural changes; audit events for every
  drive mutation.
- **Phase 4** — `StorageProvider` interface with an S3 implementation (AWS SDK v2 2.59.16), bucket
  created/verified at start-up, random opaque object keys (`objects/<uuid>`), multipart and
  presigned operations, storage errors mapped to `404 not_found` / `503 storage_error` without
  leaking endpoint, bucket or credentials. Local development and tests use Adobe S3Mock
  (`adobe/s3mock:5.2.3`) because MinIO's images were withdrawn — ADR-006.
- **Phase 5** — upload sessions (create, resume, parts through the API or a presigned URL,
  complete, abort), quota reserved transactionally on creation and released on abort, expiry and
  failure, completion that validates parts/sizes/checksums, is idempotent and writes File +
  FileVersion in one transaction, a scheduled sweeper that expires abandoned sessions and finishes
  interrupted finalizations, and an authorised download endpoint — ADR-007. `V4` adds
  `upload_sessions`, `upload_parts`, `file_versions` and the `files.current_version_id` foreign key.

## Files changed

| Area | Paths |
|---|---|
| Migrations | `backend/src/main/resources/db/migration/V1__baseline.sql`, `V2__identity.sql`, `V3__drive.sql`, `V4__uploads.sql` |
| Configuration | `backend/pom.xml`, `backend/src/main/resources/application*.yml`, `.env.example`, `infra/docker-compose.yml` |
| Shared | `backend/src/main/java/com/cloudvault/common/`, `…/config/` |
| Identity | `backend/src/main/java/com/cloudvault/identity/` |
| Drive | `backend/src/main/java/com/cloudvault/drive/` |
| Storage | `backend/src/main/java/com/cloudvault/storage/` |
| Upload | `backend/src/main/java/com/cloudvault/upload/` |
| Versions / quota | `backend/src/main/java/com/cloudvault/versions/`, `…/quota/` |
| Audit | `backend/src/main/java/com/cloudvault/audit/` |
| Tests | `backend/src/test/java/com/cloudvault/` |
| CI | `.github/workflows/ci.yml`, `.github/scripts/ci_report.py` |
| Docs | `README.md`, `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/DECISIONS.md`, `docs/STATUS.md`, `docs/phases/` |

## Tests run

The authoring sandbox has no JDK, Maven or Docker and cannot reach Maven Central, so nothing was
run locally. Verification happened in GitHub Actions (workflow `CI`).

| Command (run by CI) | Commit | `CLOUDVAULT_TEST_DB` | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | `b6138b9` | `testcontainers` (`postgres:18-alpine` + `adobe/s3mock:5.2.3`) | 128 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | `b6138b9` | `embedded` (PostgreSQL binaries + `adobe/s3mock:5.2.3`) | 128 run, 0 failures, 0 errors, 0 skipped |

CI run `47673634821`; reports are the `backend-test-report (<mode>)` check runs on the commit.
To reproduce locally: `cd backend && mvn verify` (auto mode), or
`CLOUDVAULT_TEST_DB=embedded mvn verify` without Docker — the object-storage tests are then
skipped, so use Docker to reproduce the counts above.

Test methods per class: `ApplicationHealthIT` 4, `ErrorModelIT` 6, `MigrationIT` 8, `AuthIT` 15,
`SecurityIT` 9, `FolderIT` 14 (one is parameterised over 7 names), `FileIT` 6, `ListingIT` 11,
`ActivityIT` 5, `StorageProviderIT` 11, `UploadSessionIT` 21, `UploadQuotaIT` 3,
`UploadRecoveryIT` 5, `DownloadIT` 4. All are integration tests; there are no unit tests (`*Test`)
yet.

Earlier commits on this branch were red and were fixed (see `git log`): a malformed POM tag, a
`ListParts` marker type, S3Mock's `400` for an unknown upload id, a helper-name clash and one
over-strict assertion. The commit that updates this file changes documentation only.

## Known bugs / risks

- **Not run against the local Compose stack.** The application has only been exercised by CI
  against real PostgreSQL (container and embedded) and S3Mock. The `dev` profile and
  `infra/docker-compose.yml` have not been started end to end by an agent.
- **S3Mock does not enforce presigned URLs** (signature, expiry, HTTP verb) and implements no
  bucket CORS. Scope and `X-Amz-Expires` are asserted at the application layer; browser-direct
  uploads must be verified against a stricter store in Phase 11. The API-proxied part upload is
  the fallback and is covered.
- **Object-storage tests need Docker.** Without it they are skipped, so a machine without Docker
  reports fewer tests rather than failing.
- **No unit tests.** Cursor encoding, name normalisation, chunk arithmetic and the listing page
  assembly are only covered through integration tests.
- **Deleting a file does not reduce `used_bytes`.** Soft-deleted items keep their bytes until the
  recycle bin and retention rules exist (Phase 8).
- **A file row without a version answers `409 file.no_content`** on download. Only rows seeded by
  the Phase 3 tests are in that state; every file created through the API has a version.
- **Whole-object checksum verification reads the object once** at completion, when the client
  declared a SHA-256. For very large files this is a cost to revisit in Phase 13.
- **`limit` above 200 is capped silently** (per ADR-003 wording), rather than rejected.
- **Short search queries do not use the trigram index.** A query of fewer than 3 characters falls
  back to a scan of the caller's rows; revisit with load tests in Phase 13.
- **No maximum folder depth** (ADR-002 defers this to Phase 13).
- **Access tokens cannot be revoked individually** (ADR-001): sign-out revokes the refresh family
  and the access token expires within 15 minutes.
- **Audit rows are written on the request path.** Volume is low now; retention is a Phase 13 item.
- **Folder purge is not possible while an upload targets the folder** (`upload_sessions.
  target_folder_id` has no cascade); Phase 8 must remove sessions before purging.

## Contracts that must not change

- The API paths and methods in `docs/PROJECT_SPEC.md` §6, including the v1.1 additions
  `POST /api/v1/auth/refresh` and `GET /api/v1/folders/root/children`.
- The error `code` values and the problem-document shape (`docs/ARCHITECTURE.md` §4), and the
  upload/storage codes listed in `docs/ARCHITECTURE.md` §8.
- The `users`, `quota_accounts`, `auth_sessions`, `audit_events`, `folders`, `files`,
  `file_versions`, `upload_sessions` and `upload_parts` columns and constraints created by
  `V2`/`V3`/`V4`; later phases add migrations, they do not edit these.
- `StorageProvider` is the only storage abstraction; object keys are `objects/<uuid>` and never
  contain a user file name; presigned URLs are issued only after authorisation and are scoped to
  one object and one action.
- Quota semantics: reserve on creation, release exactly once on abort/expiry/failure, turn into
  usage on completion; `used_bytes + reserved_bytes <= quota_bytes` is enforced in the database.
- The refresh-cookie attributes (`HttpOnly`, `SameSite=Lax`, path `/api/v1/auth`) and the rule
  that only token hashes are stored.
- Cursor strings are opaque to clients; the internal encoding may change, the behaviour may not.
- Virtual root addressing (`root` path segment, `id: null`, name `My Drive`) and the PATCH rule that
  an omitted field is unchanged while an explicit `null` moves an item to the root.

## Next task

Implement **Phase 6 — Redis integration** from `docs/phases/phase-06.md`: a cache-aside metadata
cache with a short TTL that is invalidated on every update (PostgreSQL stays authoritative), atomic
rate limiting with a documented failure policy, short-lived upload-coordination keys that can be
reconstructed from PostgreSQL, and tests for TTL, invalidation and rate limits plus a documented,
tested Redis-outage behaviour. Redis is already running in `infra/docker-compose.yml`; the backend
does not use it yet. Record an ADR if the failure policy or any key layout changes a contract.

## Acceptance criteria (Phase 5)

- [x] Upload sessions can be created, resumed, completed and aborted; parts are idempotent by
      session and part number — `UploadSessionIT`.
- [x] Quota is reserved transactionally on creation and released on abort, expiry and failure;
      reserved + used never exceeds quota — `UploadQuotaIT` (including two concurrent
      reservations for the same bytes), `MigrationIT` (database constraint).
- [x] Completion validates parts, sizes and checksums, is idempotent, and writes File + FileVersion
      atomically — `UploadSessionIT`, `UploadRecoveryIT`.
- [x] Data is streamed or uploaded directly to object storage; the application never buffers a
      whole file — 8 KiB streaming with a hard per-part limit (`UploadService`), presigned direct
      upload (`UploadSessionIT.completesPartsUploadedStraightToObjectStorage`).
- [x] Retry, resume and duplicate-completion tests pass — `UploadSessionIT`.
- [x] A storage/DB inconsistency is reconcilable — `UploadRecoveryIT` (interrupted finalization
      before and after assembly, lost parts, sweeper), `docs/ARCHITECTURE.md` §8.
