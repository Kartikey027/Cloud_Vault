# CloudVault

CloudVault is a secure multi-user file storage and sharing service. Users upload, organise,
preview, version and share files. Binary objects live in object storage; metadata and
authorisation live in PostgreSQL. Redis supports short-lived coordination only — it is never the
source of truth. Kafka is deliberately excluded.

> **Status:** Phases 0–3 are complete (constitution, backend foundation, identity and security,
> drive metadata). See [`docs/STATUS.md`](docs/STATUS.md) for the current handoff and
> [`docs/PROJECT_SPEC.md`](docs/PROJECT_SPEC.md) for the full product contract.

## What exists today

| Area | State |
|---|---|
| Constitution, ADRs, phase prompts, CI pipeline | Done (Phase 0) |
| Spring Boot 4.2 / Java 21 backend, Flyway migrations, RFC 9457 errors, health probes, OpenAPI | Done (Phase 1) |
| Registration, sign-in, sign-out, refresh-token rotation, `/api/v1/me`, JWT security | Done (Phase 2) |
| Folder tree, file metadata, cursor-paginated listing, rename / move / soft delete, search, activity | Done (Phase 3) |
| Object storage, uploads, Redis, sharing, versions, background workers, frontend, deployment | Not started (Phases 4–14) |

## Repository layout

```text
.
├── backend/                      Spring Boot modular monolith (Java 21)
│   ├── src/main/java/com/cloudvault/
│   ├── src/main/resources/db/migration/   Flyway migrations (V1, V2, V3)
│   └── src/test/java/                      Unit tests (*Test) and integration tests (*IT)
├── frontend/                     React + TypeScript SPA (Phase 10)
├── infra/
│   └── docker-compose.yml        Local PostgreSQL and Redis
├── docs/
│   ├── PROJECT_SPEC.md           Product and process contract
│   ├── ARCHITECTURE.md           How the system is built
│   ├── DECISIONS.md              Architecture decision records
│   ├── STATUS.md                 Current phase and handoff notes
│   └── phases/                   One implementation prompt per phase
├── .github/                      CI workflow and reporting script
└── .env.example                  Documented environment variables (never commit .env)
```

## Prerequisites

- JDK 21
- Maven 3.9+
- Docker — optional. It is needed for the local PostgreSQL/Redis and for the Testcontainers test
  mode; the `embedded` test mode runs without it.

## Quick start

```bash
# 1. Configure the environment (optional; defaults are fine for local development)
cp .env.example .env

# 2. Start PostgreSQL (and Redis)
docker compose -f infra/docker-compose.yml up -d

# 3. Run the backend (profile "dev" is the default)
cd backend
mvn spring-boot:run
```

- Health: <http://localhost:8080/actuator/health>
- OpenAPI document: <http://localhost:8080/v3/api-docs>
- Swagger UI: <http://localhost:8080/swagger-ui.html>

The `dev` profile uses a development-only JWT secret. Production (`prod` profile) requires
`CLOUDVAULT_DB_URL`, `CLOUDVAULT_DB_USER`, `CLOUDVAULT_DB_PASSWORD` and `CLOUDVAULT_JWT_SECRET`.

### Try the API

```bash
# Register
curl -s -X POST http://localhost:8080/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"ada@example.com","password":"correct horse battery staple","displayName":"Ada"}'

# Sign in (stores the refresh token in an HttpOnly cookie, returns an access token)
curl -s -c cookies.txt -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"ada@example.com","password":"correct horse battery staple"}'

TOKEN=... # accessToken from the previous response

# Create a folder and list the drive root
curl -s -X POST http://localhost:8080/api/v1/folders \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"Documents","parentId":null}'
curl -s -H "Authorization: Bearer $TOKEN" \
  'http://localhost:8080/api/v1/folders/root/children?limit=50&sort=name&order=asc'
```

## Running the tests

```bash
cd backend
mvn verify
```

`mvn verify` runs unit tests (Surefire) and integration tests (Failsafe). Integration tests always
run against a real PostgreSQL server:

| `CLOUDVAULT_TEST_DB` | Behaviour |
|---|---|
| `auto` (default) | Uses Testcontainers when Docker is available, otherwise starts embedded PostgreSQL binaries. |
| `testcontainers` | Requires Docker; runs `postgres:18-alpine` in a container. |
| `embedded` | Never needs Docker; starts PostgreSQL binaries directly (must not run as root). |

The same matrix runs in CI on every push.

## Implemented API (Phases 1–3)

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/v1/auth/register` | Create an account (201) |
| `POST` | `/api/v1/auth/login` | Sign in; returns an access token and sets the refresh cookie |
| `POST` | `/api/v1/auth/refresh` | Rotate the refresh token and issue a new access token |
| `POST` | `/api/v1/auth/logout` | Revoke the session family and clear the refresh cookie (204) |
| `GET` | `/api/v1/me` | Current profile and quota |
| `POST` | `/api/v1/folders` | Create a folder |
| `GET` | `/api/v1/folders/root/children` | List the drive root |
| `GET` | `/api/v1/folders/{id}/children` | List a folder (`limit`, `cursor`, `sort`, `order`) |
| `PATCH` | `/api/v1/folders/{id}` | Rename and/or move a folder |
| `DELETE` | `/api/v1/folders/{id}` | Soft-delete a folder and its subtree (204) |
| `PATCH` | `/api/v1/files/{id}` | Rename and/or move a file |
| `DELETE` | `/api/v1/files/{id}` | Soft-delete a file (204) |
| `GET` | `/api/v1/search` | Search authorised metadata (`q`, `type`, `limit`, `cursor`) |
| `GET` | `/api/v1/activity` | Paginated audit activity for the current user |

All errors are returned as `application/problem+json` with a stable `code`, a `requestId` and, for
validation failures, a list of field errors. Every response carries an `X-Request-Id` header.

There is no endpoint that creates a file yet: file rows are created by the upload pipeline in
Phase 5. Listing, search, rename, move and delete already work on file metadata.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `CLOUDVAULT_DB_URL` | `jdbc:postgresql://localhost:5432/cloudvault` | JDBC URL |
| `CLOUDVAULT_DB_USER` / `CLOUDVAULT_DB_PASSWORD` | `cloudvault` / `cloudvault` | Database credentials |
| `CLOUDVAULT_JWT_SECRET` | dev profile only | HMAC key for access tokens (≥ 32 bytes) |
| `CLOUDVAULT_ACCESS_TOKEN_TTL` | `15m` | Access-token lifetime |
| `CLOUDVAULT_REFRESH_TOKEN_TTL` | `14d` | Refresh-token lifetime |
| `CLOUDVAULT_COOKIE_SECURE` | `false` (`true` in `prod`) | `Secure` flag on the refresh cookie |
| `CLOUDVAULT_CORS_ALLOWED_ORIGINS` | `http://localhost:5173` (dev) | Comma-separated allowed origins |
| `CLOUDVAULT_DEFAULT_QUOTA_BYTES` | `5368709120` | Quota assigned at registration |
| `SPRING_PROFILES_ACTIVE` | `dev` | `dev`, `test` or `prod` |

## Working with multiple agents

Every agent reads `docs/PROJECT_SPEC.md`, `docs/ARCHITECTURE.md`, `docs/STATUS.md`,
`docs/DECISIONS.md` and the prompt for its phase in `docs/phases/` before editing anything.
Implement only the assigned phase, keep contracts stable, record design changes as ADRs, and update
`docs/STATUS.md` at handoff. The full protocol is in `docs/PROJECT_SPEC.md` §11.
