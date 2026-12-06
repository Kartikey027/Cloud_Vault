# Phase 9 — Durable worker system

**Status:** not started  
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
