# Phase 14 — Deployment & demo

**Status:** not started  
**Depends on:** Phase 13  
**Scope (PROJECT_SPEC §10):** Docker Compose, CI/CD, production config, demo seed  
**Exit gate:** Reproducible deploy, README, architecture diagram, demo script

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 14: Deployment & demo. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Docker Compose starts PostgreSQL, Redis, MinIO, the backend and the frontend on a clean machine.
- CI/CD builds, tests and publishes images; production configuration is externalised and secret-free.
- Demo seed data and a demo script let a new user complete the first-milestone journeys.
- README, architecture diagram and runbooks are current.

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
