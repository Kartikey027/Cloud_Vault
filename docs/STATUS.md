# CloudVault — Status

> Updated at every phase handoff using the template in `docs/PROJECT_SPEC.md` §11.
> This file is the first thing the next agent should read after the specification.

```text
PROJECT: CloudVault
CURRENT PHASE: 7 — Sharing and permissions (Phases 0–7 complete)
PHASE STATUS: complete
LAST VERIFIED COMMIT: ce14870 (CI green: 180 tests in both database modes)
CURRENT BRANCH: arena/c3d94cc9-cloud-vault
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: see below
FILES CHANGED: see below
TESTS RUN: see below
KNOWN BUGS / RISKS: see below
CONTRACTS THAT MUST NOT CHANGE: see below
NEXT TASK: Phase 8 — Versions and recycle bin (docs/phases/phase-08.md)
ACCEPTANCE CRITERIA: see below
DO NOT: introduce Kafka, rewrite completed phases, invent test results, or change public contracts without an ADR.
```

## Phase status

| Phase | Status | Exit gate | Evidence |
|---|---|---|---|
| 0 — Constitution & repo | complete | README, architecture docs, layout, CI skeleton | `docs/`, `.github/workflows/ci.yml`, ADRs 001–005 |
| 1 — Backend foundation | complete | App starts; migration and integration test pass | `ApplicationHealthIT`, `MigrationIT`, `ErrorModelIT` |
| 2 — Identity & security | complete | Auth tests; no unauthenticated private endpoints | `AuthIT`, `SecurityIT` |
| 3 — Drive metadata | complete | DB-backed integration tests and authorization cases | `FolderIT`, `FileIT`, `ListingIT`, `ActivityIT` |
| 4 — Object storage adapter | complete | Upload/download smoke test; credentials server-side | `StorageProviderIT`, ADR-006 |
| 5 — Upload sessions | complete | Retry/resume/duplicate completion tests; no whole-file buffering | `UploadSessionIT`, `UploadQuotaIT`, `UploadRecoveryIT`, `DownloadIT`, ADR-007 |
| 6 — Redis integration | complete | TTL/invalidation and rate-limit tests; Redis outage behaviour documented and tested | `ListingCacheIT`, `ListingCacheTtlIT`, `RateLimitIT`, `RedisOutageIT`, ADR-008 |
| 7 — Sharing & permissions | complete | Permission matrix tests; revoked/expired links fail | `SharePermissionMatrixIT`, `LinkShareIT`, `ShareIT`, `LinkRateLimitIT`, ADR-009 |
| 8–14 | not started | — | prompts in `docs/phases/` |

Phases 0–3 were merged into `main` through PR #1; Phases 4–7 are on
`arena/c3d94cc9-cloud-vault`, which is a fast-forward of `main` plus four phases. No pull request
is open for them.

## Implemented

- **Phase 0** — repository layout, `README.md`, `docs/PROJECT_SPEC.md` (v1.1), `docs/ARCHITECTURE.md`,
  `docs/DECISIONS.md`, one prompt per phase, GitHub Actions CI with a two-leg database matrix and a
  check-run test report.
- **Phase 1** — Spring Boot 4.2 / Java 21 backend, `dev`/`test`/`prod` profiles, Flyway (`V1`),
  RFC 9457 problem documents with stable `code` and `requestId`, request-id filter, health probes,
  OpenAPI, strict JSON.
- **Phase 2** — registration, sign-in, refresh rotation with reuse detection, sign-out, `/api/v1/me`;
  HS256 access tokens (15 min) in `Authorization: Bearer`, opaque refresh tokens in an HttpOnly
  cookie with only their SHA-256 hash stored; BCrypt (cost 12); deny-by-default stateless security;
  per-request account check; `V2` (users, quota_accounts, auth_sessions, audit_events).
- **Phase 3** — folder create/list/rename/move/soft-delete (recursive subtree), file
  rename/move/soft-delete, keyset pagination with folders before files, search, activity feed;
  `V3` (folders, files); per-owner advisory lock for structural changes; audit events for every
  drive mutation.
- **Phase 4** — `StorageProvider` interface with an S3 implementation (AWS SDK v2 2.59.16), bucket
  created/verified at start-up, random opaque object keys (`objects/<uuid>`), multipart and
  presigned operations, storage errors mapped to `404 not_found` / `503 storage_error` without
  leaking endpoint, bucket or credentials. Local development and tests use Adobe S3Mock
  (`adobe/s3mock:5.2.3`) because MinIO's images were withdrawn — ADR-006.
- **Phase 5** — upload sessions (create, resume, parts through the API or a presigned URL,
  complete, abort), quota reserved transactionally on creation and released on abort, expiry and
  failure, completion that validates parts/sizes/checksums, is idempotent and writes File +
  FileVersion in one transaction, a scheduled sweeper that expires abandoned sessions and finishes
  interrupted finalizations, and an authorised download endpoint — ADR-007. `V4` adds
  `upload_sessions`, `upload_parts`, `file_versions` and the `files.current_version_id` foreign key.
- **Phase 6** — listing and search pages cached in Redis (cache-aside, 30 s TTL, invalidated per
  owner by a generation counter bumped after commit), atomic fixed-window rate limiting with four
  scopes that fails open, and short-lived upload-coordination hints — ADR-008,
  `docs/ARCHITECTURE.md` §9. Redis is excluded from the health endpoint; `RedisOutageIT` proves
  every feature degrades.
- **Phase 7** — read-only shares with one user (by normalised e-mail) or through a link (256-bit
  token, only its SHA-256 stored), `VIEW`/`DOWNLOAD` permissions, expiry (links default to 7 days,
  maximum 365 days) and creator-only revocation — ADR-009, `docs/ARCHITECTURE.md` §10. Every
  listing, search, download and mutation is authorised against the current rows on each request
  (nothing cached, no permission inside a token); a share on a folder covers its subtree and
  follows moves; downloads are authorised before a presigned URL is issued; unknown, revoked,
  expired and malformed links all answer the same `404 share.not_found`; creating and revoking a
  share are audited. `V5` adds `shares`. Search is no longer cached and shared folders are read
  uncached (amends ADR-008).

## Files changed

| Area | Paths |
|---|---|
| Migrations | `backend/src/main/resources/db/migration/V1__baseline.sql` … `V5__shares.sql` |
| Configuration | `backend/pom.xml`, `backend/src/main/resources/application*.yml`, `.env.example`, `infra/docker-compose.yml` |
| Shared | `backend/src/main/java/com/cloudvault/common/`, `…/config/` |
| Identity | `backend/src/main/java/com/cloudvault/identity/` |
| Drive | `backend/src/main/java/com/cloudvault/drive/` |
| Storage | `backend/src/main/java/com/cloudvault/storage/` |
| Upload | `backend/src/main/java/com/cloudvault/upload/` |
| Versions / quota | `backend/src/main/java/com/cloudvault/versions/`, `…/quota/` |
| Cache | `backend/src/main/java/com/cloudvault/cache/` |
| Rate limiting | `backend/src/main/java/com/cloudvault/ratelimit/` |
| Sharing | `backend/src/main/java/com/cloudvault/sharing/` |
| Audit | `backend/src/main/java/com/cloudvault/audit/` |
| Tests | `backend/src/test/java/com/cloudvault/` |
| CI | `.github/workflows/ci.yml`, `.github/scripts/ci_report.py` |
| Docs | `README.md`, `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/DECISIONS.md`, `docs/STATUS.md`, `docs/phases/` |

## Tests run

The authoring sandbox has no JDK, Maven or Docker and cannot reach Maven Central, so nothing was
run locally. Verification happened in GitHub Actions (workflow `CI`).

| Command (run by CI) | Commit | `CLOUDVAULT_TEST_DB` | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | `ce14870` | `testcontainers` (`postgres:18-alpine` + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | 180 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | `ce14870` | `embedded` (PostgreSQL binaries + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | 180 run, 0 failures, 0 errors, 0 skipped |

Reports are the `backend-test-report (<mode>)` check runs on the commit (testcontainers
`146189160280`, embedded `146188960160`). To reproduce locally: `cd backend && mvn verify`
(auto mode), or `CLOUDVAULT_TEST_DB=embedded mvn verify` without Docker — the object-storage and
Redis tests are then skipped, so use Docker to reproduce the counts above.

Test executions per class: `ApplicationHealthIT` 4, `ErrorModelIT` 6, `MigrationIT` 9, `AuthIT` 15,
`SecurityIT` 10, `FolderIT` 20 (13 tests, one of them parameterised over 7 names), `FileIT` 6,
`ListingIT` 11, `ActivityIT` 5, `StorageProviderIT` 11, `UploadSessionIT` 21, `UploadQuotaIT` 3,
`UploadRecoveryIT` 5, `DownloadIT` 4, `ListingCacheIT` 7, `ListingCacheTtlIT` 1,
`RateLimitInterceptorTest` 2 (unit), `RateLimitIT` 2, `RateLimitWindowIT` 1, `AuthRateLimitIT` 1,
`UploadRateLimitIT` 1, `RedisOutageIT` 4, `UploadCoordinationIT` 4, `ShareTokensTest` 3 (unit),
`RequestPathsTest` 2 (unit), `ShareIT` 9, `SharePermissionMatrixIT` 6, `LinkShareIT` 6,
`LinkRateLimitIT` 1.

Commits of this phase: `7b617e6` (implementation), `a204241` (test compile errors), `8df1963`
(the literal `/shares/received` route was redacted as if it were a token), `9823849` (the expired
share was retired after the insert, so the partial unique index still saw it as live), `1b2899b`
(a Java text block strips the trailing space, so the composed SQL read `ANDs.revoked_at`),
`ca2a745` (a test assumed a second page where there was one item), `18cc645` (each cached test
context held ten connections, which exhausted the container's limit), `b752d82` (documentation
handoff), `ce14870` (the handoff commit was red on the embedded leg: `RateLimitIT` expected `429`
and got `200` with a one-minute window, so every rate-limit test now uses an hour-long window, the
test profile allows a 2 s Redis command timeout and the CI report shows limiter warnings). Every
commit before `ce14870` was red and was fixed; see `git log`. The commit that updates this file
changes documentation only.

## Known bugs / risks

- **Not run against the local Compose stack.** The application has only been exercised by CI
  against real PostgreSQL (container and embedded), S3Mock and Redis. The `dev` profile and
  `infra/docker-compose.yml` have not been started end to end by an agent.
- **A link token is a bearer capability.** Whoever holds the URL can read the item until it
  expires or is revoked. There are no password-protected links and no per-link download limits
  beyond the `share-link` rate limit (ADR-009 records this as a deliberate choice).
- **Shares are read-only.** There is no `EDIT` level, so a recipient cannot upload into, rename or
  delete a shared item; whether an `EDIT` level is needed is a Phase 8 decision.
- **Shares on deleted items are simply inactive.** A soft-deleted file or folder cannot be reached
  through a share. When Phase 8 adds restore and purge it must decide, and document, that a
  restored item makes its shares usable again and that a purge leaves share rows that point at
  nothing.
- **Search is no longer cached for anyone.** Every search now hits PostgreSQL, because its result
  depends on shares other users control. This is correct but costs load; revisit with the load
  tests in Phase 13.
- **A lost invalidation leaves stale listings for up to one TTL (30 s).** This happens only when
  Redis is unavailable at the moment a mutation commits. While Redis is unreachable nothing is
  read from the cache at all.
- **Rate limiting fails open, and there is no account lockout.** During a Redis outage the `auth`
  scope does not throttle sign-in attempts. Lockout or progressive delay belongs in Phase 13.
- **Rate limits are per remote address for anonymous callers.** Behind a reverse proxy every
  caller shares the proxy's address until forwarded headers are trusted (Phase 14); this also
  applies to the `share-link` scope.
- **A burst can reach twice the configured limit across a window boundary** (fixed windows). A
  fixed window can also end between two requests of the same test, which is why the rate-limit
  tests use an hour-long window and the `test` profile allows a 2 s Redis command timeout.
- **Stale cache generations are never deleted.** They expire by TTL, so a user who mutates
  constantly can leave a few generations of pages in Redis for up to 30 s.
- **S3Mock does not enforce presigned URLs** (signature, expiry, HTTP verb) and implements no
  bucket CORS. Scope and `X-Amz-Expires` are asserted at the application layer; browser-direct
  uploads must be verified against a stricter store in Phase 11. The API-proxied part upload is
  the fallback and is covered.
- **Object-storage and Redis tests need Docker.** Without it they are skipped, so a machine without
  Docker reports fewer tests rather than failing. The same is true of the sharing integration
  tests, which need object storage.
- **The `test` profile caps the connection pool at 3 per context.** A future test that needs many
  concurrent database connections must raise `spring.datasource.hikari.maximum-pool-size`.
- **Few unit tests.** Only `RateLimitInterceptorTest`, `ShareTokensTest` and `RequestPathsTest`;
  cursor encoding, name normalisation, chunk arithmetic and listing page assembly are covered
  through integration tests only.
- **Deleting a file does not reduce `used_bytes`.** Soft-deleted items keep their bytes until the
  recycle bin and retention rules exist (Phase 8).
- **A file row without a version answers `409 file.no_content`** on download. Only rows seeded by
  the Phase 3 tests are in that state; every file created through the API has a version.
- **Whole-object checksum verification reads the object once** at completion, when the client
  declared a SHA-256. For very large files this is a cost to revisit in Phase 13.
- **`limit` above 200 is capped silently** (per ADR-003 wording), rather than rejected.
- **Short search queries do not use the trigram index.** A query of fewer than 3 characters falls
  back to a scan of the caller's rows; revisit with load tests in Phase 13.
- **No maximum folder depth** (ADR-002 defers this to Phase 13).
- **Access tokens cannot be revoked individually** (ADR-001): sign-out revokes the refresh family
  and the access token expires within 15 minutes.
- **Audit rows are written on the request path.** Volume is low now; retention is a Phase 13 item.
- **Folder purge is not possible while an upload targets the folder** (`upload_sessions.
  target_folder_id` has no cascade); Phase 8 must remove sessions before purging.

## Contracts that must not change

- The API paths and methods in `docs/PROJECT_SPEC.md` §6, including the v1.1 additions
  `POST /api/v1/auth/refresh` and `GET /api/v1/folders/root/children`, and the share endpoints in
  `docs/ARCHITECTURE.md` §10.
- The error `code` values and the problem-document shape (`docs/ARCHITECTURE.md` §4), the
  upload/storage codes in `docs/ARCHITECTURE.md` §8, `429 rate_limited` with
  `X-RateLimit-Limit`, `X-RateLimit-Remaining` and `Retry-After`, and the sharing codes
  `share.not_found`, `share.already_exists` and `share.download_not_allowed`.
- The `users`, `quota_accounts`, `auth_sessions`, `audit_events`, `folders`, `files`,
  `file_versions`, `upload_sessions`, `upload_parts` and `shares` columns and constraints created
  by `V2`/`V3`/`V4`/`V5`; later phases add migrations, they do not edit these.
- Sharing semantics (ADR-009): only a token's SHA-256 is stored and the raw token is returned
  exactly once; `DOWNLOAD` includes `VIEW`; mutations stay owner-only; every dead link answers the
  same `404 share.not_found`; a download URL is issued only after authorisation; no authorisation
  decision is cached or carried in a token.
- `StorageProvider` is the only storage abstraction; object keys are `objects/<uuid>` and never
  contain a user file name; presigned URLs are issued only after authorisation and are scoped to
  one object and one action.
- Quota semantics: reserve on creation, release exactly once on abort/expiry/failure, turn into
  usage on completion; `used_bytes + reserved_bytes <= quota_bytes` is enforced in the database.
- PostgreSQL is authoritative for everything; Redis holds only disposable state and its key layout
  (`cv:cache:*`, `cv:rl:*`, `cv:upload:*`) follows ADR-008. No authorisation decision is cached.
- The refresh-cookie attributes (`HttpOnly`, `SameSite=Lax`, path `/api/v1/auth`) and the rule
  that only token hashes are stored.
- Cursor strings are opaque to clients; the internal encoding may change, the behaviour may not.
- Virtual root addressing (`root` path segment, `id: null`, name `My Drive`) and the PATCH rule that
  an omitted field is unchanged while an explicit `null` moves an item to the root.

## Next task

Implement **Phase 8 — Versions & recycle bin** from `docs/phases/phase-08.md`: immutable version
objects with unique version numbers per file, version listing and restore, a retention window for
soft-deleted items with restore and purge, and quota accounting that stays correct across delete,
restore and version changes. Read `docs/PROJECT_SPEC.md` §4 (security invariants), §6 (API
contract) and §10, `docs/ARCHITECTURE.md` §6, §8 and §10, and ADR-007 and ADR-009 first. Phase 8
must settle the open quota question in `docs/PROJECT_SPEC.md` §14 (quota for retained versions and
for items in the recycle bin), decide what happens to shares when an item is restored or purged,
and remove upload sessions that target a folder before purging it.

## Acceptance criteria (Phase 7)

- [x] Files and folders can be shared with a user or through a link; only token hashes are stored —
      `ShareIT.sharesWithAUserStoreTheNormalisedAddressAndNoToken` (normalised e-mail, no token on
      a user share), `ShareIT.linkSharesReturnTheTokenOnceAndStoreOnlyItsHash`,
      `ShareTokensTest`, `MigrationIT.shareConstraintsAreEnforced`, `LinkShareIT`.
- [x] Links expire and can be revoked; expired and revoked links fail closed —
      `LinkShareIT.revokedExpiredUnknownAndDeletedLinksFailClosed` (revoked, expired, unknown,
      wrong-length and deleted-target links all answer the same `404 share.not_found`),
      `ShareIT.revokingIsIdempotentAndAuditedOnce`, `SecurityIT.
      shareLinkEndpointsArePublicButEveryDeadLinkLooksTheSame`.
- [x] Every operation checks ownership or explicit share permission server-side —
      `SharePermissionMatrixIT` (owner, folder `VIEW`, folder `DOWNLOAD`, file `DOWNLOAD`,
      stranger, revoked, expired and deleted-target users against listing, download, search,
      "shared with me", share, revoke and every mutation).
- [x] Downloads are authorised before a presigned URL is issued; sharing actions are audited —
      `SharePermissionMatrixIT.aFolderViewerCanListButNotDownload` (`403
      share.download_not_allowed`), `aFolderDownloaderCanDownloadEverythingInside` and
      `aFileDownloaderGetsExactlyThatFile` (byte-exact downloads), `ShareIT` (`SHARE_CREATED` and
      `SHARE_REVOKED` in the same transaction).
- [x] The permission matrix is covered by tests — 180 tests green in both CI database modes.
