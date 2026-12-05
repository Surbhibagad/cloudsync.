# Testing and quality assurance

This file describes how CloudSync is tested, what each test class proves, how to run everything, and
what has and has not actually been run. **Only results that were really observed are written in the
Results section.** Nothing here is estimated.

## 1. Strategy

| | Unit tests | Integration tests |
|---|---|---|
| Names | `*Test` | `*IT` (package `com.cloudsync.integration`) |
| Run by | `mvn test` (Maven Surefire) | `mvn verify` (Maven Failsafe, after the unit tests) |
| Needs Docker | No | Yes (Docker Desktop running) |
| What is real | Only the class under test. Collaborators are Mockito mocks; slice tests use the real Spring Security chain with mocked services | The whole application on a random port, a real PostgreSQL 17, a real MinIO, real HTTP requests, real Flyway migrations |
| What is mocked | Database, storage | Nothing, except deliberate failure injection with a Mockito spy (see below) |
| Speed | Seconds | Minutes (containers start once per run) |

Why two kinds: unit tests are fast and pinpoint a bug to one class; integration tests prove that the
pieces actually work together (SQL, constraints, transactions, security filters, real object storage),
which mocks cannot prove. Neither replaces the other.

### Test data safety
- Integration tests never read `.env` values for infrastructure and never connect to the development
  database or bucket. They start **new, throw-away containers** (`postgres:17-alpine` and MinIO) with
  **random credentials generated per run**. The containers are removed by Testcontainers when the run ends.
- Every test registers its own users with random e-mail addresses, so tests do not depend on each other
  or on run order, and no test data is shared with the development environment.
- Test credentials and the test JWT secret exist only in test code and are not valid anywhere else.
- If Docker is not available the integration tests are **skipped, not passed**, and the report says so.

### Failure injection
Real failures are used where possible (a real database outage by pausing the PostgreSQL container, a
real missing object by deleting it from MinIO, real constraint violations). Where a failure cannot be
triggered reliably from outside (storage call fails halfway, reservation step throws), a Mockito
`@MockitoSpyBean` on `StorageService` or `UploadReservationService` makes one call throw while all other
calls still run for real. The spies are declared once in the shared base class so all integration tests
share one application context.

## 2. How to run (PowerShell, project root)

```powershell
# Unit tests only: fast, no Docker needed
mvn test

# Unit + integration tests + coverage report (Docker Desktop must be running)
mvn verify

# Everything except the integration tests
mvn verify -DskipITs

# One integration test class
mvn verify "-Dit.test=UserIsolationIT" "-Dtest=NoSuchTest" "-Dsurefire.failIfNoSpecifiedTests=false"

# Build a summary from the XML files Maven wrote (counts per class, skipped tests listed as skipped)
powershell -ExecutionPolicy Bypass -File scripts\test-report.ps1
```

Where to look afterwards: `target\surefire-reports` (unit), `target\failsafe-reports` (integration),
`target\site\jacoco\index.html` (coverage), `target\test-report.md` (generated summary).

To use another MinIO image for the integration tests (for example if the default cannot be pulled):
`$env:MINIO_IMAGE = "your/minio:tag"` before `mvn verify`.

## 3. Coverage of the twelve required areas

"Unit" = `*Test`, "IT" = `*IT`. A test is listed only if it exists in the repository; whether it passes
is shown in section 5, not here.

| # | Area | Unit tests | Integration tests |
|---|---|---|---|
| 1 | User registration | `AuthServiceTest`, `AuthSecurityTest` | `AuthenticationIT` (created user, no password leak, forced USER role and default quota, duplicate and case-insensitive e-mail, validation) |
| 2 | Login | `AuthServiceTest`, `AuthSecurityTest`, `CookieAuthenticationTest` | `AuthenticationIT` (token works, case-insensitive e-mail, identical answer for wrong password and unknown e-mail, cookie flags, logout) |
| 3 | JWT validation | `TokenServiceTest`, `AuthSecurityTest` | `AuthenticationIT` (valid forged control token, expired, wrong issuer, wrong secret, tampered payload, `alg: none`, garbage and malformed headers, CSRF rule for cookies) |
| 4 | Authorization | `AuthorizationMatrixTest` (every protected endpoint x anonymous/USER/ADMIN), `SecurityConfigTest` | `AuthorizationIT` (401/403/200 with real roles in PostgreSQL, token keeps its issued role), `UserIsolationIT` |
| 5 | File uploads | `FileServiceTest`, `FileControllerTest`, `FileTypePolicyTest`, `FilenameSanitizerTest`, `DigestingInputStreamTest` | `FileLifecycleIT` (form upload, 12 MiB streaming upload with hash check, PDF signature, server-chosen content type) |
| 6 | File downloads | `FileServiceTest`, `FileControllerTest` | `FileLifecycleIT` (exact bytes, headers, cookie download), `StorageFailureIT` (503 and vanished object) |
| 7 | File deletion | `FileServiceTest` | `FileLifecycleIT` (record and object removed, second delete 404), `StorageFailureIT` (delete cannot reach storage, finished by the cleaner) |
| 8 | Metadata retrieval | `FileControllerTest`, `FileSpecificationsTest` | `FileLifecycleIT` (metadata, unknown id 404, bad id 400, search, type filter, sort, paging, invalid parameters) |
| 9 | Duplicate detection | `FileServiceTest` | `DuplicateDetectionIT` (flagged but stored, grouping and wasted bytes, never across users, group disappears after delete) |
| 10 | Invalid file uploads | `FileTypePolicyTest`, `FilenameSanitizerTest`, `FileServiceTest` | `InvalidUploadIT` (extension, content mismatch, empty, missing part, traversal name, all stream-endpoint rules; state unchanged afterwards), `QuotaIT` |
| 11 | Storage failures | `FileServiceTest`, `MinioStorageServiceTest`, `StaleFileCleanerTest`, `StorageReconcilerTest` | `StorageFailureIT` (store fails, fails after bytes stored, cleanup also fails then cleaner repairs, delete fails, open fails, object vanished, streaming), `ReconciliationIT` |
| 12 | Database failures | `GlobalExceptionHandlerTest` (503 `DATABASE_UNAVAILABLE`, nothing leaked), `UploadReservationServiceTest` | `DatabaseFailureIT` (failure at reservation: 503, storage untouched), `DatabaseOutageIT` (real paused PostgreSQL: 503s, health shows DOWN, liveness stays up, self-recovery, no data loss), `DatabaseSchemaIT` |

Additional: `QuotaIT` (exact fit, freeing space, 8 simultaneous uploads against a quota that fits 3: exactly 3
succeed), `UserIsolationIT` (another user gets the same 404 for a foreign file as for a missing one; cannot
read, download, delete, list or search it; usage counted per user; owner taken from the token only),
`DatabaseSchemaIT` (five migrations succeeded, unique/check/foreign-key rules enforced by PostgreSQL itself).

### Declared test methods (a count of `@Test`/`@ParameterizedTest` in the source, NOT results)
Unit test classes declare 228 methods and integration test classes declare 86. Parameterized tests run
more than once, so the executed numbers in section 5 will be higher. Executed numbers come only from
the XML files, via `scripts\test-report.ps1`.

## 4. Changes made to the application while testing

Analysing the failure scenarios found one real defect: when the database was unreachable, the error
fell into the catch-all handler and the client received **500 INTERNAL_ERROR**. A database outage is a
temporary condition, not a bug. `GlobalExceptionHandler` now maps `DataAccessResourceFailureException`,
`CannotCreateTransactionException` and `TransientDataAccessException` to **503 `DATABASE_UNAVAILABLE`**
with a generic message (documented in `API.md`). `GlobalExceptionHandlerTest` and `DatabaseFailureIT`
cover it; `DatabaseOutageIT` checks it against a real outage.

The first real outage run (observed) still returned 500 because the failure arrived wrapped in a type the handler did not list. The handler now inspects the whole cause chain (`isDatabaseConnectivityProblem`), and `GlobalExceptionHandlerTest` has a wrapped-exception case.

The second real run (observed log) showed the cause: the original `SocketTimeoutException` was replaced by a failed rollback (`JpaSystemException: Unable to rollback against JDBC Connection`, caused by `SQLException: Connection is closed`). The handler now also recognises those two signatures, and `GlobalExceptionHandlerTest` has a `failed-rollback` case built from that exact chain.

## 5. Results

**Status: passing. Last full run: 2026-12-05, `mvn test` then `mvn verify` on the project owner's Windows 11 machine (Docker Desktop, Java 21), report from `scripts\test-report.ps1`, results pasted by the project owner.**

| Suite | Tests run | Passed | Failed | Errors | Skipped |
|---|---:|---:|---:|---:|---:|
| Unit tests (`*Test`, surefire, 25 classes) | 264 | 264 | 0 | 0 | 0 |
| Integration tests (`*IT`, failsafe, 12 classes, real PostgreSQL 17 and MinIO in Docker) | 86 | 86 | 0 | 0 | 0 |
| **Total** | **350** | **350** | **0** | **0** | **0** |

`mvn verify` finished with BUILD SUCCESS in about 2 minutes 11 seconds. JaCoCo line coverage: **91.6 %
(939 of 1,025 lines)** over 74 classes. This is a measure of which lines the tests execute, not of how
good the assertions are; it is reported, not enforced.

Integration tests per class (from the same run): AuthenticationIT 20, AuthorizationIT 6, DatabaseFailureIT 4,
DatabaseOutageIT 1 (about 26 s, real paused database), DatabaseSchemaIT 9, DuplicateDetectionIT 5,
FileLifecycleIT 13, InvalidUploadIT 6, QuotaIT 5, ReconciliationIT 2, StorageFailureIT 8, UserIsolationIT 7.

### History of the Phase 7 runs (all observed)
| Run | Result | What happened |
|---|---|---|
| Earlier, end of Phase 5 | `mvn test`: 199 tests, 0 failures | after the `MinioStorageServiceTest` fix |
| Phase 6 | `frontend-smoke-test.ps1`: 52 checks passed | real backend |
| First Phase 7 build | compile error | `IntegrationTestBase`: an `int` passed where MinIO needs a boxed `Long`; fixed |
| `mvn verify` run 1 | 86 run, 1 failure | `DatabaseOutageIT`: 500 instead of 503 during a real outage |
| `mvn verify` run 2 | 86 run, 1 failure | same test; the log showed the real cause (a failed rollback hid the original connection error); handler extended |
| `mvn verify` run 3 | 86 run, 0 failures | all green; this is the result in the table above |

Not covered by these numbers: the browser UI tests under `frontend-tests` and `scripts\*-smoke-test.ps1`
(run separately, see section 6).

## 6. Known gaps (honest list)

- Files above the size limit (100 MB form, 1 GB stream) are covered by unit tests only; the integration
  suite does not upload 100 MB+ files to keep the run short. The 150 MB streaming check lives in
  `scripts\storage-smoke-test.ps1`.
- The browser UI is tested by `frontend-tests` (Playwright, not part of Maven) and `scripts\frontend-smoke-test.ps1`, not by the Maven suites.
- The reconciler circuit breaker (more than 50 % orphans) is unit-tested but not integration-tested,
  because the shared test bucket cannot guarantee the ratio.
- No load or performance tests, and no penetration testing; the security tests cover the specific
  attacks listed in section 3 only.
- MinIO is tested through one image; behaviour on AWS S3 itself is not tested.
- Timing-sensitive code (stale-row ages) is tested by back-dating rows in SQL, not by waiting.

## 7. Adding tests

- Unit test: name it `FooTest`, no Spring context unless a slice is needed.
- Integration test: name it `FooIT`, extend `IntegrationTestBase`, create users with `newUser()`, never
  hard-code ids or e-mails, and assert on BOTH the HTTP answer and the stored state (`fileRows`, `objectKeys`).
- Do not name helper classes `Test*`, `*Test`, `*Tests` or `*TestCase` (Surefire would try to run them).
