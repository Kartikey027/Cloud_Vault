# Phase 12 — Sharing/version UI

**Status:** complete  
**Depends on:** Phase 11  
**Scope (PROJECT_SPEC §10):** Share dialog, version history, restore, activity  
**Exit gate:** UI tests against permission scenarios

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 12: Sharing/version UI. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- The share dialog supports recipients, permission level, expiration, revocation and link copying.
- Version history lists versions and restores an earlier one.
- The activity view shows the user's audit history.
- UI tests cover permission scenarios, including revoked and expired links.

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

## Result

**What was built**

- `frontend/src/features/sharing/`: the share dialog — a share for a person or a link, `VIEW` or
  `DOWNLOAD`, an expiry (the server's default, or 1, 7, 30, 90 or 365 days), the item's shares
  with their permission, expiry and status, revocation, and the one-time link with a copy action —
  and the page a link opens at `/s/:token`, which needs no account, shows who shared the item and
  what the link allows, lists a shared folder and downloads what `DOWNLOAD` allows.
- `frontend/src/features/versions/`: the version dialog — the versions newest first with the
  current one marked, restore, and "Upload new version", which hands a file to the upload manager
  as a session with `fileId`.
- `frontend/src/features/activity/`: the activity page, and the sentences the audit events are
  shown as.
- `frontend/src/features/uploads/`: `addVersion()`, the panel's "New version of …" line, and the
  invalidation of a file's versions when an upload completes.
- `frontend/e2e/cloudvault.spec.ts`: two more Playwright tests. `docs/ARCHITECTURE.md` §18 and the
  frontend part of `README.md` describe the pages.

**Tests**

| Command | Where | Result |
|---|---|---|
| `npm run check:api` | local, CI | generated types match the OpenAPI document |
| `npm run lint` | local, CI | 0 warnings, 0 errors (oxlint 1.97.0, type-aware, 269 rules, 84 files) |
| `npm run typecheck` | local, CI | no errors (TypeScript 5.9.3) |
| `npm run test` | local, CI | 14 files, 221 tests passed (Vitest 5.1.2, jsdom) |
| `npm run build` | local, CI | built; `dist/assets/index-*.js` 430 kB (132 kB gzip) |
| `npx playwright test -g "shares a file\|uploads a new version" --repeat-each=4` | sandbox, Chromium against the Vite dev server and the in-memory API served over HTTP | 2 tests, 8 passed |
| `npm run test:e2e` | CI, Chromium against the backend | the suite of 4 tests passed |
| `mvn -B -ntp -f backend/pom.xml verify` | CI, both database modes | 260 run, 0 failures, 0 errors, 0 skipped |

The backend could not be run in the authoring sandbox (no JDK, Maven or Docker), and the sandbox
cannot download Playwright's browser: the two new end-to-end tests ran there with a portable
Chromium against the frontend's in-memory API served over HTTP by a throwaway wrapper, and
against the real backend in GitHub Actions.

The 10 share dialog tests show who has access and in which state (active, expired, revoked), share
a file with a person, refuse an address that is not an e-mail before asking the server, show the
server's refusals (sharing with oneself, a second live share), show a link once and copy it, fall
back to selecting the link when the clipboard is unavailable, revoke a share and take its link
away, report a revocation that failed, explain a folder share and report that only the owner may
see an item's shares. The 12 link page tests open a file for a visitor without an account and
download it, offer no download for a `VIEW` link (and the server answers `403
share.download_not_allowed`), list a folder with and without downloads, refuse a revoked, an
expired, an unknown, a malformed and a deleted item's link with the same message, stop working
when a link is revoked while the page is open, offer to try again when the server cannot be
reached, and lead a signed-in user back to their drive. The 8 version dialog tests list the
versions and mark the current one, restore an earlier one and check the bytes a download returns,
show the server's refusal, upload a new version, refuse an empty file, fail an upload whose file
was deleted meanwhile, load a second page and retry a failed load. The 7 activity page tests and
the 43 `describeActivity` cases cover the order, the caller's own events only, an action the app
does not know, missing or unexpected metadata, a second page, a failed load and every action the
API records. The upload manager's 4 new tests cover a version upload, an empty file, a target that
does not exist and an unfinished version that survives a reload. The two new end-to-end tests
share a file with a link, copy the link, download it in a browser without an account, revoke it
and find it unavailable; and upload a new version, restore the first one, download it and find
both in the activity.

**Not done here**

- No page for a recipient: the app does not call `GET /api/v1/shares/received`, so an item shared
  with a named user cannot be reached by that user through the UI, and a recipient's read-only
  view of a shared file's versions is not shown. Search and the recycle bin have no UI either.
- A link opens one folder; the folders inside it are listed but cannot be opened through the link.
- The API sends no `Referrer-Policy` header; `index.html` sets the policy for the app's pages.
- The OpenAPI document still names `200` for every success although the API answers `201` or
  `204` for some operations; the client accepts any 2xx. See `docs/STATUS.md`.
- The end-to-end suite covers Chromium only.

**Commits:** `cc6c680` (the share dialog, the link page, the version dialog, the activity page,
their tests, the two end-to-end tests, `docs/ARCHITECTURE.md` §18 and the README), then the
hand-off documentation. CI run `49295615260` on `cc6c680` is green in all four jobs.

**Next phase:** Phase 13 — Hardening (`docs/phases/phase-13.md`).
