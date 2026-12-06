# Phase 3 — Drive metadata

**Status:** complete (2026-12-06)  
**Depends on:** Phase 2  
**Scope (PROJECT_SPEC §10):** Folders/files metadata, ownership, listing, rename/move/delete, pagination  
**Exit gate:** DB-backed integration tests and authorization cases

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 3: Drive metadata. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Folders can be created, listed, renamed, moved and soft-deleted; files can be renamed, moved and soft-deleted.
- Listing is cursor-paginated, folders precede files, and sorting is stable.
- Folder names are unique per owner and parent; cycles are impossible; deleting a folder deletes its subtree.
- Another user cannot read or modify a resource by guessing its id (404).
- Search returns only the caller's live metadata; destructive actions are audited and visible in GET /api/v1/activity.
- DB-backed integration tests and authorization cases pass.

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
