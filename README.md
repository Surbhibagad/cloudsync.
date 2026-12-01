# CloudSync – Distributed Cloud File Storage Platform

A secure, multi-user cloud storage application. Users register, log in, and upload, organize, search, download, and delete files. File contents live in MinIO (S3-compatible object storage). Metadata lives in PostgreSQL. Access is protected with Spring Security and JWT.

> **Status:** Phase 1 (project scaffold). The application starts and exposes a health endpoint. Authentication and file features are not implemented yet.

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
Java 21, Spring Boot 4.1.1, Spring Security, Spring Data JPA, PostgreSQL, MinIO, Maven, JUnit 5, Mockito, HTML/CSS/JavaScript, Docker Compose, GitHub Actions. Flyway, springdoc-openapi, the MinIO SDK, JWT support and Testcontainers are added in later phases.

## Documentation
| Document | Contents |
|---|---|
| [PRD.md](PRD.md) | Requirements and scope |
| [DESIGN.md](DESIGN.md) | UI/UX and user flows |
| [ARCHITECTURE.md](ARCHITECTURE.md) | System architecture |
| [DATABASE.md](DATABASE.md) | Database design |
| [API.md](API.md) | REST API plan |
| [AGENTS.md](AGENTS.md) | Rules for AI-assisted development |

## Prerequisites (Windows)
- JDK 21
- Apache Maven 3.9+
- Git
- Docker Desktop (running, WSL 2 backend)
- An IDE with Java and Maven support (IntelliJ IDEA or Google Antigravity)

PostgreSQL and MinIO run in Docker. A separate PostgreSQL installation is not required. If you have one on port 5432, there is no conflict: the Docker container is published on host port **5433**.

## Run locally (PowerShell)

```powershell
# 1. Create your private configuration, then edit the passwords
Copy-Item .env.example .env
notepad .env

# 2. Start PostgreSQL (and MinIO) in Docker
docker compose up -d
docker compose ps

# 3. Run the tests
mvn test

# 4. Start the application
mvn spring-boot:run
```

Check that it works (in a second PowerShell window):

```powershell
Invoke-RestMethod http://localhost:8080/api/v1/health
Invoke-RestMethod http://localhost:8080/actuator/health
```

Stop the application with `Ctrl+C`. Stop Docker with `docker compose down` (data is kept in volumes; `docker compose down -v` deletes it).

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
    │   ├── config/         # ClockConfig
    │   ├── controller/     # HealthController
    │   ├── service/        # HealthService
    │   ├── repository/     # (Phase 2)
    │   ├── entity/         # (Phase 2)
    │   ├── dto/            # HealthResponse
    │   ├── security/       # SecurityConfig
    │   ├── exception/      # (Phase 10)
    │   ├── storage/        # (Phase 4)
    │   └── util/
    ├── main/resources/application.yml
    └── test/java/com/cloudsync/   # unit tests
```

## Roadmap and progress

- [x] Phase 0: Environment and planning documents
- [ ] Phase 1: Spring Boot scaffold, Docker Compose (PostgreSQL + MinIO), config (code delivered, awaiting your verification)
- [ ] Phase 2: Flyway migrations, entities, repositories
- [ ] Phase 3: Authentication (BCrypt, JWT, Spring Security)
- [ ] Phase 4: MinIO storage layer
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
Secrets are provided through environment variables or the git-ignored `.env` file. Only `.env.example` is committed. All endpoints except the health checks are denied by default until authentication is added in Phase 3.

## License
To be decided.
