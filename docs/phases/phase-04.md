# Phase 4 — Object storage adapter

**Status:** complete (2026-12-06)  
**Depends on:** Phase 3  
**Scope (PROJECT_SPEC §10):** StorageProvider interface, MinIO local, bucket setup, presigned operations  
**Exit gate:** Upload/download smoke test; credentials server-side  
**Deviation:** the local/CI object store is Adobe S3Mock, not MinIO (images withdrawn in 2026) — see [ADR-006](../DECISIONS.md#adr-006--object-storage-s3-api-adapter-s3mock-as-the-local-store)

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 4: Object storage adapter. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- A StorageProvider interface hides the object store; a MinIO implementation works locally and is S3-compatible.
- Buckets are created and verified at start-up; object keys are random and opaque.
- Presigned URLs are short-lived and scoped to one object and action, and are issued only after authorisation.
- No storage credentials ever reach the browser.
- An upload/download smoke test passes.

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
