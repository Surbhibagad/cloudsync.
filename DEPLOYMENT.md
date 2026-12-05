# Deployment

How to run CloudSync as containers, how the pieces fit together, and how CI checks every change.

> **Status of this document.** The Dockerfile, both Compose files, the preflight script and the CI
> workflows were written and syntax-checked (`docker compose config`, YAML parsing, shell syntax), but
> **they have not been executed yet**: the environment they were written in has no Docker daemon and no
> GitHub. Section 9 lists exactly what still has to be run, and what the first real results were.

## 1. What runs where

| Mode | Command | What runs in containers | Use for |
|---|---|---|---|
| Development | `docker compose up -d` then `mvn spring-boot:run` | PostgreSQL and MinIO only (ports published on 127.0.0.1) | Editing code with fast restarts |
| Full stack | `docker compose -f docker-compose.prod.yml --env-file .env up -d --build` | Application, PostgreSQL, MinIO (only the application port, on 127.0.0.1) | Trying the deployed shape on your PC, and real deployments |

```
Browser --HTTPS--> reverse proxy (you add this) --http--> 127.0.0.1:8080 --> [app] --+--> [postgres]   volume pgdata
                                                                                      +--> [minio]      volume miniodata
```

Both Compose files are independent: the development file is unchanged by Phase 8.

## 2. Files added in Phase 8

| File | Purpose |
|---|---|
| `Dockerfile` | Two-stage build: Maven builds the jar, a JRE-only image runs it as user 10001 |
| `.dockerignore` | Keeps `.env`, `.git`, `target`, tests and docs out of the build context |
| `docker-compose.prod.yml` | The full stack with health checks, ordering, volumes, private network |
| `.env.production.example` | Template for a production environment file |
| `scripts/preflight.ps1` | Refuses weak, reused or placeholder secrets before you start |
| `scripts/ci-smoke.sh` | HTTP end-to-end check used by CI (also runnable by hand on Linux) |
| `.github/workflows/ci.yml` | Build, test, container, smoke test, scans |
| `.github/workflows/codeql.yml` | Static security analysis |
| `.github/dependabot.yml` | Automatic update pull requests |

## 3. First start on Windows (from a clean machine)

Only **Docker Desktop** (running, WSL 2 backend) and **Git** are needed for the full stack. JDK and Maven
are needed only for development mode and for running `mvn` yourself; the image builds the jar inside Docker.

```powershell
git clone https://github.com/<your-username>/cloudsync.git
cd cloudsync

# 1. Configuration. Fresh machine: create the file and fill it in.
Copy-Item .env.example .env
notepad .env
#    Set DB_PASSWORD, MINIO_ROOT_PASSWORD to long random values, MINIO_IMAGE if you use another image.

# 2. Generate the JWT secret (once). Remove the REPLACE_WITH_GENERATED_SECRET line from .env first.
$b = New-Object byte[] 48
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
Add-Content .env ("`nJWT_SECRET=" + [Convert]::ToBase64String($b))

# 3. Check the file (development rules), then build and start everything
powershell -ExecutionPolicy Bypass -File scripts\preflight.ps1 -EnvFile .env -Local
docker compose -f docker-compose.prod.yml --env-file .env up -d --build

# 4. Watch it come up (first build downloads images and Maven dependencies: several minutes)
docker compose -f docker-compose.prod.yml --env-file .env ps
docker compose -f docker-compose.prod.yml --env-file .env logs -f app     # Ctrl+C stops watching, not the app

# 5. Open http://localhost:8080  and check from a second window:
Invoke-RestMethod http://localhost:8080/api/v1/health/dependencies        # database UP, storage UP
powershell -ExecutionPolicy Bypass -File scripts\frontend-smoke-test.ps1
```

`.env.example` already contains `COOKIE_SECURE=false`, which is what plain `http://localhost` needs (browsers
would not keep a Secure cookie on some setups). On a real HTTPS site it must be `true`, which is the production default.

Stop and start again (data stays):
```powershell
docker compose -f docker-compose.prod.yml --env-file .env down        # containers removed, volumes kept
docker compose -f docker-compose.prod.yml --env-file .env up -d
```
Delete ALL data (users, files, objects) on purpose: add `-v` to `down`. This cannot be undone.

## 4. Production deployment

1. A Linux host (or Windows server) with Docker Engine/Compose v2 and a DNS name.
2. `Copy-Item .env.production.example .env.production` (or `cp`), then replace **every** value.
   Generate secrets randomly; do not reuse a development value. The file must stay untracked:
   `git check-ignore .env.production` must print its name.
3. Run the preflight check. It fails on placeholders, secrets shorter than 20 characters, an invalid or short
   JWT secret, equal secrets, `COOKIE_SECURE` other than `true`, and an environment file that Git tracks:
   ```powershell
   powershell -ExecutionPolicy Bypass -File scripts\preflight.ps1 -EnvFile .env.production
   ```
   (On Linux without PowerShell, check the same list by hand; `pwsh` also runs the script.)
4. Start: `docker compose -f docker-compose.prod.yml --env-file .env.production up -d --build`
5. Put a reverse proxy with HTTPS in front of `127.0.0.1:8080` (Caddy, nginx, Traefik, or your cloud load
   balancer). Example Caddyfile, which also obtains the certificate:
   ```
   files.example.com {
       reverse_proxy 127.0.0.1:8080
       request_body {
           max_size 1100MB
       }
   }
   ```
   The proxy must allow request bodies up to `MAX_STREAM_FILE_SIZE` (1 GB by default) and not buffer them
   in memory, or large uploads will fail at the proxy before they reach the application.
6. Verify: `curl https://files.example.com/api/v1/health/dependencies` shows `UP` for both.

## 5. Configuration (environment variables)

All settings are environment variables. Nothing secret is in the repository, the image or the Compose
files; Compose refuses to start if a required secret is missing. Required (no default): `DB_NAME`,
`DB_USER`, `DB_PASSWORD`, `MINIO_IMAGE`, `MINIO_ROOT_USER`, `MINIO_ROOT_PASSWORD`, `JWT_SECRET`.

Optional with safe defaults in the full-stack file: `MINIO_BUCKET`, `JWT_EXPIRATION_MINUTES` (60),
`JWT_ISSUER`, `CORS_ALLOWED_ORIGINS`, `MAX_FILE_SIZE` (100MB), `MAX_STREAM_FILE_SIZE` (1GB),
**`COOKIE_SECURE` (true)**, **`SWAGGER_ENABLED` (false)**, `RECONCILE_*`, `APP_PORT` (8080),
`APP_MEMORY` (1500m), `POSTGRES_IMAGE`, `HELPER_IMAGE`. `.env.example` documents each one.

The full-stack file forces `DB_HOST=postgres`, `DB_PORT=5432` and `MINIO_ENDPOINT=http://minio:9000`,
because inside the Compose network the services find each other by name; the `localhost` values in the
development `.env` do not apply there.

## 6. How the design meets the requirements

| Requirement | How |
|---|---|
| Production-oriented Dockerfile | Multi-stage, JRE-only runtime, layer caching, `ExitOnOutOfMemoryError`, graceful `SIGTERM` (the JVM is process 1) |
| Non-root | Application: uid 10001. PostgreSQL: the official image drops to `postgres`. MinIO: uid 65532 (a one-shot helper hands the volume to that uid once). Helpers run as nobody or with only `CHOWN` |
| Minimal exposure | PostgreSQL and MinIO publish **no** ports; the application is published on `127.0.0.1` only; the `backend` network is `internal` (no outbound route) |
| Hardening | `read_only` root file system plus a RAM `/tmp` for the app, `cap_drop: ALL`, `no-new-privileges`, memory limit |
| Persistent volumes | `pgdata` (database) and `miniodata` (objects), named volumes that survive `down` and rebuilds |
| Health checks | PostgreSQL: `pg_isready`. Application: liveness endpoint (no dependency calls, so a database blip does not get it killed). MinIO: waited for by `minio-ready` because its image has no shell |
| Readiness and ordering | `postgres` healthy and `minio-ready` finished before the application starts. The application also fails fast and is restarted (`unless-stopped`) if storage is still not usable |
| Credentials | No defaults for secrets, no secrets in files that Git tracks, `.dockerignore` keeps `.env` out of the image, preflight blocks development values |
| Pinned versions | Maven: Spring Boot 4.1.1 BOM plus explicit plugin versions in `pom.xml`. Images: `postgres:17-alpine`, `busybox:1.37`, `maven:3.9-eclipse-temurin-21`, `eclipse-temurin:21-jre-alpine`. Updates arrive through Dependabot pull requests that must pass CI |

## 7. CI (GitHub Actions)

`ci.yml` runs on every push to `main`, every pull request and on demand:

1. **Repository hygiene**: fails if an environment or key file is tracked; checks the preflight script rejects the development template.
2. **Build and test**: `mvn verify`: unit tests, jar, Testcontainers integration tests, JaCoCo. The test counts are written to the job summary and the reports are kept as artifacts.
3. **Container**: generates throw-away credentials, runs preflight, validates both Compose files, builds the image, starts the **whole stack**, waits for healthy, checks the app runs as non-root with a read-only file system, checks PostgreSQL and MinIO publish no host port, runs `scripts/ci-smoke.sh` (register, login, upload, byte-exact download, user isolation, delete), then removes and re-creates every container and proves the data survived in the volumes. Finally Trivy scans the image.
4. **Dependency and secret scan**: Trivy filesystem scan (vulnerable dependencies in `pom.xml`, committed secrets, Dockerfile misconfiguration).
5. **Dependency review** on pull requests: blocks new dependencies with known high-severity vulnerabilities.

`codeql.yml` runs CodeQL for Java and JavaScript on push, pull request and weekly.
`dependabot.yml` opens weekly update pull requests for Maven, Docker, Compose and Actions.

No CI step needs a repository secret. Recommended repository settings: protect `main` and require the
CI checks; enable "Dependency graph" and "Dependabot alerts" (both free on public repositories).

## 8. Operating notes

- **Logs:** `docker compose -f docker-compose.prod.yml --env-file .env logs -f app` (JSON-less plain text on stdout).
- **Backups:** back up both volumes together (database and objects must match). Example for the database:
  `docker compose -f docker-compose.prod.yml --env-file .env exec postgres pg_dump -U <DB_USER> <DB_NAME> > backup.sql`.
  Copy the `miniodata` volume with your normal volume backup tool while the stack is stopped, or use MinIO replication.
  Test a restore before you rely on it. This is not automated yet.
- **Upgrades:** `git pull`, then `up -d --build`. Flyway migrations run on start. Take a backup first.
- **Rotating secrets:** change the value in the environment file and `up -d`. Changing `JWT_SECRET` signs every user out.
  Changing `DB_PASSWORD` or the MinIO password on an existing volume also needs the password changed inside PostgreSQL/MinIO; the volume keeps the old one.
- **Memory:** uploads above 1 MB are spooled to a 512 MB RAM-backed `/tmp`. That counts toward `APP_MEMORY`;
  raise both together if many large uploads run in parallel.

## 9. Not yet verified, and known limitations

**Not yet run by me (no Docker daemon or GitHub in my environment); the first run is the real test:**

| Item | How it gets verified |
|---|---|
| `docker build` of the Dockerfile | `docker compose -f docker-compose.prod.yml --env-file .env build` |
| Full stack start, health, ordering, volumes | Section 3, then `scripts\frontend-smoke-test.ps1` and `scripts\files-smoke-test.ps1` |
| MinIO running as uid 65532 with the helper-chowned volume | `docker compose ... logs minio` shows it started; if it fails with permission errors, tell me the log |
| The CI workflows | Push to GitHub and read the Actions tab |
| `scripts\preflight.ps1` | Run it against a bad and a good file (section 3 and 4) |

**Known limitations:**
- Image tags are pinned to major versions, not to digests, and the Chainguard MinIO image is only offered as `latest`. For fully reproducible images, pin digests (`image@sha256:...`) once you have chosen versions; Dependabot can then update them.
- GitHub Actions are referenced by version tag (`@v4`), not by commit SHA. Pinning to SHAs is stronger against a compromised action; Dependabot supports updating SHA pins.
- The application connects to MinIO with the root credentials. In a real deployment create a bucket-scoped access key and use that instead.
- There is no TLS inside the stack; TLS ends at your reverse proxy.
- No automated backups, no log shipping, no metrics endpoint beyond `/actuator/health`.
- Single instance. Running several instances needs a shared place for the in-memory pieces (for example the reconciler schedule would run once per instance).
