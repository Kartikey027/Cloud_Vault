# CloudVault — Multi-Agent Implementation Blueprint

**Version:** 1.1 (2026-12-06 — see §18 Document history)  
**Stack:** Java 21 · Spring Boot 4.2 · React + TypeScript · PostgreSQL · Redis · MinIO/S3 · Docker  
**Purpose:** A durable specification for building CloudVault with multiple AI coding agents, including phase boundaries, acceptance criteria, and context-reset handoffs.  
**Constraint:** Redis is included. Kafka is deliberately excluded.

---

## 1. Product Definition

CloudVault is a secure multi-user file storage and sharing service. Users upload, organize, preview, version, and share files. Binary objects live in object storage; metadata and authorization live in PostgreSQL. Redis supports short-lived coordination, caching, rate limiting, and ephemeral state—not the source of truth.

### MVP user journeys

1. Register/sign in and manage account.
2. Create folders; browse, search, rename, move, and delete files.
3. Upload files using resumable multipart/chunk protocol; recover after network interruption.
4. Download files after authorization; use short-lived presigned URLs where appropriate.
5. Share a file/folder with a user or through a revocable, expiring link.
6. View file versions and restore an earlier version.
7. See upload status, storage quota, and activity history.

### Out of scope for initial release

- Google-Drive-grade simultaneous document editing.
- End-to-end encryption with client-held keys (future design; do not claim E2E encryption).
- Public anonymous unlimited uploads, antivirus guarantees, and global CDN optimization.
- Microservices: begin as a modular monolith.

---

## 2. Architecture and Boundaries

| Component | Responsibility | Persistence |
|---|---|---|
| React SPA | UI, upload client, route guards, resumable upload state | Browser state; avoid long-lived secrets in localStorage |
| Spring Boot modular monolith | Auth, users, files, folders, upload sessions, shares, quota, audit | PostgreSQL |
| Object storage | Binary chunks/assembled objects, immutable version objects | MinIO locally; S3-compatible deployment |
| Redis | Rate limits, short-lived upload coordination, cache, distributed lease where justified, ephemeral status | Redis; disposable/reconstructable |
| PostgreSQL | Authoritative metadata, permissions, quotas, upload state, versions, audit | Durable DB |
| Worker executor | Assembly, checksum, cleanup, metadata extraction; bounded async jobs | DB job table + Redis coordination; no Kafka |

**Request flow:** Browser → Spring REST API → PostgreSQL for metadata/authorization. Binary data moves browser ↔ object storage via presigned URLs where supported. Redis is not a substitute for database constraints or durable workflow state.

### Suggested packages

```text
com.cloudvault
  common       (errors, ids, clock, pagination)
  config       (security, storage, redis, cors)
  identity     (users, auth, sessions)
  drive        (folders, files, listing, search)
  upload       (sessions, chunks, finalize, recovery)
  storage      (StorageProvider, MinioStorageProvider, S3StorageProvider)
  sharing      (permissions, share links)
  versions     (version history, restore)
  quota        (reservation, accounting)
  jobs         (durable background tasks, workers)
  audit        (activity events)
  admin        (health, metrics, abuse controls)
```

---

## 3. Core Data Model

Use Flyway migrations. Enforce ownership and uniqueness in PostgreSQL. Do not trust client-supplied owner IDs. Store share-token hashes, not raw tokens. Use random opaque object keys; never use user filenames as storage paths.

| Entity | Key fields / constraints |
|---|---|
| User | `id UUID`, normalized unique email, password_hash, status, created_at |
| Folder | id, owner_id, parent_id nullable, name, created_at; owner+parent+normalized_name uniqueness |
| File | id, owner_id, folder_id, display_name, current_version_id, state, created_at, deleted_at |
| FileVersion | id, file_id, version_number, unique object_key, size_bytes, sha256, content_type, created_at; unique(file_id, version_number) |
| UploadSession | id, user_id, target_folder_id, intended_name, total_size, chunk_size, expected_checksum, state, expires_at, reservation_id |
| UploadPart | upload_session_id, part_number, object_key/storage part token, size, checksum; unique(session, part) |
| Share | id, resource_type, resource_id, creator_id, recipient_email nullable, token_hash nullable, permission, expires_at, revoked_at |
| QuotaAccount | unique user_id, quota_bytes, used_bytes, reserved_bytes, version |
| AuditEvent | id, actor_id, action, resource_type, resource_id, metadata_json, created_at |
| BackgroundJob | id, type, payload, state, attempts, next_run_at, lease_until, last_error |

---

## 4. Security and Invariants

- Every file/folder operation verifies ownership or explicit share permission server-side. UI hiding is not authorization.
- Normalize names/emails consistently; reject path traversal and unsafe object-key construction.
- Set upload size, chunk size, total quota, allowed content policy, and request rate limits.
- Validate actual file signatures where practical; browser content-type is untrusted.
- Presigned URLs are short-lived and scoped to one object/action, generated only after authorization.
- Never expose MinIO/S3 credentials to the browser.
- Use Argon2id or BCrypt; TLS in deployment; secure cookies if cookie auth; CSRF protection where applicable; strict CORS.
- Use parameterized SQL/JPA; prevent IDOR; audit sharing and destructive actions.
- Redis locks are coordination aids, not sole correctness controls.
- Deletion is staged: mark metadata deleted, then asynchronously remove objects after retention/undo policy.

---

## 5. Redis Design

| Use | Key pattern | TTL / behavior | Correctness rule |
|---|---|---|---|
| Metadata cache | `cv:filemeta:{fileId}` | 30–120 seconds; invalidate on updates | Cache-aside; PostgreSQL authoritative |
| Rate limit | `cv:rl:{userId}:{route}:{window}` | Window + small buffer | Atomic Lua script or Redis atomic primitive; define failure policy |
| Upload ephemeral coordination | `cv:upload:{sessionId}:coord` | Short TTL, renew while active | DB upload state remains durable |
| Worker lease | `cv:job:{jobId}:lease` | Short lease, renew, fencing token if needed | DB claim/lease durable; stale workers cannot finalize |
| Presence/progress (optional) | `cv:upload:{sessionId}:progress` | Seconds/minutes | Ephemeral only; reconstruct or poll |
| Idempotency cache (optional) | `cv:idem:{userId}:{key}` | Bounded TTL | Persist business idempotency record/result in DB |

Do not cache authorization decisions for long periods. Redis Pub/Sub is at-most-once and not durable; use it only for ephemeral notifications. Reliable internal jobs can use PostgreSQL `BackgroundJob` with claim/lease/retry; Redis can coordinate workers but must not be the only record of pending work.

---

## 6. Initial API Contract

| Method / endpoint | Purpose |
|---|---|
| `POST /api/v1/auth/register` | Create account |
| `POST /api/v1/auth/login` | Authenticate |
| `POST /api/v1/auth/logout` | Invalidate session/refresh token |
| `POST /api/v1/auth/refresh` | Rotate refresh token, issue new access token (added in v1.1, ADR-001) |
| `GET /api/v1/me` | Current user/profile/quota |
| `POST /api/v1/folders` | Create folder |
| `GET /api/v1/folders/{id}/children` | List contents; cursor pagination |
| `GET /api/v1/folders/root/children` | List the user's drive root (added in v1.1, ADR-002) |
| `PATCH /api/v1/folders/{id}` | Rename/move folder |
| `DELETE /api/v1/folders/{id}` | Soft-delete folder |
| `POST /api/v1/uploads` | Create upload session and reserve quota |
| `PUT /api/v1/uploads/{id}/parts/{partNo}` | Upload chunk via API or issue presigned part URL |
| `GET /api/v1/uploads/{id}` | Get parts/state for resume |
| `POST /api/v1/uploads/{id}/complete` | Validate parts, finalize object, commit metadata |
| `POST /api/v1/uploads/{id}/abort` | Abort and release reservation |
| `GET /api/v1/files/{id}/download` | Authorize and return redirect/presigned URL |
| `PATCH /api/v1/files/{id}` | Rename/move |
| `DELETE /api/v1/files/{id}` | Soft-delete |
| `GET /api/v1/files/{id}/versions` | List versions |
| `POST /api/v1/files/{id}/versions/{versionId}/restore` | Restore version |
| `POST /api/v1/shares` | Create share |
| `GET /api/v1/shares/{token}` | Resolve share after token validation |
| `DELETE /api/v1/shares/{id}` | Revoke share |
| `GET /api/v1/search?q=` | Search authorized metadata |
| `GET /api/v1/activity` | Paginated audit activity |

Use consistent DTOs, validation, RFC-7807-style errors, request IDs, cursor pagination, and OpenAPI. Define API contracts before parallel frontend/backend work.

---

## 7. Upload Workflow (Critical)

1. Client requests upload session with filename, size, checksum if known, target folder, and desired chunk size.
2. Server authenticates, checks folder permission, file size policy, quota and active-upload limits; reserves bytes transactionally in PostgreSQL.
3. Server creates durable UploadSession and returns session ID, chunk strategy, expiry, and upload instructions.
4. Client uploads chunks. For S3 multipart, backend creates multipart upload and signs part URLs; browser uploads directly to storage. For MinIO local development, verify CORS and multipart support.
5. Client retries failed parts with bounded exponential backoff; parts are idempotent by upload ID + part number and checksum.
6. Client asks to complete. Server validates required parts, sizes/checksums, and session state; completion is idempotent.
7. Object storage assembles multipart object. Server verifies final checksum/size and writes File + FileVersion + quota accounting in a DB transaction, changing session state to COMPLETED.
8. If storage completion succeeds but DB commit fails, reconciliation detects orphan object/session and retries metadata commit or safely removes orphan.
9. Abort/expiry releases reservation and aborts multipart upload. Cleanup worker handles abandoned sessions.

Avoid loading all chunks into application memory. Stream data or use direct-to-object-storage multipart upload. Define chunk size and concurrency limits; measure rather than assume.

---

## 8. Background Jobs Without Kafka

- Use PostgreSQL `BackgroundJob` table with READY/RUNNING/RETRY/FAILED/DONE states.
- Workers claim jobs in short transactions using `SELECT ... FOR UPDATE SKIP LOCKED`, set `lease_until`, and increment attempts.
- Process outside transaction; heartbeat/renew lease if long-running.
- On success mark DONE; on failure calculate backoff and schedule `next_run_at`; terminal failures go to FAILED.
- Redis may provide fast wake-up hints or short lease, but periodic DB polling prevents lost work.
- Jobs: multipart cleanup, orphan-object reconciliation, checksum/metadata extraction, quota repair, deleted-object purge, audit aggregation.

---

## 9. Frontend Pages

| Page | Components |
|---|---|
| Auth | Register, login, logout, expired-session handling |
| Drive | Folder tree, breadcrumb, grid/list, sort, cursor pagination |
| Upload manager | Dropzone, per-file progress, pause/retry/resume, cancel, checksum/error states |
| File details | Preview/download, metadata, versions, sharing, activity |
| Share dialog | Recipients, permission level, expiration, revoke, copy link |
| Storage settings | Quota usage, large files, deleted items |
| Admin/ops (restricted) | Failed jobs, upload sessions, cleanup status, metrics; no user content by default |

Use React Query/TanStack Query or equivalent for server state, typed API client generated from OpenAPI if practical, and component-level loading/empty/error states. Upload progress is client-side; server state is queried to recover after refresh.

---

## 10. Phased Build Plan (Agent-Sized)

| Phase | Scope | Deliverable / exit gate |
|---|---|---|
| 0 — Constitution & repo | Architecture, conventions, repo skeleton, ADRs | README, architecture docs, layout, CI skeleton |
| 1 — Backend foundation | Spring Boot, profiles, migrations, error model, health, OpenAPI | App starts; migration and integration test pass |
| 2 — Identity & security | Registration/login, auth, current user, security config | Auth tests; no unauthenticated private endpoints |
| 3 — Drive metadata | Folders/files metadata, ownership, listing, rename/move/delete, pagination | DB-backed integration tests and authorization cases |
| 4 — Object storage adapter | StorageProvider interface, MinIO local, bucket setup, presigned operations | Upload/download smoke test; credentials server-side |
| 5 — Upload sessions | Create/resume/parts/complete/abort, quota reservations, checksums | Retry/resume/duplicate completion tests; no whole-file buffering |
| 6 — Redis integration | Cache-aside, rate limiting, ephemeral coordination, Redis config/tests | TTL/invalidation and rate-limit tests; Redis outage behavior documented |
| 7 — Sharing & permissions | Recipients, link token hashes, expiry/revoke, download authorization | Permission matrix tests; revoked/expired links fail |
| 8 — Versions & recycle bin | Immutable version objects, restore, soft delete/retention | Restore test and quota accounting invariant |
| 9 — Durable worker system | DB job queue, lease, retries, cleanup/reconciliation | Crash/restart and duplicate-job idempotency tests |
| 10 — Frontend foundation | React/TS, routing, typed API, auth UX, layout | Build/lint and route smoke tests |
| 11 — Drive UI & uploads | Folder views, upload manager, resume, progress, file actions | E2E upload, refresh-resume, download |
| 12 — Sharing/version UI | Share dialog, version history, restore, activity | UI tests against permission scenarios |
| 13 — Hardening | Threat review, tests, metrics, logs, load tests, accessibility | Security checklist, documented performance baseline |
| 14 — Deployment & demo | Docker Compose, CI/CD, production config, demo seed | Reproducible deploy, README, architecture diagram, demo script |

Sequential phases should respect dependencies. Parallelize only explicitly independent work. Each agent reads constitution/status and phase prompt before editing.

---

## 11. Multi-Agent Operating Protocol

Use one coordinator/owner agent to maintain integration and status. Agents should not independently redesign shared contracts or overwrite one another's files.

### Rules for every agent

- First read `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/STATUS.md`, `docs/DECISIONS.md`, and the assigned phase prompt.
- Implement only assigned phase and explicitly listed files. If another phase must change, propose contract/ADR change instead of silently editing.
- Inspect existing code before writing. Do not regenerate or replace repository wholesale.
- Follow package names, API conventions, DTOs, migrations, and storage interfaces.
- Never add Kafka or another broker without explicit approval.
- Do not claim tests pass unless run; report exact commands and outcomes.
- Add unit/integration tests for behavior and security invariants.
- Keep secrets out of source control; update `.env.example`, never commit `.env`.
- At handoff update `STATUS.md` and report files changed, decisions, tests, known issues, next task.
- Commit in small coherent commits; coordinator reviews integration.

### Context-reset handoff template

```text
PROJECT: CloudVault
CURRENT PHASE: [number and title]
PHASE STATUS: [not started / in progress / blocked / complete]
LAST VERIFIED COMMIT: [hash]
CURRENT BRANCH: [name]
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: [concise bullets]
FILES CHANGED: [paths]
TESTS RUN: [commands + pass/fail]
KNOWN BUGS / RISKS: [specific]
CONTRACTS THAT MUST NOT CHANGE: [API/schema/interfaces]
NEXT TASK: [one precise task]
ACCEPTANCE CRITERIA: [observable criteria]
DO NOT: introduce Kafka, rewrite completed phases, invent test results, or change public contracts without an ADR.
```

### Agent phase prompt template

```text
You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase [N: name]. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.
Acceptance criteria: [paste phase criteria].
At completion report changed files, commands/tests and results, unresolved issues, and exact next phase.
Do not fabricate tests or silently change architecture.
```

---

## 12. Quality Gates

| Area | Minimum gate |
|---|---|
| Backend | Unit + integration tests; Testcontainers for PostgreSQL/Redis where practical |
| Security | IDOR tests; share expiry/revoke; upload limits; rate limits; secret scan |
| Uploads | Streaming/direct multipart; retries; resume; duplicate completion; abort; orphan recovery |
| Data integrity | Quota reserved/used never negative; version uniqueness; idempotent finalization |
| Redis | Cache invalidation; TTL; rate-limit atomicity; explicit outage behavior |
| Workers | Lease expiry, retry, duplicate execution, process restart tests |
| Frontend | Lint/typecheck, error states, keyboard/accessibility, upload recovery |
| Ops | Structured logs, correlation ID, metrics, health/readiness, backup/restore notes |

---

## 13. Suggested Repository Layout

```text
cloudvault/
  backend/
    src/main/java/com/cloudvault/...
    src/main/resources/db/migration/
    src/test/
  frontend/
    src/app/
    src/features/{auth,drive,upload,sharing,versions}/
    src/components/
  infra/
    docker-compose.yml
    minio/
    prometheus/
  docs/
    PROJECT_SPEC.md
    ARCHITECTURE.md
    STATUS.md
    DECISIONS.md
    phases/
      phase-00.md ... phase-14.md
  .env.example
  README.md
```

---

## 14. First Milestone — Definition of Done

- Local Docker Compose starts PostgreSQL, Redis, MinIO, backend and frontend.
- User can register and log in.
- User can create folder, upload a file, refresh browser, see it, and download it.
- Upload resumes after interruption for supported multipart flow.
- Another user cannot access file by guessing its ID.
- Quota is reserved/finalized transactionally; abort/expiry releases it.
- Redis cache and rate limit are tested; PostgreSQL remains source of truth.
- Automated tests and setup instructions let a new developer/agent reproduce the milestone.

---

## 15. Architecture Decisions to Record (ADRs)

- Authentication transport: secure HttpOnly cookie vs bearer access token + refresh token; document CSRF/XSS tradeoffs.
- Direct-to-object-storage multipart vs API-proxied streaming; prefer direct multipart when supported.
- Folder semantics: prevent cycles; define move/delete and recursive behavior.
- Quota policy: count current versions only or all retained versions; define reservation accounting.
- Share policy: link token entropy, permission levels, expiration defaults, download limits.
- Object deletion/retention: immediate vs recycle-bin retention; orphan cleanup grace period.
- Redis outage: features fail closed (rate limits/auth-sensitive) vs degrade (cache bypass).

---

## 16. Build Order Advice

Do not begin with Kubernetes, microservices, fancy previews, or AI features. First make **upload → persist metadata → authorize → download** reliable.

The most valuable engineering work is the upload state machine, quota invariants, object/DB consistency, authorization, and recovery after partial failures. Add polish only after these invariants hold.

---

## 17. Versioning and Change Control

Treat this document as v1.0 of the project contract. When a design changes, record an ADR with context, decision, alternatives, consequences, and date; update this specification and status. The next agent follows the latest accepted ADR, not a stale prompt.

---

## 18. Document History

| Version | Date | Change |
|---|---|---|
| 1.0 | — | Initial multi-agent blueprint. |
| 1.1 | 2026-12-06 | Recorded the concrete backend stack (Spring Boot 4.2, Java 21). Added `POST /api/v1/auth/refresh` (ADR-001) and `GET /api/v1/folders/root/children` (ADR-002). No other contract changes; all other sections are unchanged from v1.0. |
