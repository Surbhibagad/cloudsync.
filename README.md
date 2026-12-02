# CloudSync – Distributed Cloud File Storage Platform

A secure, multi-user cloud storage application. Users register, log in, and upload, organize, search, download, and delete files. File contents live in MinIO (S3-compatible object storage). Metadata lives in PostgreSQL. Access is protected with Spring Security and JWT.

> **Status:** Phase 3 (authentication and security). Users can register and log in and receive a JWT, protected endpoints require it, and the application connects to PostgreSQL (schema managed by Flyway) and to S3-compatible object storage. File features are not implemented yet.

## Features (planned)
- Registration and login with BCrypt and JWT
- Upload, download, soft delete, restore, and permanent delete
- Folders, rename, move, and search with pagination
- SHA-256 duplicate content detection
- Streaming uploads for large files
- Storage usage and quota
- Swagger / OpenAPI documentation
- Docker Compose environment and GitHub Actions CI

## Tech stack
Java 21, Spring Boot 4.1.1, Spring Security, Spring Data JPA, Flyway, PostgreSQL, MinIO Java SDK, Maven, JUnit 5, Mockito, HTML/CSS/JavaScript, Docker Compose, GitHub Actions. springdoc-openapi, JWT support and Testcontainers are added in later phases.

## Documentation
| Document | Contents |
|---|---|
| [PRD.md](PRD.md) | Requirements and scope |
| [DESIGN.md](DESIGN.md) | UI/UX and user flows |
| [ARCHITECTURE.md](ARCHITECTURE.md) | System architecture |
| [DATABASE.md](DATABASE.md) | Database design |
| [API.md](API.md) | REST API (implemented and planned endpoints) |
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

# 4. Run the tests
mvn test

# 5. Start the application (Flyway creates the tables, the bucket is created automatically)
mvn spring-boot:run
```

If `.env` already contains a `JWT_SECRET=REPLACE_WITH_GENERATED_SECRET` line, delete that line before step 2. Otherwise there are two `JWT_SECRET` lines and the placeholder may win, which stops the application at startup. The `.env.example` file lists every setting.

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

Stop the application with `Ctrl+C`. Stop Docker with `docker compose down` (data is kept in volumes; `docker compose down -v` deletes it).

The object storage web console is available at http://localhost:9001 (log in with `MINIO_ROOT_USER` and `MINIO_ROOT_PASSWORD`).

## Project structure

```
cloudsync/
├── pom.xml
├── docker-compose.yml
├── .env.example            # template, committed
├── .env                    # your secrets, NOT committed
└── src/
    ├── main/java/com/cloudsync/
    │   ├── CloudSyncApplication.java
    │   ├── config/         # ClockConfig, StorageProperties, MinioConfig, JwtConfig, JwtProperties, CorsProperties
    │   ├── controller/     # HealthController, ConnectivityController, AuthController
    │   ├── service/        # HealthService, ConnectivityService, AuthService
    │   ├── repository/     # UserRepository, FileMetadataRepository
    │   ├── entity/         # User, FileMetadata, Role
    │   ├── dto/            # request and response records (Register/Login/User/Token/Error ...)
    │   ├── security/       # SecurityConfig, TokenService, CurrentUser, JSON 401/403 handlers
    │   ├── exception/      # custom exceptions, GlobalExceptionHandler (completed in Phase 10)
    │   ├── storage/        # BucketInitializer
    │   └── util/
    ├── main/resources/
    │   ├── application.yml
    │   └── db/migration/   # V1 users, V2 file_metadata, V3 user role (Flyway)
    ├── test/java/com/cloudsync/   # unit tests and security tests
    └── scripts/auth-smoke-test.ps1   # end-to-end check against the running app
```

## Roadmap and progress

- [x] Phase 0: Environment and planning documents
- [x] Phase 1: Spring Boot scaffold, health endpoint, PostgreSQL in Docker Compose
- [x] Phase 2: Database and object storage: Flyway migrations, entities, repositories, MinIO connectivity
- [x] Phase 3: Authentication and security: registration, login, BCrypt, JWT, authorization, CORS
- [ ] Phase 4: Storage service layer (upload and download streaming; the client and bucket setup are already done in Phase 2)
- [ ] Phase 5: Upload, download, delete, list with authorization
- [ ] Phase 6: Metadata, folders, search, pagination
- [ ] Phase 7: Duplicate detection (SHA-256)
- [ ] Phase 8: Large file uploads
- [ ] Phase 9: Storage usage and quota
- [ ] Phase 10: Error handling and logging
- [ ] Phase 11: Swagger / OpenAPI
- [ ] Phase 12: Unit and integration testing
- [ ] Phase 13: Frontend
- [ ] Phase 14: Full Docker deployment
- [ ] Phase 15: GitHub Actions CI
- [ ] Phase 16: Final documentation and polish

## Security
Secrets are provided through environment variables or the git-ignored `.env` file. Only `.env.example` is committed. Passwords are stored as BCrypt hashes, tokens are signed JWTs, and every endpoint except register, login and the health checks requires a valid token. See [SECURITY.md](SECURITY.md) for the details and the known limitations. The storage bucket is private. The `/api/v1/health/dependencies` endpoint reports only UP or DOWN and never exposes hostnames, credentials or error details.

## License
To be decided.
