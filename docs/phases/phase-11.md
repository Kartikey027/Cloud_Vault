# Phase 11 — Drive UI & uploads

**Status:** complete  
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

## Result

**What was built**

- `frontend/src/features/drive/`: the folder page — a folder tree that opens one level at a time,
  breadcrumbs, grid and list views, sorting in the address, cursor pagination with "Load more",
  and the new-folder, rename, move and delete dialogs. A download asks the API for a short-lived
  URL and hands it to the browser.
- `frontend/src/features/uploads/`: `UploadManager` (one file and one part at a time through the
  API, per-file progress, pause, retry, resume and cancel), the provider that keeps it running
  while the user moves between folders, and the panel that shows it. Unfinished uploads are
  remembered in `localStorage` as metadata and continue after a refresh once the user chooses the
  file again.
- `frontend/src/api/client.ts`: `send()` and `sendAuthorized()` for bodies sent with
  `XMLHttpRequest`, the only browser API that reports how much of a body has been sent.
- `frontend/e2e/cloudvault.spec.ts`, `playwright.config.ts`, the `test:e2e` script and an
  `End-to-end` job in `.github/workflows/ci.yml`: Playwright against the real backend.
- ADR-014, `docs/ARCHITECTURE.md` §16–§19, the frontend part of `README.md`.

**Tests**

| Command | Where | Result |
|---|---|---|
| `npm run check:api` | local, CI | generated types match the OpenAPI document |
| `npm run lint` | local, CI | 0 warnings, 0 errors (oxlint 1.97.0, type-aware, 269 rules, 62 files) |
| `npm run typecheck` | local, CI | no errors (TypeScript 5.9.3) |
| `npm run test` | local, CI | 9 files, 137 tests passed (Vitest 5.1.2, jsdom) |
| `npm run build` | local, CI | built; `dist/assets/index-*.js` 407 kB (127 kB gzip) |
| `npx playwright test --repeat-each=3` | sandbox, Chromium against the Vite dev server and a stand-in API | 2 tests, 6 passed |
| `npm run test:e2e` | CI, Chromium against the backend | 2 tests passed |
| `mvn -B -ntp -f backend/pom.xml verify` | CI, both database modes | 260 run, 0 failures, 0 errors, 0 skipped |

The backend could not be run in the authoring sandbox (no JDK, Maven or Docker), and the
sandbox cannot download Playwright's browser: the end-to-end tests ran there with a portable
Chromium against a temporary stand-in for the API, and against the real backend in GitHub
Actions.

The 25 drive page tests run the whole app against an in-memory API: folders before files, the
empty folder, the path and its links, a folder that is not the user's, the four orders and an
order the API does not offer, a second page, the remembered view, the tree opening and closing a
level, creating a folder with a name the API normalises, the server's duplicate-name and
invalid-move refusals, rename, move, delete, a dialog closed without a change, the download URL,
a refused download, and uploads from the picker and by drag-and-drop, including pause, resume,
cancel, retry, an empty file, and an upload stopped by signing out. The 23 upload manager tests
cover part-by-part upload and the bytes the server ends up with, one file at a time, progress,
pause and resume sending only what is missing, a reload and the choice of the file again, a file
added before the manager knows its user, cancel (also when the session is created or the file is
assembled after the cancel), the server's messages, a session that ended or expired, an expired
access token, an interrupted finalization, a file the server finished while the page was closed,
sign-out, empty files, quota, and storage that is unusable or holds nonsense. The two end-to-end
tests upload a 20 MiB file, reload the page while the second part is in flight, continue the
upload, download it and compare the bytes; and create a folder, upload into it, rename, move and
delete a file through the dialogs.

**Not done here**

- No share dialog, version history, recycle bin, search or activity page: Phase 12. The upload
  manager creates sessions for new files only; a new version needs `fileId` on
  `POST /api/v1/uploads`.
- Parts are uploaded through the API, not with presigned part URLs (ADR-014).
- The OpenAPI document still names `200` for every success although the API answers `201` or
  `204` for some operations; the client accepts any 2xx. See `docs/STATUS.md`.
- The end-to-end suite covers Chromium only.

**Commits:** `58a3e6c` (the drive UI, the upload manager and their tests), `27919e2` (the
Playwright tests and the `End-to-end` CI job), `18b92f4` (the result on the check run; the suite
fails when a test only passes on a retry), `3ae8ae7` (the hand-off documentation). CI run
`49285243573` on `3ae8ae7` is green in all four jobs.

**Next phase:** Phase 12 — Sharing/version UI (`docs/phases/phase-12.md`).
