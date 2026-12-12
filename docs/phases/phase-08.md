# Phase 8 — Versions & recycle bin

**Status:** complete (2026-12-06)  
**Depends on:** Phase 7  
**Scope (PROJECT_SPEC §10):** Immutable version objects, restore, soft delete/retention  
**Exit gate:** Restore test and quota accounting invariant

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 8: Versions & recycle bin. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Each upload creates an immutable version object; version numbers are unique per file.
- Version history can be listed and an earlier version restored.
- Soft-deleted items are retained for a defined window, can be restored, and are purged afterwards.
- Quota accounting stays correct across delete, restore and version changes.
- Restore tests and the quota invariant test pass.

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
