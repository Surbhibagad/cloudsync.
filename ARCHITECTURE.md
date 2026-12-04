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

## 5b. Phase 5: advanced storage

### Upload with reservation (both endpoints)
```
FileController -> FileService.upload / uploadStream
  validate name, type, size, magic number (header bytes read, then re-attached)
  UploadReservationService.reserve        <-- one SHORT transaction
      SELECT user FOR UPDATE              (serialises this user's reservations)
      sum UPLOADING + ACTIVE bytes
      if used + declared > quota -> 422, nothing written
      INSERT file row (UPLOADING, file_size = declared)
  StorageService.store(stream)            <-- NO transaction, may take minutes
      DigestingInputStream computes SHA-256 and counts bytes while MinIO reads
  bytes counted == declared?  ACTIVE + real size + hash
  on any failure: delete object, delete row (abandon)
  after success, outside the try: look for a duplicate (advisory)
```
`UploadReservationService` is its own bean because Spring applies `@Transactional` through a proxy, and a method called from inside the same class bypasses it. `FileService` itself has **no** transaction on purpose: a database transaction (and its pooled connection) must never stay open while a slow network transfer runs.

### Why a row lock and not a counter or a serializable transaction
Check-then-insert is a race: two requests both read "400 MB free" and both insert 300 MB. Options: (a) a `used_bytes` counter updated with `UPDATE ... WHERE used + :n <= quota` (atomic, but a second source of truth that drifts after crashes and needs repair), (b) SERIALIZABLE isolation (correct, but throws serialization failures that must be retried), (c) lock the user's row. Option (c) was chosen: the truth stays derived from the rows themselves, nothing drifts, and the lock only serialises one user's reservations. The cost is that a single user's reservations are sequential. Reservations are milliseconds long, so this is not a practical limit.

### Compensation (what undoes what)
| Failure | What happens | What the user sees |
|---|---|---|
| Quota exceeded | nothing was written | 422 |
| Storage down or stream broken | partial object removed, row deleted, quota freed at once | 503 / 400 |
| Storage cleanup itself fails | row marked `DELETING` (invisible, not counted), cleanup job retries | 503 |
| Even that update fails (database also down) | row stays `UPLOADING`; the stale-upload job removes it after 1 hour. **The quota stays reserved until then** | 503 |
| Fewer bytes than announced arrive | object and row removed | 400 |
| Process crash mid-upload | row `UPLOADING` and maybe a partial object; stale job removes both | nothing |
| Crash after storing, before the row turns `ACTIVE` | same as above (the object has a row, so reconciliation does not touch it) | nothing |

The invariant from Phase 4 still holds: **an object in storage always has a database row** (the row is written first and removed last). The reverse, a row without an object, is possible only after outside interference such as someone deleting from MinIO directly.

### Hashing
SHA-256 is computed by `DigestingInputStream`, a wrapper that updates a `MessageDigest` with every chunk MinIO's client reads and counts the bytes. Memory use is independent of the file size. The multipart form endpoint is limited to 100 MB because Tomcat writes the whole form to a temporary file first; the streaming endpoint has no such copy.

### Large files: why streaming and not chunk sessions
Options: (a) client-driven chunk sessions (initiate, upload parts, complete: like S3's own protocol, resumable), (b) one streamed request. (a) needs a sessions table, part tracking, expiry, and a client that can slice files. (b) reuses everything already built, and MinIO's SDK splits the stream into S3 multipart parts internally (the SDK is called with an unknown part size, so it buffers one part of 5 MiB or more at a time). The price of (b): **no resume**; a network failure at 90 % restarts at 0 %. For a portfolio-sized system with a 1 GB cap this is the better trade-off; (a) is the documented upgrade path.

### Duplicate detection
Scope is always **one owner**: every query includes `owner_id`. The hash is never compared across users, so one user can never learn that another holds the same file (which would otherwise be a confirmation-of-file attack). Consequence: no cross-user deduplication of stored bytes, which would save space but needs reference counting and leaks existence through timing and quota effects.
Duplicates are **allowed and flagged** rather than refused: users do keep deliberate copies, and refusing would need the hash before the upload is accepted, which is impossible for a streamed body. Detection runs after activation and never fails the upload. It is advisory: two identical uploads finishing at the same instant can both report "not a duplicate". `GET /files/duplicates` always gives the exact picture.

### Metadata search
`GET /files` combines optional filters (name contains, content type or family, size range, date range) with the JPA Criteria API (bind parameters only, so no SQL injection). Name search is `LIKE '%text%'` on `lower(name)`, which cannot use a normal B-tree index; it is always restricted by `owner_id` first, so it scans one user's rows only. A trigram index (`pg_trgm`) is the upgrade if a user could own millions of files.

### Reconciliation: orphaned MinIO objects
An **orphan** is an object with no database row. It appears after crashes between "object stored" and "row removed", and after manual database edits. `StorageReconciler` (daily, and `POST /admin/reconcile`) lists the bucket lazily (no full list in memory), checks keys against the database in batches of 500 with one `IN` query each, and deletes orphans only if **all** safeguards pass:
1. **Grace period** (1 hour): an object younger than that is never deleted. This protects uploads whose row is being written or committed.
2. **Re-check right before deletion**: `existsByObjectKey` is asked again for each orphan, closing the window in which a record appeared during the scan.
3. **Any record, in any status, protects the object.** Only "no row at all" counts as an orphan (`UPLOADING` and `DELETING` rows belong to the other cleanup job).
4. **Cap per run** (100 deletions) bounds the damage of any bug.
5. **Circuit breaker**: with at least 10 objects, if more than 50 % look orphaned, nothing is deleted and `deletionBlocked` is reported. That pattern means "the database is the wrong one or was restored from backup", not "lots of orphans".
6. **Dry-run mode** (`RECONCILE_DELETE_ORPHANS=false`) reports without deleting.
7. **Rows without an object are reported, never deleted.** A missing object could be a storage outage; destroying the user's record is irreversible. The report count is approximate.
Cost is O(number of objects) per run, which is fine for thousands and a reason to index by prefix or use bucket inventory reports at millions.

### Error handling
`StorageService` failures become `StorageException` (503, generic message; the cause is logged, never returned). A missing object is the separate `StorageObjectMissingException`: downloading such a file gives 404 and an error log (it signals data loss, which operators must see), not a 503 that would suggest retrying.

### Trade-offs and limitations
- Quota is reserved from the *declared* size. A client that declares 1 GB and stops sending holds 1 GB of quota until the failure is detected (immediately if the connection drops, up to 1 hour in the worst case).
- Quota is enforced per user, not per request rate: someone can still start many large uploads in parallel up to their quota; there is no rate limiting yet.
- Streaming uploads are not resumable. Part size is chosen by the SDK.
- The duplicate flag can miss simultaneous identical uploads.
- No cross-user deduplication (deliberate, for privacy).
- Reconciliation depends on clocks agreeing between the application and MinIO (`lastModified` comes from MinIO); the 1-hour grace is the margin.
- A delete that races a download can cut the download short; the file was deleted, so that is acceptable.
- Quotas are changed with SQL; there is no admin API yet.
- Everything here was verified with unit tests and the smoke script against real Docker services, not with load tests.

## 5c. Phase 6: browser frontend

### Where the frontend lives and why
The pages are static files in `src/main/resources/static/` and are served by the Spring Boot application itself. (The Phase 0 plan had a separate `frontend/` folder served from another port.) Serving them from the same origin as the API is what makes the safe cookie setup possible:
- the browser sends the HttpOnly cookie only to the origin that set it, with `SameSite=Strict`;
- no CORS is needed, so no other origin is ever allowed to talk to the API with credentials;
- one jar and one `docker compose` service contain everything (the Docker phase needs no web server).

The cost is that frontend changes need an application restart (or a rebuild); during development, changes to files under `target/classes/static` appear after `mvn compile`, and the IDE can hot-reload them.

### Structure
```
static/
  login.html register.html            public pages (split layout, accessible forms)
  index.html files.html upload.html   signed-in pages, all with the same frame:
  file.html profile.html                sidebar, top bar with search, <main>
  css/app.css                         design tokens (CSS variables), light and dark, responsive
  js/api.js      fetch/XMLHttpRequest wrapper: cookie, CSRF header, error mapping, 401 handling
  js/ui.js       DOM builder h(), formatting, toasts, confirm dialog, icons
  js/shell.js    sidebar, top bar, session check, mobile menu
  js/usage.js    storage meter and the by-type bar
  js/forms.js    accessible field errors
  js/login.js register.js dashboard.js files.js upload.js file.js profile.js   one module per page
```
Plain ES modules (`<script type="module">`), no build step and no framework: every file is loaded as written. Each page script follows the same pattern: `initShell()` checks the session with `GET /auth/me` (a `401` sends the browser to `login.html?expired=1&next=...`), then the page loads its data and renders loading, empty, error and success states.

### Request flow (browser)
```
login.html -> POST /auth/login (JSON)  -> Set-Cookie: cloudsync_session (HttpOnly, SameSite=Strict, Path=/api)
files.html -> GET  /api/v1/files?...   -> cookie attached by the browser; JavaScript never sees it
upload.html-> POST /api/v1/files       -> cookie + X-Requested-With (CookieCsrfFilter), XMLHttpRequest for progress
link click -> GET  /api/v1/files/{id}/download -> a normal link; the cookie authenticates it
logout     -> POST /api/v1/auth/logout -> cookie cleared
```
Server side, `BearerTokenResolver` (in `SecurityConfig`) takes the token from the `Authorization` header first and otherwise from the cookie; everything after that (JWT validation, roles, ownership checks) is unchanged, so cookie and header requests are authorized identically. `CookieCsrfFilter` and `ContentSecurityPolicyFilter` run before the authentication filter.

### Key frontend decisions and trade-offs
- **Uploads use `XMLHttpRequest`**, because `fetch` cannot report upload progress. Files up to 100 MB use the form endpoint, larger ones the streaming endpoint. Uploads run one at a time (several in parallel would only compete for bandwidth and quota).
- **The filter state of "My files" lives in the URL** (`?q=&type=&sort=&page=`), so a view can be bookmarked and survives reload. A sequence number ensures a slow old response never overwrites a newer one.
- **Type filters** map to the API's `contentType` filter, which accepts one exact type or one family. "Images", "PDFs", "Text" and "Archives" work; Office documents have no single type, so they appear only under "All files" (a multi-value filter would need a backend change).
- **No client-side routing library.** Seven small pages are simpler and faster to understand than a single-page app; the cost is a full page load between sections.
- **Safe DOM building.** Text from the server or the user is only inserted with `textContent` (through `h()`); `innerHTML` is used only for the fixed icon constants.
- **Accessibility:** labels on every field, errors linked with `aria-describedby`, `aria-invalid`, focus moved to the first invalid field, a skip link, `aria-current` in the navigation, `role="progressbar"` with values, live regions for results and upload status, native `<dialog>` for confirmations (focus trap, Escape), visible focus rings, reduced-motion support, and colour contrast checked automatically in both themes.
- **Limitations:** no folders, no rename, no bulk actions, no resumable uploads, no change-password or edit-profile (the API has none), and the profile page is read-only. Office documents have no type filter (see above).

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

Added in Phase 5 (advanced storage): see section 5b. New classes: `UploadReservationService`, `UsageService`, `StorageReconciler`, `UsageController`, `AdminController`, `StoredObject`, `ReconcileProperties`, `QuotaExceededException`, `StorageObjectMissingException`, and the DTOs `UploadResponse`, `UsageResponse`, `UsageByType`, `DuplicateGroup`, `ReconciliationReport`.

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
