# CloudSync – System Architecture

**Status:** v0.3 (Phases 1 to 4 implemented, see section 11)

## 1. Overview

CloudSync is a layered monolith: one Spring Boot application, one PostgreSQL database for metadata, and one MinIO instance (S3-compatible) for file bytes. A static frontend talks to the REST API.

```
Browser (HTML/CSS/JS)
        |  HTTP + JWT (Authorization: Bearer)
        v
+---------------------------------------------+
| Spring Boot application                     |
|  Security filter chain (JWT)                |
|  Controller -> Service -> Repository --------+--> PostgreSQL
|                   |                         |
|                   +--> StorageService ------+--> MinIO
+---------------------------------------------+
```

A monolith is chosen on purpose: the requirements do not justify distributed services, and a well-structured monolith is easier to build, test, and explain.

## 2. Technology stack

Java 21, Spring Boot 4.1.1, Spring Security (with its built-in JWT support, no third-party JWT library), Spring Data JPA, Flyway, PostgreSQL, MinIO Java SDK, springdoc-openapi, Maven, JUnit 5, Mockito, Testcontainers, Docker Compose, GitHub Actions.

Already in the build (Phase 1): web MVC, data JPA, security, validation, actuator, PostgreSQL driver, and the Spring Boot test starter. Everything else is added in the phase that first needs it.

## 3. Layers and responsibilities

| Layer | Package | Responsibility |
|---|---|---|
| Controller | `controller` | HTTP mapping, request validation, DTO in/out. No business logic. |
| Service | `service`, `service.impl` | Business rules, ownership checks, transactions, orchestration |
| Repository | `repository` | Database access via Spring Data JPA |
| Entity | `entity` | JPA entities mapped to tables |
| DTO | `dto` | Request and response objects, decoupled from entities |
| Config | `config` | Bean definitions, typed properties, OpenAPI, MinIO client |
| Security | `security` | JWT creation and validation, filter, authorization setup |
| Exception | `exception` | Domain exceptions and global handler |
| Storage integration | `service.storage` or `storage` | `StorageService` interface and MinIO implementation |
| Util | `util` | Filename sanitizing, hashing helpers |

Dependencies point downward only: controller depends on service, service depends on repository and storage. Nothing depends on controllers.

## 4. Key design decisions

1. **Metadata and bytes are separated.** PostgreSQL holds metadata. MinIO holds content. Large content never goes into the database.
2. **`StorageService` interface.** Hides MinIO behind an abstraction (Dependency Inversion). Tests can use a fake, and S3 could replace MinIO later.
3. **Server-generated object keys** in the form `{userId}/{fileUuid}`. User filenames are stored only as metadata, which prevents path traversal and collisions.
4. **Ownership enforced in the service layer** for every file and folder operation. Other users' resources return 404, not 403, so existence is not leaked.
5. **Streaming I/O.** Uploads are piped to MinIO while a `DigestInputStream` computes SHA-256. Downloads stream from MinIO to the response.
6. **Status-based upload protocol** to keep DB and storage consistent:
   1. Insert row with status `UPLOADING`.
   2. Stream to MinIO.
   3. On success set `ACTIVE`, size, and hash.
   4. On failure remove the partial object and mark or delete the row.
   5. A scheduled cleanup removes stale `UPLOADING` rows.
7. **Stateless authentication.** JWT validated on each request by a filter. No server-side sessions.
8. **Flyway-managed schema.** Hibernate is set to `validate`, never `update`.

## 5. Request flow: upload

```
Client -> POST /api/v1/files (multipart, JWT)
  -> JwtAuthenticationFilter: validate token, set principal
  -> FileController: bind and validate request
  -> FileService:
       check quota, size, type allowlist
       create metadata row (UPLOADING)
       stream to StorageService (computes SHA-256)
       update row (ACTIVE, size, hash), detect duplicate
  -> Response DTO
```

## 6. Security architecture

- BCrypt password hashing.
- JWT signed with a secret read from the environment. Short expiry.
- Stateless sessions, CSRF disabled for the stateless API, CORS restricted to known origins.
- Bean Validation on every request DTO.
- Upload validation: size limit, extension and content-type allowlist, sanitized display name.
- Security headers, generic error messages, no stack traces to clients.
- Secrets only through environment variables. `.env` is git-ignored.

## 7. Configuration and environments

- `application.yml` with placeholders such as `${DB_PASSWORD}`.
- Profiles: `dev`, `test`, `prod`.
- `.env.example` is committed. `.env` is not.
- Typed `@ConfigurationProperties` classes for JWT, storage, and upload limits.

## 8. Deployment topology (Docker Compose)

```
docker-compose.yml
  postgres  (volume: pgdata)
  minio     (volume: miniodata, console on :9001)
  cloudsync-app (built from Dockerfile, added in Phase 14)
```

During development the app runs on the host while Compose runs PostgreSQL and MinIO.

Host ports: PostgreSQL is published on `127.0.0.1:5433` (container port 5432), because a local PostgreSQL service already occupies 5432 on the development machine. MinIO uses `127.0.0.1:9000` (S3 API) and `127.0.0.1:9001` (console). Binding to 127.0.0.1 keeps the services unreachable from other machines on the network.

## 9. Testing strategy

- Unit tests (JUnit 5 + Mockito) for services and utilities.
- Repository and integration tests with Testcontainers (PostgreSQL, MinIO).
- Security tests: unauthenticated access is rejected, and cross-user access is denied.
- Web layer tests with MockMvc.

## 10. CI/CD
GitHub Actions runs `mvn verify` on every push and pull request. Docker image build is added later.

## 11. Phase 1 implementation status

| Area | Implemented |
|---|---|
| Build | Maven, Java 21, Spring Boot 4.1.1 |
| Entry point | `CloudSyncApplication` |
| Health | `GET /api/v1/health` (controller -> service -> DTO) and `GET /actuator/health` (includes the database check) |
| Configuration | `application.yml` with placeholders, `.env` import (git-ignored), no credential defaults |
| Security baseline | Stateless, CSRF off, form login and HTTP basic off, only health endpoints public, everything else denied |
| Local infrastructure | `docker-compose.yml` with PostgreSQL 17 and MinIO |
| Tests | Unit tests for `HealthService` and `HealthController` |

Configuration flow: `.env` (local, git-ignored) supplies values to both Docker Compose (variable substitution) and Spring Boot (`spring.config.import`), so there is a single source of local configuration. `.env.example` documents the keys.

Added in Phase 2: Flyway migrations, `User` and `FileMetadata` entities and repositories, the MinIO client and bucket initializer, and the `/api/v1/health/dependencies` connectivity check.

Added in Phase 3 (details in [SECURITY.md](SECURITY.md)): registration and login, BCrypt password hashing, JWT access tokens (HS256, signed and verified with Spring Security's own JWT support), the Bearer-token filter, URL authorization rules with USER and ADMIN roles, an explicit CORS allow-list, and one JSON error format for every failure, including those raised inside the security filters.

Request path for a protected call: `CorsFilter` -> `BearerTokenAuthenticationFilter` (verifies the JWT, builds the authentication from the `sub` and `roles` claims) -> authorization rules -> controller -> service. The caller's id is always read from the verified token through `CurrentUser`, never from request input.

Added in Phase 4 (file management):

| Piece | Role |
|---|---|
| `FileController` | HTTP only: multipart upload, list/search, metadata, download, delete. Gets the caller from the token |
| `FileService` | Validation, ownership, and the upload/delete protocols below |
| `StorageService` / `MinioStorageService` | `store`, `open`, `delete` by object key. SDK errors become a generic `StorageException` |
| `DigestingInputStream` | Computes SHA-256 and the byte count while the upload streams to MinIO (single pass, no full copy in memory) |
| `FilenameSanitizer`, `FileTypePolicy` | Display-name cleaning (no path traversal) and the extension + magic-number allowlist |
| `FileSpecifications` | Optional WHERE conditions for search, built with the JPA Criteria API (bind parameters, no SQL text from users) |
| `StaleFileCleaner` | Scheduled job that finishes interrupted uploads and deletes |
| `GlobalExceptionHandler` | Now complete: every error, including Spring's own (405, 415, unknown URL) and unexpected ones (generic 500), uses the standard envelope |

**Keeping database and storage consistent.** They cannot share a transaction, so `FileService` is deliberately not `@Transactional`: each repository call commits on its own, and the order of steps makes every failure repairable.

```
UPLOAD                                       DELETE
1. INSERT row  status=UPLOADING (commit)     1. UPDATE row status=DELETING (commit)   -> file invisible
2. stream bytes to MinIO (+ SHA-256)         2. remove object from MinIO
3. UPDATE row  status=ACTIVE, size, hash     3. DELETE row
on failure: remove object, remove row        on failure: keep row, the cleanup job retries
```

Invariant: **an object in storage always has a database row** (the row is created first and removed last). A crash can therefore leave a stale `UPLOADING` or `DELETING` row, but never an unknown object. `StaleFileCleaner` runs every 10 minutes and, for `UPLOADING` rows older than 1 hour and `DELETING` rows older than 2 minutes, removes the object (removing a missing object is not an error) and then the row. It is safe to run on several instances at once.

Why not hold a database transaction around the upload: a slow upload would keep a pooled connection busy for its whole duration, and the transaction could not roll back MinIO anyway.

Download: ownership is checked first, then the object is streamed to the response in chunks. The response is written directly rather than returned as a Spring `Resource`, so an HTTP `Range` header cannot make the framework read the one-shot stream twice.

Not yet present: folders, duplicate detection, quota, trash (later phases), Testcontainers integration tests (Phase 12), login rate limiting (hardening).

## 12. Scalability notes (for interviews, not v1 scope)
The stateless app can scale horizontally behind a load balancer. MinIO supports distributed mode. PostgreSQL can add read replicas. Pre-signed URLs could offload transfers from the app.
