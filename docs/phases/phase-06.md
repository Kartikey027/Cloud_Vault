# Phase 6 — Redis integration

**Status:** not started  
**Depends on:** Phase 5  
**Scope (PROJECT_SPEC §10):** Cache-aside, rate limiting, ephemeral coordination, Redis config/tests  
**Exit gate:** TTL/invalidation and rate-limit tests; Redis outage behavior documented

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 6: Redis integration. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Metadata cache is cache-aside with a short TTL and is invalidated on every update; PostgreSQL stays authoritative.
- Rate limiting is atomic and has a documented failure policy.
- Upload coordination and worker hints use short-lived keys that can be reconstructed.
- Behaviour during a Redis outage is documented and tested (degrade or fail closed, per feature).
- TTL, invalidation and rate-limit tests pass.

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
