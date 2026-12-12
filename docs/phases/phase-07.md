# Phase 7 — Sharing & permissions

**Status:** complete (2026-12-06)  
**Depends on:** Phase 6  
**Scope (PROJECT_SPEC §10):** Recipients, link token hashes, expiry/revoke, download authorization  
**Exit gate:** Permission matrix tests; revoked/expired links fail

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 7: Sharing & permissions. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- Files and folders can be shared with a user or through a link; only token hashes are stored.
- Links expire and can be revoked; expired and revoked links fail closed.
- Every operation checks ownership or explicit share permission server-side (UI hiding is not authorisation).
- Downloads are authorised before a presigned URL is issued; sharing actions are audited.
- The permission matrix is covered by tests.

At completion report changed files, commands/tests and results, unresolved issues, and exact next phase.
Do not fabricate tests or silently change architecture.

## Result

Implemented on `arena/c3d94cc9-cloud-vault` and verified in GitHub Actions: 180 tests in both
database modes, 0 failures, 0 errors, 0 skipped.

- **Model** — `V5__shares.sql` and `sharing/domain/` (`Share`, `ShareResourceType`,
  `SharePermission`). A share names one user (`recipient_email`) or carries a link token
  (`token_hash`); a CHECK constraint allows exactly one of the two, and a partial unique index
  allows one live share per resource and recipient.
- **Tokens** — `sharing/service/ShareTokens.java`: 32 random bytes, Base64URL without padding
  (43 characters), stored only as SHA-256. The raw token is returned once by `POST /api/v1/shares`
  and never logged; `common/RequestPaths.java` redacts the token segment of a share path.
- **Service** — `sharing/service/ShareService.java` (create, list own, list received, revoke,
  resolve, link children, link download) and `sharing/service/ShareAccessService.java`, the single
  dependency the drive module uses. Expiry defaults to 7 days for links, is rejected in the past
  and capped at 365 days; revocation is creator-only and idempotent.
- **Live authorisation** — `sharing/repository/ShareQueryRepository.java` evaluates ownership or
  share permission against the current rows on every request, with a recursive CTE for folder
  shares. Nothing is cached and nothing is copied into a token. Listings of shared folders and
  search results are read straight from PostgreSQL (amends ADR-008).
- **Downloads** — `FileDownloadService.issue` authorises before a presigned URL is minted:
  `403 share.download_not_allowed` for a `VIEW` share, `404` for anything else.
- **Links fail closed** — unknown, revoked, expired and malformed tokens, and links to deleted
  items, all answer the same `404 share.not_found`. The link endpoints are public, rate limited by
  remote address (`share-link` scope) and reject a token used as a bearer token, header key or
  query parameter.
- **Audit** — `SHARE_CREATED` and `SHARE_REVOKED` are written in the same transaction as the
  change.
- **Decisions** — ADR-009: read-only `VIEW`/`DOWNLOAD`, 256-bit hashed link tokens, live
  authorisation, expiry defaults, revocation by timestamp, identical answers for dead links, no
  download limits beyond rate limits.
- **Tests** — `ShareTokensTest` 3 (unit), `RequestPathsTest` 2 (unit), `ShareIT` 9,
  `SharePermissionMatrixIT` 6, `LinkShareIT` 6, `LinkRateLimitIT` 1; `MigrationIT` (+1),
  `SecurityIT` (+1), `ListingCacheIT` (+1) and `RateLimitInterceptorTest` were extended.
- **Documentation** — `docs/ARCHITECTURE.md` §10, ADR-009, `docs/STATUS.md`, this file and
  `README.md`.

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
