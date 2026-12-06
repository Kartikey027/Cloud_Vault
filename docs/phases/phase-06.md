# Phase 6 — Redis integration

**Status:** complete (2026-12-06)  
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

## Result

Implemented on `arena/c3d94cc9-cloud-vault` and verified in GitHub Actions: 151 tests in both
database modes, 0 failures, 0 errors, 0 skipped.

- **Cache** — `cache/` (`MetadataCache`, `RedisMetadataCache`, `NoOpMetadataCache`, `CacheKeys`,
  `CacheConfig`). Cache-aside around listing and search with a 30 s TTL, invalidated per owner by
  a generation counter that is bumped after commit. `docs/ARCHITECTURE.md` §9.
- **Rate limiting** — `ratelimit/` (`RateLimiter`, `RedisRateLimiter`, `RateLimitInterceptor`,
  `RateLimitConfig`). Atomic fixed windows in one Lua script, four scopes, fail open.
- **Upload coordination** — `upload/service/UploadCoordination` with Redis and no-op
  implementations; short-lived hints returned by `GET /api/v1/uploads/{id}`.
- **Outage behaviour** — `RedisOutageIT` runs the whole class against a closed port: listings fall
  back to PostgreSQL, the limiter allows requests, hints are absent, health stays `UP`.
- **Deviation from the spec's key layout** (`cv:filemeta:{fileId}`): ADR-008 records why the
  listing cache is keyed by owner generation instead.
- **Tests** — `ListingCacheIT` 7, `ListingCacheTtlIT` 1, `RateLimitInterceptorTest` 2 (unit),
  `RateLimitIT` 2, `RateLimitWindowIT` 1, `AuthRateLimitIT` 1, `UploadRateLimitIT` 1,
  `RedisOutageIT` 4, `UploadCoordinationIT` 4.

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
