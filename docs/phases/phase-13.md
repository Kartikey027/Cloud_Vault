# Phase 13 — Hardening

**Status:** not started  
**Depends on:** Phase 12  
**Scope (PROJECT_SPEC §10):** Threat review, tests, metrics, logs, load tests, accessibility  
**Exit gate:** Security checklist, documented performance baseline

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 13: Hardening. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- A threat review is recorded and its findings are fixed or tracked; the security checklist is complete.
- IDOR, share expiry/revoke, upload limits, rate limits and a secret scan are covered by automated checks.
- Metrics, structured logs with correlation ids, health/readiness and backup/restore notes exist.
- Load tests establish a documented performance baseline for upload and listing.
- Accessibility and keyboard support are verified for the main flows.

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
