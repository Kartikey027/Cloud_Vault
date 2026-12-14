# Phase 10 — Frontend foundation

**Status:** complete  
**Depends on:** Phase 9  
**Scope (PROJECT_SPEC §10):** React/TS, routing, typed API, auth UX, layout  
**Exit gate:** Build/lint and route smoke tests

## Agent prompt

You are an implementation agent on CloudVault, a secure cloud file-storage platform.
Read the project specification and status/decision documents before coding.
Implement only Phase 10: Frontend foundation. Respect existing contracts and completed work.
Stack: Java 21, Spring Boot 4.2, React + TypeScript, PostgreSQL, Redis, MinIO/S3, Docker.
Kafka is intentionally excluded.
First summarize existing implementation and planned files; then implement, test, and update status.

Acceptance criteria:
- A React + TypeScript SPA builds, lints and type-checks in CI.
- Routing, the app layout and the typed API client are in place; the client is generated from or checked against OpenAPI.
- Sign-in, registration, sign-out and expired-session handling work end to end against the API.
- The access token is kept in memory and renewed through the refresh cookie.
- Route smoke tests pass.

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

- `frontend/`: a React 19 + TypeScript SPA built by Vite, with react-router, TanStack Query, a
  typed API client (`openapi-typescript` + `openapi-fetch`), Vitest + Testing Library and oxlint
  (type-aware). `src/api/` holds the client and the problem-document handling, `src/app/` the
  router, the layouts and small helpers, `src/components/` the shared controls,
  `src/features/auth/` the session and the sign-in and registration pages, `src/pages/` the
  not-found, route-error and service-unavailable pages.
- `openapi/cloudvault-v1.json`: the OpenAPI document exported from the running API.
  `OpenApiDocumentIT` writes the export and fails when the committed copy differs; a stale copy is
  attached to the backend test report. `OpenApiConfig` makes the document precise enough to
  generate a client from: response schemas list every property, nullable properties are typed as
  such, and every operation documents a `Problem` response.
- The session: the access token is a variable in the client, the refresh cookie is exchanged on
  load, a `401` triggers one shared refresh and one retry, tabs take turns through a Web Locks
  lock, and a rejected cookie ends the session and returns the user to the sign-in page with the
  page they came from.
- A `Frontend` job in `.github/workflows/ci.yml`: generated types, lint, type-check, tests, build.
- ADR-012, ADR-013, `docs/ARCHITECTURE.md` §16–§18, the frontend part of `README.md`.

**Tests**

| Command | Where | Result |
|---|---|---|
| `npm run check:api` | local, CI | generated types match the OpenAPI document |
| `npm run lint` | local, CI | 0 warnings, 0 errors (oxlint 1.97.0, type-aware, 269 rules) |
| `npm run typecheck` | local, CI | no errors (TypeScript 5.9.3) |
| `npm run test` | local, CI | 7 files, 89 tests passed (Vitest 5.1.2, jsdom) |
| `npm run build` | local, CI | built; `dist/assets/index-*.js` 363 kB (114 kB gzip) |
| `mvn -B -ntp -f backend/pom.xml verify` | CI, both database modes | 260 run, 0 failures, 0 errors, 0 skipped |

The backend could not be run in the authoring sandbox (no JDK, Maven or Docker); the frontend
commands were run locally on Node 22.22.3 and again by CI on commit `26bcfe8`.

The 16 route tests walk the whole app against an in-memory stand-in for the authentication
endpoints: a visitor lands on sign-in and the protected page is remembered, an unknown path shows
not-found, a session is restored from the refresh cookie, a signed-in user is sent from sign-in to
My Drive, the keyboard reaches the main content first, sign-in and the return to the requested
page, wrong credentials, an empty form and a short password rejected without a request,
registration, a taken email, sign-out, a signed-out session that is not restored, and a sign-out
that cannot reach the server. The six provider tests cover starting anonymous without a cookie,
the token being kept in memory, an expired token being renewed transparently, the session ending
when the cookie is rejected, the service-unavailable state and a sign-out that is not reported as
an expiry. The ten client tests cover the token header with and without a session, one refresh and
one retry for a burst of rejected requests, the retry keeping the body, the original 401 when the
refresh cannot reach the server, the session ending when the cookie is rejected, storing and
clearing the token on refresh, and the cross-tab lock; `problem.test.ts` covers the mapping of
problem documents, bodies that are not problem documents and network failures.

**Not done here**

- No browser end-to-end test: the sandbox cannot run a browser, and the phase has no backend to
  run one against. Playwright is added in Phase 11, whose exit gate is an end-to-end upload.
- The drive page is a placeholder; the file browser and uploads are Phase 11.
- The OpenAPI document still names `200` for every success although the API answers `201` or
  `204` for some operations; the client accepts any 2xx. See `docs/STATUS.md`.

**Commits:** `514d424`, `9b29c08`, `d9db349`, `ec017c8` (OpenAPI export and its report),
`c08e6a8`, `b469dfa`, `251f142` (response shape in the document), `6403411` (the document),
`1d427ec` (the frontend), `26bcfe8` (any 2xx, no-content responses), then this hand-off.

**Next phase:** Phase 11 — Drive UI & uploads (`docs/phases/phase-11.md`).
