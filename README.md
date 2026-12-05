# CloudSync – Distributed Cloud File Storage Platform

A secure, multi-user cloud storage application. Users register, log in, and upload, organize, search, download, and delete files. File contents live in MinIO (S3-compatible object storage). Metadata lives in PostgreSQL. Access is protected with Spring Security and JWT.

> **Status:** Phase 6 (frontend). A browser dashboard is served by the application at http://localhost:8080 : register, sign in, upload with progress, search and filter files, view details, download and delete. The session lives in an HttpOnly cookie (no tokens in localStorage). Earlier: Phase 5 (advanced storage). On top of file management: streaming upload of large files (up to 1 GB), SHA-256 duplicate detection per user, storage quotas, a usage report, and a reconciliation job that removes orphaned objects. Users can upload, download, list, search, filter, page, sort and delete their own files. Contents are streamed to MinIO, metadata is kept in PostgreSQL, and every endpoint is documented in Swagger UI at http://localhost:8080/swagger-ui.html. Folders come in a later phase.

## Features (planned)
- Registration and login with BCrypt and JWT
- Upload, download and delete (done), trash and restore (later)
- Folders, rename, move, and search with pagination
- SHA-256 duplicate content detection
- Streaming uploads for large files
- Storage usage and quota
- Swagger / OpenAPI documentation
- Docker Compose environment and GitHub Actions CI

## Tech stack
Java 21, Spring Boot 4.1.1, Spring Security, Spring Data JPA, Flyway, PostgreSQL, MinIO Java SDK, Maven, JUnit 5, Mockito, HTML/CSS/JavaScript, Docker Compose, GitHub Actions. springdoc-openapi was added in Phase 4. Testcontainers is added in a later phase.

## Documentation
| Document | Contents |
|---|---|
| [PRD.md](PRD.md) | Requirements and scope |
| [DESIGN.md](DESIGN.md) | UI/UX and user flows |
| [ARCHITECTURE.md](ARCHITECTURE.md) | System architecture |
| [DATABASE.md](DATABASE.md) | Database design |
| [API.md](API.md) | REST API (implemented and planned endpoints) |
| [DEPLOYMENT.md](DEPLOYMENT.md) | Containers, production setup, CI, operating notes |
| [SECURITY.md](SECURITY.md) | Authentication flow, security controls, known limitations |
| [AGENTS.md](AGENTS.md) | Rules for AI-assisted development |

## Prerequisites (Windows)
- JDK 21
- Apache Maven 3.9+
- Git
- Docker Desktop (running, WSL 2 backend)
- An IDE with Java and Maven support (IntelliJ IDEA or Google Antigravity)

PostgreSQL and object storage run in Docker. A separate PostgreSQL installation is not required. If you have one on port 5432, there is no conflict: the Docker container is published on host port **5433**.

### About the object storage image

MinIO removed its official `minio/minio` images from Docker Hub in 2026, so `docker pull minio/minio` fails with "pull access denied". The image is therefore a setting: `MINIO_IMAGE` in `.env`. The default in `.env.example` is `cgr.dev/chainguard/minio:latest`. Check that the image you choose can be pulled with `docker pull <image>` before you start the stack. Because the application talks to storage through the standard S3 API, the image can be replaced without code changes.

## Run locally (PowerShell)

```powershell
# 1. Create your private configuration, then edit the passwords
Copy-Item .env.example .env
notepad .env

# 2. Generate the JWT signing secret and append it to .env (it is not printed).
#    Do this once. Do NOT keep the placeholder value from .env.example.
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
Add-Content -Path .env -Value ("`nJWT_SECRET=" + [Convert]::ToBase64String($bytes))

# 3. Start PostgreSQL and object storage in Docker
docker compose up -d
docker compose ps

# 4. Run the tests (unit tests need no Docker; `mvn verify` also runs the integration tests and needs Docker Desktop running; see TESTING.md)
mvn test

# 5. Start the application (Flyway creates the tables, the bucket is created automatically)
mvn spring-boot:run
```

If `.env` already contains a `JWT_SECRET=REPLACE_WITH_GENERATED_SECRET` line, delete that line before step 2. Otherwise there are two `JWT_SECRET` lines and the placeholder may win, which stops the application at startup. The `.env.example` file lists every setting.

### Run the whole stack in Docker (no JDK or Maven needed)

```powershell
# after steps 1 and 2 above (.env created from .env.example, JWT secret added)
powershell -ExecutionPolicy Bypass -File scripts\preflight.ps1 -EnvFile .env -Local
docker compose -f docker-compose.prod.yml --env-file .env up -d --build
```

Then open http://localhost:8080. This builds the application image and starts the application, PostgreSQL and MinIO
together, with health checks and persistent volumes. See [DEPLOYMENT.md](DEPLOYMENT.md) for the production setup, CI and security notes.

Check that it works (in a second PowerShell window):

```powershell
Invoke-RestMethod http://localhost:8080/api/v1/health
Invoke-RestMethod http://localhost:8080/api/v1/health/dependencies
Invoke-RestMethod http://localhost:8080/actuator/health
```

`/api/v1/health/dependencies` reports `UP` for the database and for storage when both are reachable. If one is down it returns HTTP 503 with `DOWN` for that part.

Test authentication against the running application (registers a random user, logs in, and checks the error cases):

```powershell
.\scripts\auth-smoke-test.ps1
```

If PowerShell refuses to run the script because of its execution policy, run it with `powershell -ExecutionPolicy Bypass -File .\scripts\auth-smoke-test.ps1`.

Or by hand:

```powershell
$user = @{ name = "Ada Lovelace"; email = "ada@example.com"; password = "correct-horse-battery" } | ConvertTo-Json
Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/v1/auth/register -ContentType "application/json" -Body $user

$creds = @{ email = "ada@example.com"; password = "correct-horse-battery" } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/v1/auth/login -ContentType "application/json" -Body $creds

Invoke-RestMethod -Uri http://localhost:8080/api/v1/auth/me -Headers @{ Authorization = "Bearer $($login.accessToken)" }
```

### Use the web interface

With the application running, open **http://localhost:8080** in a browser. You are sent to the sign-in page. Choose *Create an account*, then:

| Page | What you can do |
|---|---|
| Dashboard | Storage used (split by file type), total files, free space, space wasted by duplicate copies, recent uploads |
| My files | Search by name, filter by type, sort, page, download, delete (with a confirmation) |
| Upload | Choose or drag files, per-file progress and cancel, duplicate and quota messages. Files over 100 MB are streamed |
| File details | Type, size, upload time, SHA-256 (with copy), image preview, identical copies, download, delete |
| Profile | Account details, storage, sign out |

The pages must be opened from `http://localhost:8080`, not from a file on disk or another port: the session cookie only works on the same origin as the API. In production behind HTTPS set `COOKIE_SECURE=true`.

Check the cookie behaviour against the real application (registers a random user):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\frontend-smoke-test.ps1
```

**Browser tests (optional, no backend needed).** `frontend-tests/` holds a headless-browser test of the whole journey and an accessibility scan. They run against a small mock of the API (`mock-server.js`), so they prove the pages work against the documented API, not that the Spring code matches it. They need Node.js, Python, Playwright and, for the accessibility scan, axe-core:

```powershell
npm install axe-core                       # only for the accessibility scan
pip install playwright; python -m playwright install chromium
Start-Process node -ArgumentList "frontend-tests/mock-server.js","8099" -WindowStyle Hidden
python frontend-tests/journey_test.py http://localhost:8099
python frontend-tests/a11y_scan.py node_modules\axe-core\axe.min.js http://localhost:8099
```
Stop the mock afterwards (`Get-Process node | Stop-Process`, if no other Node program is running).

### Try the file API

**Swagger UI (easiest).** Open http://localhost:8080/swagger-ui.html, run `POST /api/v1/auth/register` and `POST /api/v1/auth/login` ("Try it out"), copy the `accessToken`, press **Authorize**, paste it, and then use the **Files** endpoints. For uploads, "Choose File" appears in the `POST /api/v1/files` form.

**Smoke test (automatic).** Needs the app running, Docker up, and `curl.exe` (included with Windows 10/11):

```powershell
.\scripts\files-smoke-test.ps1              # add -SkipLargeTest to skip the 101 MB upload

# Phase 5: duplicates, quota, concurrency, 150 MB streaming upload, storage outage, reconciliation.
# It stops and restarts the MinIO container (skip with -SkipOutageTest) and edits quotas through docker exec.
powershell -ExecutionPolicy Bypass -File .\scripts\storage-smoke-test.ps1
```

Large file by hand (streaming endpoint, up to 1 GB, `Content-Length` required):

```powershell
curl.exe -X POST -H "Authorization: Bearer $token" -H "Content-Type: application/octet-stream" -T C:\path\to\backup.zip "http://localhost:8080/api/v1/files/stream?filename=backup.zip"
curl.exe -H "Authorization: Bearer $token" http://localhost:8080/api/v1/usage
curl.exe -H "Authorization: Bearer $token" http://localhost:8080/api/v1/files/duplicates
```

**By hand (PowerShell).** Use `curl.exe` for uploads. Plain `curl` in PowerShell 5.1 is an alias of `Invoke-WebRequest` and does not support `-F`:

```powershell
$token = $login.accessToken
curl.exe -H "Authorization: Bearer $token" -F "file=@C:\path\to\notes.txt" http://localhost:8080/api/v1/files
Invoke-RestMethod -Uri "http://localhost:8080/api/v1/files?q=notes&sort=uploadedAt,desc" -Headers @{ Authorization = "Bearer $token" }
curl.exe -H "Authorization: Bearer $token" -o downloaded.txt http://localhost:8080/api/v1/files/<id>/download
curl.exe -X DELETE -H "Authorization: Bearer $token" http://localhost:8080/api/v1/files/<id>
```

For Postman: create a request, set Authorization to *Bearer Token*, and for uploads use Body, then *form-data*, a key named `file` with type *File*.

Stop the application with `Ctrl+C`. Stop Docker with `docker compose down` (data is kept in volumes; `docker compose down -v` deletes it).

The object storage web console is available at http://localhost:9001 (log in with `MINIO_ROOT_USER` and `MINIO_ROOT_PASSWORD`).

## Project structure

```
cloudsync/
├── pom.xml
├── Dockerfile              # production image (multi-stage, non-root)
├── docker-compose.yml      # development: PostgreSQL + MinIO only
├── docker-compose.prod.yml # full stack: application + PostgreSQL + MinIO
├── .github/                # CI workflows (ci.yml, codeql.yml) and dependabot.yml
├── .env.example            # template, committed
├── .env.production.example # production template, committed
├── .env                    # your secrets, NOT committed
└── src/
    ├── main/java/com/cloudsync/
    │   ├── CloudSyncApplication.java
    │   ├── config/         # ClockConfig, StorageProperties, MinioConfig, JwtConfig, JwtProperties, CorsProperties, UploadProperties, SchedulingConfig, OpenApiConfig
    │   ├── controller/     # HealthController, ConnectivityController, AuthController, FileController, UsageController, AdminController
    │   ├── service/        # HealthService, ConnectivityService, AuthService, FileService, StaleFileCleaner
    │   ├── repository/     # UserRepository, FileMetadataRepository
    │   ├── entity/         # User, FileMetadata, Role
    │   ├── dto/            # request and response records (Register/Login/User/Token/Error ...)
    │   ├── security/       # SecurityConfig, TokenService, CurrentUser, AuthCookies, CookieCsrfFilter, ContentSecurityPolicyFilter, JSON 401/403 handlers
    │   ├── exception/      # custom exceptions, GlobalExceptionHandler (completed in Phase 10)
    │   ├── storage/        # StorageService, MinioStorageService, DigestingInputStream, BucketInitializer
    │   └── util/           # FilenameSanitizer, FileTypePolicy
    ├── main/resources/
    │   ├── application.yml
    │   ├── static/         # the frontend: *.html pages, css/app.css, js/*.js (served at /)
    │   └── db/migration/   # V1 users, V2 file_metadata, V3 user role, V4 file status, V5 storage quota (Flyway)
    ├── test/java/com/cloudsync/   # unit tests and security tests
    ├── frontend-tests/     # browser journey test, accessibility scan, mock API (not part of mvn test)
    └── scripts/            # auth-smoke-test.ps1, files-smoke-test.ps1, storage-smoke-test.ps1 (end-to-end checks against the running app)
```

## Roadmap and progress

- [x] Phase 0: Environment and planning documents
- [x] Phase 1: Spring Boot scaffold, health endpoint, PostgreSQL in Docker Compose
- [x] Phase 2: Database and object storage: Flyway migrations, entities, repositories, MinIO connectivity
- [x] Phase 3: Authentication and security: registration, login, BCrypt, JWT, authorization, CORS
- [x] Phase 4: File management: storage layer, upload, download, delete, list, metadata, search, filter, pagination, sorting, failure recovery, Swagger (code delivered, verified). This covers the earlier Phases 4 and 5 and the search and pagination part of Phase 6
- [x] Phase 5 (advanced storage): SHA-256 hashing, duplicate detection, streaming upload of large files, metadata search, quotas, usage report, reconciliation of orphaned objects (code delivered, verified). Covers the old Phases 7, 8 and 9
- [ ] Folders (rename, move) and trash/restore if wanted
- [ ] Phase 10: Error handling and logging
- [ ] Phase 11: Swagger / OpenAPI polish (basic documentation for every endpoint is already part of Phase 4)
- [x] Phase 7 (testing and QA): separate unit (`mvn test`) and Testcontainers integration (`mvn verify`) tests, failure scenarios, user isolation, coverage report (verified: 264 unit + 86 integration tests passing, 91.6% line coverage; see TESTING.md). This is the old Phase 12
- [ ] Phase 6 (frontend): dashboard, sign in/register, upload with progress, My files, file details, profile, HttpOnly cookie session, CSRF header guard, CSP (code delivered, awaiting verification). This is the old Phase 13
- [ ] Phase 8 (Docker and CI/CD): Dockerfile, full-stack Compose, health checks, volumes, preflight, GitHub Actions CI, CodeQL, Dependabot (code delivered, NOT yet run: see DEPLOYMENT.md section 9). This covers the old Phases 14 and 15
- [ ] Phase 16: Final documentation and polish

## Security
Secrets are provided through environment variables or the git-ignored `.env` file. Only `.env.example` is committed. Passwords are stored as BCrypt hashes, tokens are signed JWTs, and every endpoint except register, login and the health checks requires a valid token. See [SECURITY.md](SECURITY.md) for the details and the known limitations. The storage bucket is private. The `/api/v1/health/dependencies` endpoint reports only UP or DOWN and never exposes hostnames, credentials or error details.

## License
To be decided.
