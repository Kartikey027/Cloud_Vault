# Phase 1 — Backend foundation

**Status:** complete (2026-12-06)  
**Depends on:** Phase 0  
**Scope (PROJECT_SPEC §10):** Spring Boot, profiles, migrations, error model, health, OpenAPI  
**Exit gate:** App starts; migration and integration test pass

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 1: Backend foundation. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- The application starts against PostgreSQL and applies Flyway migrations.
- The health endpoint reports UP without authentication; liveness and readiness probes respond.
- The OpenAPI document is served and lists the implemented endpoints.
- Errors are RFC 9457 problem documents with a stable code and a request id.
- An integration test proves the migration ran and the schema constraints hold.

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
