# CloudVault — Status

> Updated at every phase handoff using the template in `docs/PROJECT_SPEC.md` §11.
> This file is the first thing the next agent should read after the specification.

```text
PROJECT: CloudVault
CURRENT PHASE: 12 — Sharing/version UI (Phases 0–12 complete)
PHASE STATUS: complete
LAST VERIFIED COMMIT: cc6c680 (CI run 49295615260 green: backend 260 tests in both database modes; frontend check:api, lint, type-check, 221 tests, build; end-to-end 4 tests against the backend)
CURRENT BRANCH: arena/c3d94cc9-cloud-vault
READ FIRST: docs/PROJECT_SPEC.md, docs/ARCHITECTURE.md, docs/STATUS.md, docs/DECISIONS.md
IMPLEMENTED: see below
FILES CHANGED: see below
TESTS RUN: see below
KNOWN BUGS / RISKS: see below
CONTRACTS THAT MUST NOT CHANGE: see below
NEXT TASK: Phase 12 — Sharing/version UI (docs/phases/phase-12.md)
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
| 8 — Versions & recycle bin | complete | Restore tests and quota accounting invariant | `VersionIT`, `TrashIT`, `RetentionIT`, `QuotaInvariantIT`, ADR-010 |
| 9 — Durable worker system | complete | Lease expiry, retry, duplicate execution and process restart tests | `JobQueueIT`, `StorageReconciliationIT`, `ChecksumExtractionIT`, `QuotaRepairIT`, `AuditRollupIT`, `PeriodicJobsIT`, `SchedulingConfigIT`, `SchedulingEnabledIT`, `ContentTypesTest`, ADR-011 |
| 10 — Frontend foundation | complete | Build/lint/type-check and route smoke tests | `frontend/` (89 tests), `OpenApiDocumentIT`, `OpenApiConfigTest`, `Frontend` CI job, ADR-012, ADR-013 |
| 11 — Drive UI & uploads | complete | E2E upload, refresh-resume, download | `frontend/src/features/drive/`, `…/uploads/` (137 frontend tests in all), `frontend/e2e/` (2 Playwright tests), `End-to-end` CI job, ADR-014 |
| 12 — Sharing/version UI | complete | UI tests against permission scenarios | `frontend/src/features/sharing/`, `…/versions/`, `…/activity/` (221 frontend tests in all), `frontend/e2e/` (4 Playwright tests) |
| 13–14 | not started | — | prompts in `docs/phases/` |

Phases 0–3 were merged into `main` through PR #1, Phases 4–8 through PR #2, Phase 9 through
PR #3 (merge commit `6c9d1aa`), Phase 10 through PR #4 (merge commit `bd23957`) and Phase 11
through PR #5 (merge commit `51a5be8`). Phase 12 is on `arena/c3d94cc9-cloud-vault`; its pull
request is #6.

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
  FileVersion in one transaction, a sweeper that expires abandoned sessions and finishes
  interrupted finalizations (since Phase 9 it runs as the `UPLOAD_CLEANUP` job), and an
  authorised download endpoint — ADR-007. `V4` adds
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
- **Phase 8** — a new version of an existing file is uploaded through the ordinary upload pipeline
  (`POST /api/v1/uploads` with `fileId`), `file_versions` rows are immutable (database trigger),
  the history is listed newest first and an earlier version is restored by moving
  `files.current_version_id`; `DELETE` now leads to a recycle bin (`GET /api/v1/trash`,
  `POST /api/v1/files/{id}/restore`, `POST /api/v1/folders/{id}/restore`) whose items are purged
  after `cloudvault.retention.trash-ttl` (30 days) by a purge sweep that removes rows, objects,
  shares and the upload sessions that pointed at the item (since Phase 9 it runs as the
  `TRASH_PURGE` job); `used_bytes` counts every stored version, the bin included — ADR-010,
  `docs/ARCHITECTURE.md` §11. `V6` adds `upload_sessions.target_file_id` with its one-target
  constraint, the version-immutability trigger and the recycle-bin indexes.
- **Phase 9** — periodic work is announced in a PostgreSQL job queue and run by a worker in the
  backend process. A job is claimed in one statement with `SELECT … FOR UPDATE SKIP LOCKED` under a
  lease and a fencing token, heartbeated while it runs, retried with exponential backoff and marked
  `FAILED` once its attempts are used up; a job that was `RUNNING` when the process died is taken
  over after its lease expires — ADR-011, `docs/ARCHITECTURE.md` §12. Six idempotent handlers:
  upload cleanup (the Phase 5 sweeper plus the multipart uploads no live session refers to), the
  Phase 8 purge, orphan reconciliation, checksum and content-type extraction into
  `file_version_metadata`, quota repair with a `QUOTA_REPAIRED` audit event, and audit rollups.
  `V7` adds `background_jobs`, `file_version_metadata` and `audit_daily_rollups`. Redis is not
  part of the queue.
- **Phase 10** — a React 19 + TypeScript SPA in `frontend/` (Vite, react-router, TanStack Query,
  oxlint): routing, the signed-in and the sign-out layout, sign-in, registration, sign-out and
  expired-session handling. The API client is generated from `openapi/cloudvault-v1.json`, the
  OpenAPI document exported from the running API and pinned by `OpenApiDocumentIT`; `OpenApiConfig`
  now describes response requiredness, nullable properties and problem responses so the generated
  types are exact — ADR-012. The access token lives in memory and is renewed through the
  `cv_refresh` cookie, one refresh at a time per tab and across tabs — ADR-013,
  `docs/ARCHITECTURE.md` §18. The tests run the real client, session handling, router and pages
  against an in-memory stand-in for the authentication endpoints; CI has a `Frontend` job.
- **Phase 11** — the drive page and the upload manager in `frontend/`:
  `src/features/drive/` holds the folder page (a folder tree that opens one level at a time,
  breadcrumbs, grid and list views, sorting in the address, cursor pagination with "Load more"),
  the new-folder, rename, move and delete dialogs and the download action, which asks the API for
  a short-lived URL. `src/features/uploads/` holds `UploadManager` — one file and one part at a
  time through `PUT /api/v1/uploads/{id}/parts/{n}`, per-file progress, pause, retry, resume and
  cancel — the provider that keeps it running while the user moves around the drive, and the
  panel that shows it. The server's session is the source of truth for what has been stored;
  unfinished uploads are remembered in `localStorage` as metadata and continue after a refresh
  once the user chooses the file again — ADR-014, `docs/ARCHITECTURE.md` §18. The API client
  gained `send()` for bodies sent with `XMLHttpRequest`, which is the only browser API that
  reports upload progress. `frontend/e2e/` holds two Playwright tests (upload, refresh while a
  part is in flight, resume, download; and the folder dialogs) and CI has an `End-to-end` job
  that starts the infrastructure and the backend and runs them.
- **Phase 12** — sharing, versions and activity in `frontend/`:
  `src/features/sharing/` holds the share dialog (a share for a person or a link, `VIEW` or
  `DOWNLOAD`, an expiry, the item's shares with their permission, expiry and status, revocation,
  and the one-time link with a copy action) and the page a link opens at `/s/:token`, which needs
  no account, calls the four public link endpoints without an access token and shows one message
  for every dead link. `src/features/versions/` holds the version dialog: the history newest
  first, restore, and "Upload new version", which goes through the upload manager as a session
  with `fileId`. `src/features/activity/` holds the activity page and the sentences its events
  are shown as. `docs/ARCHITECTURE.md` §18 describes them; no backend file changed.

## Files changed

| Area | Paths |
|---|---|
| Migrations | `backend/src/main/resources/db/migration/V1__baseline.sql` … `V7__background_jobs.sql` |
| Configuration | `backend/pom.xml`, `backend/src/main/resources/application*.yml`, `.env.example`, `infra/docker-compose.yml` |
| Shared | `backend/src/main/java/com/cloudvault/common/`, `…/config/` |
| Identity | `backend/src/main/java/com/cloudvault/identity/` |
| Drive | `backend/src/main/java/com/cloudvault/drive/` |
| Storage | `backend/src/main/java/com/cloudvault/storage/` |
| Upload | `backend/src/main/java/com/cloudvault/upload/` |
| Versions / quota | `backend/src/main/java/com/cloudvault/versions/`, `…/quota/` |
| Retention | `backend/src/main/java/com/cloudvault/retention/` |
| Jobs | `backend/src/main/java/com/cloudvault/jobs/` |
| Cache | `backend/src/main/java/com/cloudvault/cache/` |
| Rate limiting | `backend/src/main/java/com/cloudvault/ratelimit/` |
| Sharing | `backend/src/main/java/com/cloudvault/sharing/` |
| Audit | `backend/src/main/java/com/cloudvault/audit/` |
| Tests | `backend/src/test/java/com/cloudvault/` |
| OpenAPI | `openapi/cloudvault-v1.json`, `backend/src/main/java/com/cloudvault/config/OpenApiConfig.java`, `backend/src/test/java/com/cloudvault/OpenApiDocumentIT.java`, `…/config/OpenApiConfigTest.java` |
| Frontend | `frontend/` (`src/api/schema.d.ts` is generated from the OpenAPI document; Phase 11: `src/features/drive/`, `src/features/uploads/`, `src/components/Dialog.tsx`, `src/app/signOutHooks.ts`, `e2e/`, `playwright.config.ts`, `tsconfig.e2e.json`; Phase 12: `src/features/sharing/`, `src/features/versions/`, `src/features/activity/`, `src/components/SelectField.tsx`, `src/features/drive/sort.ts`, `src/test/seed.ts`) |
| CI | `.github/workflows/ci.yml` (jobs `backend`, `frontend`, `e2e`), `.github/scripts/ci_report.py` |
| Docs | `README.md`, `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/DECISIONS.md`, `docs/STATUS.md`, `docs/phases/` |

## Tests run

The authoring sandbox has no JDK, Maven or Docker and cannot reach Maven Central, so the backend
was not run locally; it was verified in GitHub Actions (workflow `CI`). The frontend toolchain
(Node 22.22.3, npm 10.9.8) was run locally and again by CI. The browser end-to-end tests were run
in the sandbox with a portable headless Chromium against the Vite dev server and a temporary
stand-in for the API, because the sandbox cannot start the backend or download Playwright's
browser; they were run against the real backend by the `End-to-end` job in CI.

| Command | Where | Commit | Result |
|---|---|---|---|
| `mvn -B -ntp -f backend/pom.xml verify` | CI, `CLOUDVAULT_TEST_DB=testcontainers` (`postgres:18-alpine` + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | `cc6c680` | 260 run, 0 failures, 0 errors, 0 skipped |
| `mvn -B -ntp -f backend/pom.xml verify` | CI, `CLOUDVAULT_TEST_DB=embedded` (PostgreSQL binaries + `adobe/s3mock:5.2.3` + `redis:7.2.17-alpine3.22`) | `cc6c680` | 260 run, 0 failures, 0 errors, 0 skipped |
| `npm run check:api` | local, CI | `cc6c680` | generated types match `openapi/cloudvault-v1.json` |
| `npm run lint` | local, CI | `cc6c680` | 0 warnings, 0 errors (oxlint 1.97.0, type-aware, 269 rules, 84 files) |
| `npm run typecheck` | local, CI | `cc6c680` | no errors (TypeScript 5.9.3) |
| `npm run test` | local, CI | `cc6c680` | 14 files, 221 tests passed (Vitest 5.1.2, jsdom) |
| `npm run build` | local, CI | `cc6c680` | built; `dist/assets/index-*.js` 430 kB (132 kB gzip) |
| `npx playwright test -g "shares a file\|uploads a new version" --repeat-each=4` | sandbox: Chromium 158 against the Vite dev server and the in-memory API of `src/test/fakeApi.ts` served over HTTP | working tree of `cc6c680` | 2 tests, 8 passed |
| `npm run test:e2e` | CI: Chromium against the backend (`dev` profile) with PostgreSQL, Redis and S3Mock | `cc6c680` | the suite of 4 tests passed |

Backend reports are the `backend-test-report (<mode>)` check runs on `cc6c680` (testcontainers
`151676671808`, embedded `151676647747`); the counts are those of the check run's summary. The
`End-to-end` job's check run reports only that it passed. To reproduce locally: `cd backend && mvn
verify` (auto mode), or `CLOUDVAULT_TEST_DB=embedded mvn verify` without Docker — the
object-storage and Redis tests are then skipped, so use Docker to reproduce the counts above. The
frontend commands are run from `frontend/` after `npm install`.

The whole suite was also run once in the sandbox against the stand-in: the two new tests passed
and the first test failed there on the lifetime of a download URL, because the stand-in's clock
is fixed to 1 January 2026. That test passes against the backend in CI.

Test executions per class: `ApplicationHealthIT` 4, `ErrorModelIT` 6, `MigrationIT` 13,
`AuthIT` 15, `SecurityIT` 10, `FolderIT` 20 (13 tests, one of them parameterised over 7 names),
`FileIT` 6, `ListingIT` 11, `ActivityIT` 5, `StorageProviderIT` 12, `UploadSessionIT` 21,
`UploadQuotaIT` 3, `UploadRecoveryIT` 5, `DownloadIT` 4, `ListingCacheIT` 7, `ListingCacheTtlIT` 1,
`RateLimitInterceptorTest` 2 (unit), `RateLimitIT` 2, `RateLimitWindowIT` 1, `AuthRateLimitIT` 1,
`UploadRateLimitIT` 1, `RedisOutageIT` 4, `UploadCoordinationIT` 4, `ShareTokensTest` 3 (unit),
`RequestPathsTest` 2 (unit), `ShareIT` 9, `SharePermissionMatrixIT` 6, `LinkShareIT` 6,
`LinkRateLimitIT` 1, `VersionIT` 7, `TrashIT` 9, `RetentionIT` 6, `QuotaInvariantIT` 2,
`JobQueueIT` 16, `StorageReconciliationIT` 4, `ChecksumExtractionIT` 5, `QuotaRepairIT` 4,
`AuditRollupIT` 4, `PeriodicJobsIT` 3, `SchedulingConfigIT` 1, `SchedulingEnabledIT` 1,
`ContentTypesTest` 5 (unit), `OpenApiConfigTest` 7 (unit), `OpenApiDocumentIT` 1.

Frontend tests: `router.test.tsx` 16, `AuthProvider.test.tsx` 6, `client.test.ts` 10,
`problem.test.ts` 17, `validation.test.ts` 20, `redirect.test.ts` 12, `format.test.ts` 8,
`DrivePage.test.tsx` 25, `uploadManager.test.ts` 27, `ShareDialog.test.tsx` 10,
`LinkPage.test.tsx` 12, `VersionsDialog.test.tsx` 8, `ActivityPage.test.tsx` 7,
`describe.test.ts` 43. The four end-to-end tests are in `frontend/e2e/cloudvault.spec.ts`.

Commits of this phase: `cc6c680` (the share dialog, the link page, the version dialog, the
activity page, their tests, the two end-to-end tests, `docs/ARCHITECTURE.md` §18 and the README)
and the hand-off documentation that follows it. The commit that updates this file changes
documentation only. CI cancels a run when a newer commit is pushed to the branch, so the results
above are those of the run on `cc6c680`.

## Known bugs / risks

- **The OpenAPI document names `200` for every success.** It lists `200` as the only success
  status of all 34 operations, while the API answers `201` for registration and for creating a
  folder, an upload session or a share, and `204` for sign-out, abort, revoke and the two deletes.
  The handlers build a `ResponseEntity` and carry no `@ResponseStatus`, which is why springdoc
  documents the default. The frontend client accepts any 2xx, so it is unaffected, but a consumer
  that trusts the document is not. A `@ResponseStatus` matching the real status on each of those
  nine handlers is the likely fix — it has not been tried, because the backend cannot be run in
  the authoring sandbox — followed by committing the new export and running `npm run gen:api`.
  Phases 11 and 12 did not touch the backend.
- **The end-to-end tests ran against the real backend only in CI.** The sandbox cannot start the
  backend or download Playwright's browser, so there they ran with a portable Chromium against a
  temporary stand-in for the API: in Phase 12 the frontend's own in-memory API, served over HTTP
  by a throwaway wrapper. CI job logs are not readable from the sandbox; the outcome of a run is
  taken from the job's check run.
- **The frontend tests stand in for the API; they do not replace it.** `src/test/fakeApi.ts`
  implements the authentication, drive, download, upload, share, link, version and activity
  endpoints in memory. A change to the backend contract is caught by `OpenApiDocumentIT` and by
  the end-to-end tests, not by these.
- **A refresh in the middle of an upload needs the user to choose the file again.** A browser
  does not keep a file's bytes across a reload. The server keeps the parts it received and they
  are not sent again (ADR-014).
- **Uploads are serial and go through the API.** One file and one part at a time; the UI does not
  use presigned part URLs. A folder of many small files is slow on a high-latency link.
- **The path to a folder opened directly can be incomplete.** The API has no endpoint for a
  folder's ancestors, so the breadcrumbs are rebuilt from `parentId` and from the path
  remembered in `sessionStorage`; a folder opened without that history (a deep link, a new tab)
  shows the root and itself.
- **The move dialog cannot always tell that a destination is inside the item being moved.** A
  subfolder is listed only once its parent is opened; the API refuses such a move
  (`folder.invalid_move`) and the dialog shows the message.
- **Pending uploads are kept in `localStorage` as metadata** (session id, name, size, folder)
  under `cloudvault.uploads.<userId>`. It is not secret, but a shared browser profile shows the
  names of unfinished uploads to whoever signs in as the same user.
- **Only Chromium is covered by the end-to-end suite**, and the download test checks that a
  short-lived URL is issued and that the bytes match — not that the store rejects a tampered URL,
  because S3Mock does not enforce presigned URLs (see below).
- **Two tabs that refresh at the same moment can still revoke the session** when the browser has
  no Web Locks API (a non-secure origin other than `localhost`); the user signs in again.
- **A request body is copied for a possible retry after a `401`.** For a very large body that
  doubles the memory until the response arrives. Upload parts are sent with `XMLHttpRequest` as
  slices of the file, so this affects JSON calls in practice.
- **A share with a named recipient has no page.** The share dialog can share an item with a
  person, and the API authorises that person to list and download it, but the app has no "shared
  with me" page and does not call `GET /api/v1/shares/received`; the recipient cannot reach the
  item through the UI. A link share is complete: `/s/:token` opens it without an account. A
  recipient's read-only view of a shared file's versions is not shown either. Phase 12's scope is
  the share dialog, version history, restore and activity; a recipient's pages are not in it.
- **No search or recycle-bin UI.** The endpoints exist and are still unused by the frontend. A
  file in the recycle bin cannot be restored or purged from the app.
- **A link opens one folder and does not go deeper.** The children of a folder reached through a
  link are listed and can be downloaded, but a folder inside it cannot be opened through the
  link, and the link page has no breadcrumbs.
- **The share dialog offers whole days for an expiry** — the server's default, or 1, 7, 30, 90 or
  365 days from now. It cannot set an hour. 365 days is the server's maximum
  (`cloudvault.share.max-ttl`); a server configured with a shorter maximum refuses the longer
  choices with a validation error on `expiresAt`, which the dialog shows next to the field.
- **The activity view shows every event the API records for the account**, including each renewal
  of a session ("Session renewed"), so the list is long for an active session. There is no filter.
- **The API sends no `Referrer-Policy` header.** `index.html` sets `no-referrer` as a meta tag,
  which covers the pages this app serves; the API's own responses and the object store's carry no
  policy.
- **An upload whose target does not exist is reported as a session that is gone.** When the API
  refuses to create a session with `404` — the file of a new version, or the folder of a new
  file, no longer exists — the upload manager shows "This upload is no longer available on the
  server. It has to be started again." instead of the server's "File not found.", and retrying
  cannot succeed. The manager treats every `404` as a lost session; that is Phase 11 behaviour
  and was not changed.
- **Choosing the file of a remembered upload before the page has read the session leaves the
  upload paused.** The page reads the session once after it loads; a file chosen in between is
  accepted and the upload then waits for "Resume". This is a Phase 11 race that the version
  upload inherits.
- **Accessibility is checked by tests and lint rules only.** Labels, descriptions, live regions,
  the skip link and the meter are asserted; no screen-reader or automated accessibility audit has
  been run, and the spinner is slowed rather than stopped under `prefers-reduced-motion`. The
  dialogs rely on the browser's `<dialog>` for the focus trap and Escape; jsdom has no `<dialog>`
  methods, so only the browser run exercises them. Phase 13 owns the accessibility gate.
- **The Compose stack has been started end to end only by CI.** The `End-to-end` job starts
  `infra/docker-compose.yml` and the `dev` profile and runs the browser suite against them; no
  agent has started that stack on a development machine.
- **A purge still deletes objects best effort, after the rows are gone.** If object storage is
  unavailable at that moment the object stays behind as an orphan, and so does a multipart upload
  that could not be aborted. `ORPHAN_RECONCILE` and `UPLOAD_CLEANUP` reclaim both, but only after
  `cloudvault.jobs.orphan-grace` (25 h) plus the interval of the job — never at once.
- **Reconciliation holds the whole object list and the whole set of referenced keys in memory.**
  That is fine at the current scale and is a Phase 13 load-test item.
- **One scheduler thread per instance runs the jobs and the periodic announcements.** A job that
  runs for minutes delays the announcements on that instance; the dedupe key keeps the backlog at
  one job per type. A payload per job or a thread pool would need an ADR.
- **A stale worker can still finish the item it is working on.** The fencing token stops it from
  recording an outcome and the next heartbeat ends the run, but a side effect already in flight is
  not fenced; that is why every handler is idempotent.
- **There is no way to look at or re-run a job except the database.** A `FAILED` periodic job is
  replaced by the next interval's job, which starts with a fresh attempt counter. An admin
  endpoint belongs to Phase 13.
- **The worker is off in the `test` profile.** `SchedulingEnabledIT` proves that the scheduler
  registers the eight tasks when it is on, but no test lets the worker run on a timer; the job
  tests enqueue work and run the worker themselves.
- **The job table grows with periodic jobs.** Finished rows are deleted after
  `cloudvault.jobs.finished-ttl` (7 d).
- **Deleting a file does not free quota, by decision (ADR-010).** There is no "empty the bin now"
  endpoint and no way to delete a single version, so a user who needs space immediately has to wait
  for the retention window to end.
- **A folder restore can leave part of the subtree in the bin.** When two folders inside it were
  deleted one after the other under the same name, the first restored wins; the other can be
  restored on its own once the first has been renamed.
- **`purgeAt` is computed when the bin is read**, as `deletedAt` plus the configured window, so
  changing `cloudvault.retention.trash-ttl` also changes the purge date of items already in the
  bin.
- **The version history of a file in the bin is not readable, even by its owner** (`404`); the file
  has to be restored first.
- **A link token is a bearer capability.** Whoever holds the URL can read the item until it
  expires or is revoked. There are no password-protected links and no per-link download limits
  beyond the `share-link` rate limit (ADR-009 records this as a deliberate choice).
- **Shares are read-only.** There is no `EDIT` level; ADR-010 kept it that way and left the
  question open, because it needs a rule for who owns and pays for a version a recipient uploaded.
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
  uploads would have to be verified against a stricter store before the UI uses presigned part
  URLs. The UI uploads parts through the API (ADR-014).
- **Object-storage and Redis tests need Docker.** Without it they are skipped, so a machine without
  Docker reports fewer tests rather than failing. The same is true of the sharing, version, bin
  and retention integration tests, which need object storage.
- **The `test` profile caps the connection pool at 3 per context.** A future test that needs many
  concurrent database connections must raise `spring.datasource.hikari.maximum-pool-size`.
- **Few unit tests.** Only `RateLimitInterceptorTest`, `ShareTokensTest`, `RequestPathsTest` and
  `ContentTypesTest`; cursor encoding, name normalisation, chunk arithmetic and listing page
  assembly are covered through integration tests only.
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

## Contracts that must not change

- The API paths and methods in `docs/PROJECT_SPEC.md` §6, including the v1.1 additions
  `POST /api/v1/auth/refresh` and `GET /api/v1/folders/root/children`, the share endpoints in
  `docs/ARCHITECTURE.md` §10 and the version and recycle-bin endpoints in `docs/ARCHITECTURE.md`
  §11 (`GET /api/v1/files/{id}/versions`,
  `POST /api/v1/files/{id}/versions/{versionId}/restore`, `GET /api/v1/trash`,
  `POST /api/v1/files/{id}/restore`, `POST /api/v1/folders/{id}/restore`, and `fileId` on
  `POST /api/v1/uploads`).
- The error `code` values and the problem-document shape (`docs/ARCHITECTURE.md` §4), the
  upload/storage codes in `docs/ARCHITECTURE.md` §8, `429 rate_limited` with
  `X-RateLimit-Limit`, `X-RateLimit-Remaining` and `Retry-After`, the sharing codes
  `share.not_found`, `share.already_exists` and `share.download_not_allowed`, and the Phase 8 codes
  `upload.target_file_missing`, `restore.parent_deleted` and `folder.name.duplicate`.
- The `users`, `quota_accounts`, `auth_sessions`, `audit_events`, `folders`, `files`,
  `file_versions`, `upload_sessions`, `upload_parts` and `shares` columns and constraints created
  by `V2`/`V3`/`V4`/`V5`, and the `V6` additions (`upload_sessions.target_file_id`,
  `ck_upload_sessions_one_target`, `trg_file_versions_immutable`, the recycle-bin indexes), and
  the `V7` tables `background_jobs`, `file_version_metadata` and `audit_daily_rollups` with their
  constraints (job type and state, the lease on a `RUNNING` row, one unfinished job per
  `dedupe_key`, the SHA-256 format); later phases add migrations, they do not edit these.
- Version semantics (ADR-010): a version row is immutable, version numbers are unique per file and
  never reused, a restore moves `files.current_version_id` and copies nothing, and history is
  readable by the owner and by an active share while restore is owner-only.
- Recycle-bin semantics (ADR-010): `DELETE` moves an item to the bin for
  `cloudvault.retention.trash-ttl`; a deleted folder is one bin entry; restore is owner-only and
  restores the whole subtree; purge removes rows first and objects afterwards, deletes the shares
  and ends the upload sessions that pointed at the item.
- Sharing semantics (ADR-009, ADR-010): only a token's SHA-256 is stored and the raw token is
  returned exactly once; `DOWNLOAD` includes `VIEW`; mutations stay owner-only; every dead link
  answers the same `404 share.not_found`; a download URL is issued only after authorisation; no
  authorisation decision is cached or carried in a token; a share on an item in the bin is inactive
  — including a share made directly on a file and including the version history — a restore makes
  still-active shares work again and a purge deletes them.
- `StorageProvider` is the only storage abstraction; object keys are `objects/<uuid>` and never
  contain a user file name; presigned URLs are issued only after authorisation and are scoped to
  one object and one action.
- Quota semantics: reserve on creation, release exactly once on abort/expiry/failure, turn into
  usage on completion; `used_bytes` is the sum of the sizes of every stored version of every file
  the user still has, the bin included, and only a purge subtracts from it;
  `used_bytes + reserved_bytes <= quota_bytes` is enforced in the database.
- PostgreSQL is authoritative for everything; Redis holds only disposable state and its key layout
  (`cv:cache:*`, `cv:rl:*`, `cv:upload:*`) follows ADR-008. No authorisation decision is cached.
- The refresh-cookie attributes (`HttpOnly`, `SameSite=Lax`, path `/api/v1/auth`) and the rule
  that only token hashes are stored.
- Job-queue semantics (ADR-011): the states `READY`/`RUNNING`/`RETRY`/`DONE`/`FAILED`, one claim
  per job (`FOR UPDATE SKIP LOCKED`), a lease that is a time and a fencing token, a stale worker
  that changes nothing and gets a `LeaseLostException`, backoff
  `min(retry-max, retry-base × 2^(attempt − 1))`, terminal `FAILED` at `max-attempts`, one
  unfinished job per `dedupe_key`, and no Redis in the queue. Job type names are stored as strings
  and are never renamed.
- Reconciliation never deletes an object or aborts a multipart upload that a `file_versions` row or
  an ACTIVE/FINALIZING upload session refers to, a key that is not `objects/<uuid>`, or anything
  younger than `cloudvault.jobs.orphan-grace`.
- A `file_versions` row stays immutable; the server's own checksum and detected content type live
  in `file_version_metadata`, one row per version.
- `openapi/cloudvault-v1.json` is what the API serves: `OpenApiDocumentIT` fails on any
  difference, and the frontend's generated types come from it. `OpenApiConfig` keeps the
  `Problem` schema, the `default` problem response on every operation, every property of a
  response-only schema as required, and the nullable properties in `NULLABLE_PROPERTIES`.
- The frontend session rules (ADR-013): the access token is kept in memory and never written to
  storage; a refresh is shared inside a tab and serialised across tabs; a rejected refresh cookie
  ends the session and clears the query cache; sign-out tells the server before it ends the local
  session.
- The upload protocol as the browser uses it (ADR-014): `POST /api/v1/uploads` with `fileName`,
  `folderId` and `size`; `PUT /api/v1/uploads/{id}/parts/{n}` with the raw part;
  `POST /api/v1/uploads/{id}/complete`; `POST /api/v1/uploads/{id}/abort`; and
  `GET /api/v1/uploads/{id}` for the parts already stored. The session is the source of truth for
  what has been stored, and the chunk size is the server's.
- The listing the drive page is built on: `GET /api/v1/folders/root/children` and
  `GET /api/v1/folders/{id}/children` answer `{folder, items, nextCursor}` with folders before
  files, and `FolderDto.parentId` is what the breadcrumbs are rebuilt from.
- The link page calls the four `/{token}` endpoints without an access token, a link's token is
  shown once by the share dialog and never written to storage, and every dead link is shown as
  one message. A new version is an upload session with `fileId` and no folder, and a restore only
  moves the file's pointer.
- Cursor strings are opaque to clients; the internal encoding may change, the behaviour may not.
- Virtual root addressing (`root` path segment, `id: null`, name `My Drive`) and the PATCH rule that
  an omitted field is unchanged while an explicit `null` moves an item to the root.

## Next task

Implement **Phase 13 — Hardening** from `docs/phases/phase-13.md`: a threat review whose findings
are fixed or tracked and a complete security checklist; automated checks for IDOR, share expiry
and revocation, upload limits, rate limits and a secret scan; metrics, structured logs with
correlation ids, health and readiness, and backup/restore notes; load tests that establish a
performance baseline for upload and listing; and verified accessibility and keyboard support for
the main flows.

Start from "Known bugs / risks" above — it lists what Phases 0–12 left open — and from
`docs/ARCHITECTURE.md` §16 (testing) and §18 (frontend). The frontend grew by three feature areas
in Phase 12 without an accessibility audit, and three things are known to be missing from the UI:
a page for the items shared with the signed-in user (`GET /api/v1/shares/received` is unused),
search, and the recycle bin. The OpenAPI status-code gap listed above is still open and is a
small backend fix.

## Acceptance criteria (Phase 12)

- [x] The share dialog supports recipients, permission level, expiration, revocation and link
      copying — `ShareDialog.tsx`; `ShareDialog.test.tsx` covers a share with a person, a link
      shown once and copied (with the keyboard as the fallback), the server's refusals,
      revocation and a revocation that failed; the end-to-end test creates a link, copies it and
      revokes it.
- [x] Version history lists versions and restores an earlier one — `VersionsDialog.tsx`;
      `VersionsDialog.test.tsx` restores an earlier version and checks the bytes a download
      returns, and uploads a new version through the upload manager; the end-to-end test does the
      same in a browser.
- [x] The activity view shows the user's audit history — `ActivityPage.tsx`, `describe.ts`;
      `ActivityPage.test.tsx` checks the order, that only the caller's events are listed, the
      second page and the error state, and `describe.test.ts` covers every action the API records.
- [x] UI tests cover permission scenarios, including revoked and expired links —
      `LinkPage.test.tsx`: a visitor without an account downloads through a `DOWNLOAD` link, a
      `VIEW` link offers no download and the server answers `403 share.download_not_allowed`, and
      a revoked, an expired, an unknown, a malformed and a deleted item's link all show the same
      "This link is not available"; the end-to-end test revokes a link and reloads it.
