# Phase 11 — Drive UI & uploads

**Status:** not started  
**Depends on:** Phase 10  
**Scope (PROJECT_SPEC §10):** Folder views, upload manager, resume, progress, file actions  
**Exit gate:** E2E upload, refresh-resume, download

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 11: Drive UI & uploads. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Folder tree, breadcrumbs, grid/list views, sorting and cursor pagination work against the API.
- The upload manager shows per-file progress and supports pause, retry, resume and cancel; state survives a refresh.
- Rename, move and delete actions work and reflect server state.
- Downloads use authorised, short-lived URLs.
- An end-to-end test covers upload, refresh-resume and download.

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
