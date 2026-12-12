# CloudVault — Status

> Updated at every phase handoff using the template in `docs/PROJECT_SPEC.md` §11.
> This file is the first thing the next agent should read after the specification.

```text
PROJECT: CloudVault
CURRENT PHASE: 9 — Durable worker system (Phases 0–9 complete)
PHASE STATUS: complete
LAST VERIFIED COMMIT: a466423 (CI green: 252 tests in both database modes)
CURRENT BRANCH: arena/c3d94cc9-cloud-vault
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: see below
FILES CHANGED: see below
TESTS RUN: see below
KNOWN BUGS / RISKS: see below
CONTRACTS THAT MUST NOT CHANGE: see below
NEXT TASK: Phase 10 — Frontend foundation (docs/phases/phase-10.md)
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
| 6 — Redis integration | complete | TTL/invalidation and rate-limit tests; Redis outage behaviour documented and tested | `ListingCacheIT`, `ListingCacheTtlIT`, `RateLimitIT`, `RedisOutageIT`, ADR-008 |
| 7 — Sharing & permissions | complete | Permission matrix tests; revoked/expired links fail | `SharePermissionMatrixIT`, `LinkShareIT`, `ShareIT`, `LinkRateLimitIT`, ADR-009 |
| 8 — Versions & recycle bin | complete | Restore tests and quota accounting invariant | `VersionIT`, `TrashIT`, `RetentionIT`, `QuotaInvariantIT`, ADR-010 |
| 9 — Durable worker system | complete | Lease expiry, retry, duplicate execution and process restart tests | `JobQueueIT`, `StorageReconciliationIT`, `ChecksumExtractionIT`, `QuotaRepairIT`, `AuditRollupIT`, `PeriodicJobsIT`, `SchedulingConfigIT`, `SchedulingEnabledIT`, `ContentTypesTest`, ADR-011 |
| 10–14 | not started | — | prompts in `docs/phases/` |

Phases 0–3 were merged into `main` through PR #1 and Phases 4–8 through PR #2. Phase 9 is on
`arena/c3d94cc9-cloud-vault`, on top of `main`, and is open as PR #3.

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
  FileVersion in one transaction, a sweeper that expires abandoned sessions and finishes
  interrupted finalizations (since Phase 9 it runs as the `UPLOAD_CLEANUP` job), and an
  authorised download endpoint — ADR-007. `V4` adds
  `upload_sessions`, `upload_parts`, `file_versions` and the `files.current_version_id` foreign key.
- **Phase 6** — listing and search pages cached in Redis (cache-aside, 30 s TTL, invalidated per
  owner by a generation counter bumped after commit), atomic fixed-window rate limiting with four
  scopes that fails open, and short-lived upload-coordination hints — ADR-008,
  `docs/ARCHITECTURE.md` §9. Redis is excluded from the health endpoint; `RedisOutageIT` proves
  every feature degrades.
- **Phase 7** — read-only shares with one user (by normalised e-mail) or through a link (256-bit
  token, only its SHA-256 stored), `VIEW`/`DOWNLOAD` permissions, expiry (links default to 7 days,
  maximum 365 days) and creator-only revocation — ADR-009, `docs/ARCHITECTURE.md` §10. Every
  listing, search, download and mutation is authorised against the current rows on each request
  (nothing cached, no permission inside a token); a share on a folder covers its subtree and
  follows moves; downloads are authorised before a presigned URL is issued; unknown, revoked,
  expired and malformed links all answer the same `404 share.not_found`; creating and revoking a
  share are audited. `V5` adds `shares`. Search is no longer cached and shared folders are read
  uncached (amends ADR-008).
- **Phase 8** — a new version of an existing file is uploaded through the ordinary upload pipeline
  (`POST /api/v1/uploads` with `fileId`), `file_versions` rows are immutable (database trigger),
  the history is listed newest first and an earlier version is restored by moving
  `files.current_version_id`; `DELETE` now leads to a recycle bin (`GET /api/v1/trash`,
  `POST /api/v1/files/{id}/restore`, `POST /api/v1/folders/{id}/restore`) whose items are purged
  after `cloudvault.retention.trash-ttl` (30 days) by a purge sweep that removes rows, objects,
  shares and the upload sessions that pointed at the item (since Phase 9 it runs as the
  `TRASH_PURGE` job); `used_bytes` counts every stored version, the bin included — ADR-010,
  `docs/ARCHITECTURE.md` §11. `V6` adds `upload_sessions.target_file_id` with its one-target
  constraint, the version-immutability trigger and the recycle-bin indexes.
- **Phase 9** — periodic work is announced in a PostgreSQL job queue and run by a worker in the
  backend process. A job is claimed in one statement with `SELECT … FOR UPDATE SKIP LOCKED` under a
  lease and a fencing token, heartbeated while it runs, retried with exponential backoff and marked
  `FAILED` once its attempts are used up; a job that was `RUNNING` when the process died is taken
  over after its lease expires — ADR-011, `docs/ARCHITECTURE.md` §12. Six idempotent handlers:
  upload cleanup (the Phase 5 sweeper plus the multipart uploads no live session refers to), the
  Phase 8 purge, orphan reconciliation, checksum and content-type extraction into
  `file_version_metadata`, quota repair with a `QUOTA_REPAIRED` audit event, and audit rollups.
  `V7` adds `background_jobs`, `file_version_metadata` and `audit_daily_rollups`. Redis is not
  part of the queue.

## Files changed

| Area | Paths |
|---|---|
| Migrations | `backend/src/main/resources/db/migration/V1__baseline.sql` … `V7__background_jobs.sql` |
| Configuration | `backend/pom.xml`, `backend/src/main/resources/application*.yml`, `.env.example`, `infra/docker-compose.yml` |
| Shared | `backend/src/main/java/com/cloudvault/common/`, `…/config/` |
| Identity | `backend/src/main/java/com/cloudvault/identity/` |
| Drive | `backend/src/main/java/com/cloudvault/drive/` |
| Storage | `backend/src/main/java/com/cloudvault/storage/` |
| Upload | `backend/src/main/java/com/cloudvault/upload/` |
| Versions / quota | `backend/src/main/java/com/cloudvault/versions/`, `…/quota/` |
| Retention | `backend/src/main/java/com/cloudvault/retention/` |
| Jobs | `backend/src/main/java/com/cloudvault/jobs/` |
| Cache | `backend/src/main/java/com/cloudvault/cache/` |
| Rate limiting | `backend/src/main/java/com/cloudvault/ratelimit/` |
| Sharing | `backend/src/main/java/com/cloudvault/sharing/` |
| Audit | `backend/src/main/java/com/cloudvault/audit/` |
| Tests | `backend/src/test/java/com/cloudvault/` |
| CI | `.github/workflows/ci.yml`, `.github/scripts/ci_report.py` |
| Docs | `README.md`, `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/DECISIONS.md`, `docs/STATUS.md`, `docs/phases/` |

## Tests run

The authoring sandbox has no JDK, Maven or Docker and cannot reach Maven Central, so nothing was
run locally. Verification happened in GitHub Actions (workflow `CI`).

| Command (run by CI) | Commit | `CLOUDVAULT_TEST_DB` | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | `a466423` | `testcontainers` (`postgres:18-alpine` + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | 252 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | `a466423` | `embedded` (PostgreSQL binaries + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | 252 run, 0 failures, 0 errors, 0 skipped |

Reports are the `backend-test-report (<mode>)` check runs on the commit (testcontainers
`150616472958`, embedded `150616407461`). To reproduce locally: `cd backend && mvn verify`
(auto mode), or `CLOUDVAULT_TEST_DB=embedded mvn verify` without Docker — the object-storage and
Redis tests are then skipped, so use Docker to reproduce the counts above.

Test executions per class: `ApplicationHealthIT` 4, `ErrorModelIT` 6, `MigrationIT` 13,
`AuthIT` 15, `SecurityIT` 10, `FolderIT` 20 (13 tests, one of them parameterised over 7 names),
`FileIT` 6, `ListingIT` 11, `ActivityIT` 5, `StorageProviderIT` 12, `UploadSessionIT` 21,
`UploadQuotaIT` 3, `UploadRecoveryIT` 5, `DownloadIT` 4, `ListingCacheIT` 7, `ListingCacheTtlIT` 1,
`RateLimitInterceptorTest` 2 (unit), `RateLimitIT` 2, `RateLimitWindowIT` 1, `AuthRateLimitIT` 1,
`UploadRateLimitIT` 1, `RedisOutageIT` 4, `UploadCoordinationIT` 4, `ShareTokensTest` 3 (unit),
`RequestPathsTest` 2 (unit), `ShareIT` 9, `SharePermissionMatrixIT` 6, `LinkShareIT` 6,
`LinkRateLimitIT` 1, `VersionIT` 7, `TrashIT` 9, `RetentionIT` 6, `QuotaInvariantIT` 2,
`JobQueueIT` 16, `StorageReconciliationIT` 4, `ChecksumExtractionIT` 5, `QuotaRepairIT` 4,
`AuditRollupIT` 4, `PeriodicJobsIT` 3, `SchedulingConfigIT` 1, `SchedulingEnabledIT` 1,
`ContentTypesTest` 5 (unit).

Commits of this phase: `eb3dbc1` (implementation, 45 files), `bd91adf` (one test method did not
declare the checked exception `registerAndLogin` throws, so test compilation failed), `af3136a`
(three tests asserted the wrong thing: the pruning test also aged the job that had only just
finished, the "correct accounts" test seeded the rows without setting the quota counters, and the
fake object store kept multipart uploads under a label instead of their storage-side id),
`157e367` (added the scheduling test, which did not compile: `@TestPropertySource` cannot
annotate a method and `IntervalTask.getInterval()` returns milliseconds), `a466423` (that test
split into a disabled and an enabled class, reading `getIntervalDuration()`). Every commit before
`a466423` was red and was fixed; see `git log`. The commit that updates this file changes
documentation only.

## Known bugs / risks

- **Not run against the local Compose stack.** The application has only been exercised by CI
  against real PostgreSQL (container and embedded), S3Mock and Redis. The `dev` profile and
  `infra/docker-compose.yml` have not been started end to end by an agent.
- **A purge still deletes objects best effort, after the rows are gone.** If object storage is
  unavailable at that moment the object stays behind as an orphan, and so does a multipart upload
  that could not be aborted. `ORPHAN_RECONCILE` and `UPLOAD_CLEANUP` reclaim both, but only after
  `cloudvault.jobs.orphan-grace` (25 h) plus the interval of the job — never at once.
- **Reconciliation holds the whole object list and the whole set of referenced keys in memory.**
  That is fine at the current scale and is a Phase 13 load-test item.
- **One scheduler thread per instance runs the jobs and the periodic announcements.** A job that
  runs for minutes delays the announcements on that instance; the dedupe key keeps the backlog at
  one job per type. A payload per job or a thread pool would need an ADR.
- **A stale worker can still finish the item it is working on.** The fencing token stops it from
  recording an outcome and the next heartbeat ends the run, but a side effect already in flight is
  not fenced; that is why every handler is idempotent.
- **There is no way to look at or re-run a job except the database.** A `FAILED` periodic job is
  replaced by the next interval's job, which starts with a fresh attempt counter. An admin
  endpoint belongs to Phase 13.
- **The worker is off in the `test` profile.** `SchedulingEnabledIT` proves that the scheduler
  registers the eight tasks when it is on, but no test lets the worker run on a timer; the job
  tests enqueue work and run the worker themselves.
- **The job table grows with periodic jobs.** Finished rows are deleted after
  `cloudvault.jobs.finished-ttl` (7 d).
- **Deleting a file does not free quota, by decision (ADR-010).** There is no "empty the bin now"
  endpoint and no way to delete a single version, so a user who needs space immediately has to wait
  for the retention window to end.
- **A folder restore can leave part of the subtree in the bin.** When two folders inside it were
  deleted one after the other under the same name, the first restored wins; the other can be
  restored on its own once the first has been renamed.
- **`purgeAt` is computed when the bin is read**, as `deletedAt` plus the configured window, so
  changing `cloudvault.retention.trash-ttl` also changes the purge date of items already in the
  bin.
- **The version history of a file in the bin is not readable, even by its owner** (`404`); the file
  has to be restored first.
- **A link token is a bearer capability.** Whoever holds the URL can read the item until it
  expires or is revoked. There are no password-protected links and no per-link download limits
  beyond the `share-link` rate limit (ADR-009 records this as a deliberate choice).
- **Shares are read-only.** There is no `EDIT` level; ADR-010 kept it that way and left the
  question open, because it needs a rule for who owns and pays for a version a recipient uploaded.
- **Search is no longer cached for anyone.** Every search now hits PostgreSQL, because its result
  depends on shares other users control. This is correct but costs load; revisit with the load
  tests in Phase 13.
- **A lost invalidation leaves stale listings for up to one TTL (30 s).** This happens only when
  Redis is unavailable at the moment a mutation commits. While Redis is unreachable nothing is
  read from the cache at all.
- **Rate limiting fails open, and there is no account lockout.** During a Redis outage the `auth`
  scope does not throttle sign-in attempts. Lockout or progressive delay belongs in Phase 13.
- **Rate limits are per remote address for anonymous callers.** Behind a reverse proxy every
  caller shares the proxy's address until forwarded headers are trusted (Phase 14); this also
  applies to the `share-link` scope.
- **A burst can reach twice the configured limit across a window boundary** (fixed windows). A
  fixed window can also end between two requests of the same test, which is why the rate-limit
  tests use an hour-long window and the `test` profile allows a 2 s Redis command timeout.
- **Stale cache generations are never deleted.** They expire by TTL, so a user who mutates
  constantly can leave a few generations of pages in Redis for up to 30 s.
- **S3Mock does not enforce presigned URLs** (signature, expiry, HTTP verb) and implements no
  bucket CORS. Scope and `X-Amz-Expires` are asserted at the application layer; browser-direct
  uploads must be verified against a stricter store in Phase 11. The API-proxied part upload is
  the fallback and is covered.
- **Object-storage and Redis tests need Docker.** Without it they are skipped, so a machine without
  Docker reports fewer tests rather than failing. The same is true of the sharing, version, bin
  and retention integration tests, which need object storage.
- **The `test` profile caps the connection pool at 3 per context.** A future test that needs many
  concurrent database connections must raise `spring.datasource.hikari.maximum-pool-size`.
- **Few unit tests.** Only `RateLimitInterceptorTest`, `ShareTokensTest`, `RequestPathsTest` and
  `ContentTypesTest`; cursor encoding, name normalisation, chunk arithmetic and listing page
  assembly are covered through integration tests only.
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

## Contracts that must not change

- The API paths and methods in `docs/PROJECT_SPEC.md` §6, including the v1.1 additions
  `POST /api/v1/auth/refresh` and `GET /api/v1/folders/root/children`, the share endpoints in
  `docs/ARCHITECTURE.md` §10 and the version and recycle-bin endpoints in `docs/ARCHITECTURE.md`
  §11 (`GET /api/v1/files/{id}/versions`,
  `POST /api/v1/files/{id}/versions/{versionId}/restore`, `GET /api/v1/trash`,
  `POST /api/v1/files/{id}/restore`, `POST /api/v1/folders/{id}/restore`, and `fileId` on
  `POST /api/v1/uploads`).
- The error `code` values and the problem-document shape (`docs/ARCHITECTURE.md` §4), the
  upload/storage codes in `docs/ARCHITECTURE.md` §8, `429 rate_limited` with
  `X-RateLimit-Limit`, `X-RateLimit-Remaining` and `Retry-After`, the sharing codes
  `share.not_found`, `share.already_exists` and `share.download_not_allowed`, and the Phase 8 codes
  `upload.target_file_missing`, `restore.parent_deleted` and `folder.name.duplicate`.
- The `users`, `quota_accounts`, `auth_sessions`, `audit_events`, `folders`, `files`,
  `file_versions`, `upload_sessions`, `upload_parts` and `shares` columns and constraints created
  by `V2`/`V3`/`V4`/`V5`, and the `V6` additions (`upload_sessions.target_file_id`,
  `ck_upload_sessions_one_target`, `trg_file_versions_immutable`, the recycle-bin indexes), and
  the `V7` tables `background_jobs`, `file_version_metadata` and `audit_daily_rollups` with their
  constraints (job type and state, the lease on a `RUNNING` row, one unfinished job per
  `dedupe_key`, the SHA-256 format); later phases add migrations, they do not edit these.
- Version semantics (ADR-010): a version row is immutable, version numbers are unique per file and
  never reused, a restore moves `files.current_version_id` and copies nothing, and history is
  readable by the owner and by an active share while restore is owner-only.
- Recycle-bin semantics (ADR-010): `DELETE` moves an item to the bin for
  `cloudvault.retention.trash-ttl`; a deleted folder is one bin entry; restore is owner-only and
  restores the whole subtree; purge removes rows first and objects afterwards, deletes the shares
  and ends the upload sessions that pointed at the item.
- Sharing semantics (ADR-009, ADR-010): only a token's SHA-256 is stored and the raw token is
  returned exactly once; `DOWNLOAD` includes `VIEW`; mutations stay owner-only; every dead link
  answers the same `404 share.not_found`; a download URL is issued only after authorisation; no
  authorisation decision is cached or carried in a token; a share on an item in the bin is inactive
  — including a share made directly on a file and including the version history — a restore makes
  still-active shares work again and a purge deletes them.
- `StorageProvider` is the only storage abstraction; object keys are `objects/<uuid>` and never
  contain a user file name; presigned URLs are issued only after authorisation and are scoped to
  one object and one action.
- Quota semantics: reserve on creation, release exactly once on abort/expiry/failure, turn into
  usage on completion; `used_bytes` is the sum of the sizes of every stored version of every file
  the user still has, the bin included, and only a purge subtracts from it;
  `used_bytes + reserved_bytes <= quota_bytes` is enforced in the database.
- PostgreSQL is authoritative for everything; Redis holds only disposable state and its key layout
  (`cv:cache:*`, `cv:rl:*`, `cv:upload:*`) follows ADR-008. No authorisation decision is cached.
- The refresh-cookie attributes (`HttpOnly`, `SameSite=Lax`, path `/api/v1/auth`) and the rule
  that only token hashes are stored.
- Job-queue semantics (ADR-011): the states `READY`/`RUNNING`/`RETRY`/`DONE`/`FAILED`, one claim
  per job (`FOR UPDATE SKIP LOCKED`), a lease that is a time and a fencing token, a stale worker
  that changes nothing and gets a `LeaseLostException`, backoff
  `min(retry-max, retry-base × 2^(attempt − 1))`, terminal `FAILED` at `max-attempts`, one
  unfinished job per `dedupe_key`, and no Redis in the queue. Job type names are stored as strings
  and are never renamed.
- Reconciliation never deletes an object or aborts a multipart upload that a `file_versions` row or
  an ACTIVE/FINALIZING upload session refers to, a key that is not `objects/<uuid>`, or anything
  younger than `cloudvault.jobs.orphan-grace`.
- A `file_versions` row stays immutable; the server's own checksum and detected content type live
  in `file_version_metadata`, one row per version.
- Cursor strings are opaque to clients; the internal encoding may change, the behaviour may not.
- Virtual root addressing (`root` path segment, `id: null`, name `My Drive`) and the PATCH rule that
  an omitted field is unchanged while an explicit `null` moves an item to the root.

## Next task

Implement **Phase 10 — Frontend foundation** from `docs/phases/phase-10.md`: a React + TypeScript
SPA in `frontend/` (the directory does not exist yet) that builds, lints and type-checks in CI,
with routing, the app layout, a typed API client generated from or checked against the backend's
OpenAPI document, and sign-in, registration, sign-out and expired-session handling that work end
to end against the API. The access token stays in memory and is renewed through the `cv_refresh`
cookie. Read `docs/PROJECT_SPEC.md` §6 (API contract), §9 (frontend pages) and §10, the "Try the
API" section of `README.md`, and ADR-001 (bearer access token + HttpOnly refresh cookie), ADR-003
(API conventions) and ADR-008 (what a client may assume about the Redis-backed features) first.
Phase 10 adds a Node toolchain and a frontend job to `.github/workflows/ci.yml`; it does not change
the backend contract. The exit gate is build/lint/type-check plus route smoke tests.

## Acceptance criteria (Phase 9)

- [x] BackgroundJob rows are claimed with `SELECT ... FOR UPDATE SKIP LOCKED`, leased, retried with
      backoff and marked terminal — `JobQueueIT.aJobIsHandedToExactlyOneWorker`,
      `JobQueueIT.twoWorkersPollingAtOnceNeverGetTheSameJob`,
      `JobQueueIT.aFailedRunComesBackAfterABackoff`,
      `JobQueueIT.theBackoffDoublesPerAttemptAndIsCapped`,
      `JobQueueIT.aJobThatUsedUpItsAttemptsFailsForGood`,
      `MigrationIT.jobConstraintsAreEnforced`.
- [x] Workers heartbeat long jobs; a stale worker cannot finalise work it no longer owns —
      `JobQueueIT.aHeartbeatKeepsALongRunningJob`,
      `JobQueueIT.aWorkerWhoseLeaseExpiredCannotChangeAJobAnotherWorkerTookOver`,
      `JobQueueIT.aLostLeaseEndsTheRunAndRecordsNothing`,
      `StorageReconciliationIT.aLostLeaseStopsTheSweepBeforeAnythingIsDeleted`.
- [x] Cleanup, orphan reconciliation, checksum/metadata extraction and quota repair jobs exist and
      are idempotent — `StorageReconciliationIT`, `ChecksumExtractionIT`
      (`runningTheJobAgainMeasuresNothingTwice`), `QuotaRepairIT`
      (`runningTheJobAgainFindsNothingLeftToRepair`), `AuditRollupIT`
      (`recomputingReplacesTheCountInsteadOfAddingToIt`), `PeriodicJobsIT`
      (`uploadCleanupRunsAsAJob`, `trashPurgeRunsAsAJob`, `everyDueJobIsRunOncePerPoll`).
- [x] Redis may hint or coordinate but is never the only record of pending work — the queue is a
      PostgreSQL table and no job code touches Redis (ADR-011).
- [x] Crash/restart and duplicate-execution tests pass —
      `JobQueueIT.aJobThatWasRunningWhenTheProcessDiedIsRunAgain`,
      `JobQueueIT.aJobWhoseWorkerDiedOnItsLastAttemptIsFailedInsteadOfLooping`,
      `JobQueueIT.twoWorkersPollingAtOnceNeverGetTheSameJob`, and the idempotency tests above;
      252 tests green in both CI database modes.
