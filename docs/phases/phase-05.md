# Phase 5 — Upload sessions

**Status:** complete (2026-12-06)  
**Depends on:** Phase 4  
**Scope (PROJECT_SPEC §10):** Create/resume/parts/complete/abort, quota reservations, checksums  
**Exit gate:** Retry/resume/duplicate completion tests; no whole-file buffering

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 5: Upload sessions. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Upload sessions can be created, resumed, completed and aborted; parts are idempotent by session and part number.
- Quota is reserved transactionally on creation and released on abort, expiry and failure; reserved + used never exceeds quota.
- Completion validates parts, sizes and checksums, is idempotent, and writes File + FileVersion atomically.
- Data is streamed or uploaded directly to object storage; the application never buffers a whole file.
- Retry, resume and duplicate-completion tests pass; a storage/DB inconsistency is reconcilable.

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
