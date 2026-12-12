# Phase 9 — Durable worker system

**Status:** complete (verified at `a466423`)  
**Depends on:** Phase 8  
**Scope (PROJECT_SPEC §10):** DB job queue, lease, retries, cleanup/reconciliation  
**Exit gate:** Crash/restart and duplicate-job idempotency tests

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 9: Durable worker system. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- BackgroundJob rows are claimed with SELECT ... FOR UPDATE SKIP LOCKED, leased, retried with backoff and marked terminal.
- Workers heartbeat long jobs; a stale worker cannot finalise work it no longer owns.
- Cleanup, orphan reconciliation, checksum/metadata extraction and quota repair jobs exist and are idempotent.
- Redis may hint or coordinate but is never the only record of pending work.
- Crash/restart and duplicate-execution tests pass.

At completion report changed files, commands/tests and results, unresolved issues, and exact next phase.
Do not fabricate tests or silently change architecture.

## Read first

- `docs/PROJECT_SPEC.md` — product contract, API, data model, security invariants, agent protocol
- `docs/ARCHITECTURE.md` — how the system is built
- `docs/STATUS.md` — current state, last verified commit, known risks, next task
- `docs/DECISIONS.md` — accepted ADRs; record a new ADR before changing any contract

## Definition of done (every phase)

- Only the files this phase needs are changed; completed phases are not rewritten.
- Unit and integration tests for the new behaviour and its security invariants are added and pass.
- `docs/STATUS.md` is updated with the handoff template from PROJECT_SPEC §11.
- The exact commands run and their outcomes are reported; nothing is reported as passing unless it ran.

## Result

**What was built**

- `V7__background_jobs.sql`: `background_jobs` (type, state, dedupe key, attempts, `next_run_at`,
  `lease_token`, `lease_until`, `heartbeat_at`, `last_error`, timestamps), `file_version_metadata`
  and `audit_daily_rollups`.
- `com.cloudvault.jobs`: `JobType`; `JobRepository`, `ReconciliationRepository`,
  `VersionMetadataRepository`; `JobService`, `JobWorker`, `JobContext`, `JobHandler`,
  `JobClaim`, `LeaseLostException`; `StorageReconciliationService`,
  `ChecksumExtractionService`, `ContentTypes`, `QuotaRepairService`, `AuditRollupService`; six
  handlers.
- `StorageProvider.listObjects()` / `listMultipartUploads()` with paginated S3 implementations.
- `SchedulingConfig` now only announces jobs and polls the queue; `RetentionService` and
  `UploadMaintenanceService` gained a callback overload so a job can heartbeat between items.
- `cloudvault.jobs.*` configuration in `application.yml`, `application-test.yml` and
  `.env.example`; ADR-011; `docs/ARCHITECTURE.md` §12.

**Tests** (none could be run in the authoring sandbox; all were run by GitHub Actions)

| Command | Commit | Database mode | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | `a466423` | `testcontainers` | 252 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | `a466423` | `embedded` | 252 run, 0 failures, 0 errors, 0 skipped |

`JobQueueIT` (16) is the gate: one hand-out, two workers polling at once, lease expiry and
takeover, fencing, heartbeat, lost lease, retry with backoff, terminal failure, restart, dedupe,
pruning. `StorageReconciliationIT` (4), `ChecksumExtractionIT` (5), `QuotaRepairIT` (4),
`AuditRollupIT` (4), `PeriodicJobsIT` (3), `SchedulingConfigIT` (1), `SchedulingEnabledIT` (1) and
the unit test `ContentTypesTest` (5) cover the handlers and the scheduler; `MigrationIT` and
`StorageProviderIT` gained the new constraints and the listing operations.

**Commits:** `eb3dbc1` implementation, `bd91adf`, `af3136a`, `157e367`, `a466423` fixes, then the
documentation handoff. `docs/STATUS.md` lists the open risks (reconciliation reads the whole object
list into memory, one scheduler thread per instance, no admin view of jobs).

**Next phase:** Phase 10 — Frontend foundation (`docs/phases/phase-10.md`).
