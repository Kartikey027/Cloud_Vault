# CloudVault

[Try the browser demo](https://cloudvault-ks027.vercel.app) · The preview stores sample data in memory and resets on refresh. Run the API locally to test persistence and cross-user sharing.

CloudVault is a file drive built with Java 21, Spring Boot, React and TypeScript. You can resume an interrupted upload, restore an earlier version or share a file through an expiring link.

[OpenAPI specification](openapi/cloudvault-v1.json) · [Local services](infra/docker-compose.yml) · [Performance tests](perf/)

## How an upload works

1. The API checks the destination folder and reserves space against the account quota in PostgreSQL.
2. The client uploads numbered parts. After an interruption, it can ask which parts are already stored and send only the missing ones.
3. Completion assembles the object in S3-compatible storage and records a file version. Aborted or expired sessions release the reservation.

PostgreSQL stores permissions, version history and background jobs. Redis caches listings and tracks rate limits. Each download requires an access check before the API issues a short-lived signed URL. Revoking a share blocks new requests through that link. Previously issued URLs remain valid until they expire.

## Prerequisites

- JDK 21
- Maven 3.9+
- Node.js 22.22 or newer with npm — for the frontend
- Docker — optional. It is needed for the local PostgreSQL / Redis / object store, for the
  Testcontainers test mode and for the object-storage and Redis tests; the `embedded` database
  mode runs without it and those tests are then skipped.

## Quick start

```bash
# 1. Configure the environment (optional; defaults are fine for local development)
cp .env.example .env

# 2. Start PostgreSQL, Redis and the S3-compatible object store (adobe/s3mock)
docker compose -f infra/docker-compose.yml up -d

# 3. Run the backend (profile "dev" is the default)
cd backend
mvn spring-boot:run
```

- Health: <http://localhost:8080/actuator/health>
- OpenAPI document: <http://localhost:8080/v3/api-docs>
- Swagger UI: <http://localhost:8080/swagger-ui.html>

```bash
# 4. Run the frontend, from the repository root
#    (http://localhost:5173; /api is proxied to http://localhost:8080)
cd frontend
npm ci
npm run dev
```

The `dev` profile uses a development-only JWT secret. Production (`prod` profile) requires
`CLOUDVAULT_DB_URL`, `CLOUDVAULT_DB_USER`, `CLOUDVAULT_DB_PASSWORD` and `CLOUDVAULT_JWT_SECRET`.
The backend creates the storage bucket at start-up.

The signed-in pages are `/drive` (and `/drive/:folderId` for one folder) and `/activity`; a share
link opens `/s/:token`, which needs no account.

## Verify a change

Register two accounts and upload a small text file with the first. Share it with the second, confirm the second account can read it, then revoke access and reopen the share. Check the activity page for the events.

Run the backend suite from the repository root with `mvn -f backend/pom.xml verify`. Integration tests use Testcontainers or embedded PostgreSQL. Start Docker to include Redis and S3Mock tests.

From `frontend/`, run `npm test` and `npm run build`.

## Deployment

Use the `prod` profile with a private bucket, HTTPS and a separate signing secret. See [production configuration](backend/src/main/resources/application-prod.yml) for required environment variables. The root Dockerfile runs the API and a memory-limited Redis process on loopback. Redis is disposable. Keep PostgreSQL and object storage outside the container.
