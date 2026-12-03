# CloudSync – Security

**Status:** v0.2 (Phase 3 authentication and authorization, Phase 4 file security). Later phases add quota, rate limiting and more, and this document grows with them.

## 1. Authentication flow

```
 Client                                  CloudSync                              PostgreSQL
   |  POST /auth/register                    |                                       |
   |  {name,email,password}  --------------> | validate input                        |
   |                                         | BCrypt(password) -> hash              |
   |                                         | INSERT user (hash only)  ---------->  |
   | <------------- 201 {id,name,email,...}  |                                       |
   |                                         |                                       |
   |  POST /auth/login {email,password} ---> | SELECT user by email  ------------->  |
   |                                         | BCrypt.matches(password, hash)        |
   |                                         | sign JWT (HS256, 60 min)              |
   | <------ 200 {accessToken,expiresIn...}  |                                       |
   |                                         |                                       |
   |  GET /auth/me                           |                                       |
   |  Authorization: Bearer <jwt> ---------> | BearerTokenAuthenticationFilter:      |
   |                                         |   verify signature, expiry, issuer    |
   |                                         |   user id = "sub" claim               |
   |                                         |   roles   = "roles" claim             |
   |                                         | authorization rules                   |
   |                                         | controller -> service  ------------>  |
   | <-------------------- 200 {profile}     |                                       |
```

Where the code lives:

| Concern | Class |
|---|---|
| URL rules, CORS, password encoder | `security/SecurityConfig` |
| Signing key, JWT encoder and decoder | `config/JwtConfig`, `config/JwtProperties` |
| Creating tokens | `security/TokenService` |
| Reading the caller's id from the token | `security/CurrentUser` |
| 401 and 403 JSON responses | `security/JsonAuthenticationEntryPoint`, `security/JsonAccessDeniedHandler` |
| Registration, login, "who am I" | `service/AuthService`, `controller/AuthController` |

The "authentication filter" is Spring Security's own `BearerTokenAuthenticationFilter`, configured with `oauth2ResourceServer`. We deliberately did not write a custom JWT filter: hand-written token filters are a common source of security bugs (skipped expiry checks, accepting `alg: none`, wrong exception handling), while the framework's version is widely reviewed and tested.

## 2. Passwords

- Hashed with **BCrypt, cost factor 12**, with a random salt generated for every hash. The plain password is never stored, logged, or returned.
- `users.password_hash` holds the hash. No DTO that is returned to a client has a password field.
- Request DTOs and token DTOs override `toString()` so they cannot print passwords or tokens into logs by accident.
- Password rules: 10 to 72 characters, and at most 72 bytes in UTF-8. BCrypt silently ignores everything after byte 72, so longer passwords are rejected instead of being truncated. The same limit is enforced at login, so a password that only matches because of truncation is refused.
- Length is required, composition rules (symbols, digits) are not. Length is what matters most for resistance to guessing.
- Login always performs exactly one BCrypt comparison, even for an unknown email (against a throwaway hash). This keeps the response time of "unknown email" and "wrong password" about the same.

## 3. JSON Web Tokens

| Property | Value |
|---|---|
| Algorithm | HS256 only. Tokens with any other algorithm (including `none`) are rejected |
| Signing key | `JWT_SECRET`: random, Base64, at least 32 bytes. Read from the environment, never in source code. The application refuses to start if it is missing, not valid Base64, or too short |
| Lifetime | `JWT_EXPIRATION_MINUTES`, default 60 |
| Issuer | `JWT_ISSUER`, default `cloudsync`. Tokens from another issuer are rejected |

Claims inside a token: `iss`, `sub` (the user's UUID), `iat`, `exp`, `jti` (unique token id), `roles`.

**A JWT is signed, not encrypted.** Anyone who has a token can read its contents (decode the Base64). That is why it contains no email, name or other personal data. The signature only guarantees that nobody changed it.

**What is checked on every request:** signature, expiry (no grace period), issuer. A token that fails any check gets the same generic `401`, and the response does not say which check failed.

**Generate a secret (PowerShell).** This appends it to `.env` without printing it:
```powershell
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
Add-Content -Path .env -Value ("`nJWT_SECRET=" + [Convert]::ToBase64String($bytes))
```

## 4. Authorization

1. Public: `POST /auth/register`, `POST /auth/login`, the health endpoints.
2. `/api/v1/admin/**`: role ADMIN only.
3. Everything else: any authenticated user. This includes URLs that do not exist, so the API does not reveal which paths are real.

**The caller's identity comes only from the verified token.** No endpoint accepts a user id from the path, query or body to decide *who* is calling. `CurrentUser.id(...)` reads it from the security context. Later phases follow the same rule for files: every query is scoped by the owner id from the token, and another user's file answers `404`, so its existence is not revealed.

**Roles:** `USER` and `ADMIN`, stored in `users.role`. Registration always creates `USER`. The request DTO has no role field, and there is no API to change a role. An administrator must be created directly in the database. A role is copied into the token at login, so a role change only takes effect when the old token expires.

## 5. CORS

Only the origins in `CORS_ALLOWED_ORIGINS` (default: `http://localhost:5500`, `http://127.0.0.1:5500`, `http://localhost:3000`) may call the API from a browser.
- Exact origins only. A wildcard or empty entry stops the application at startup.
- Methods: GET, POST, PATCH, DELETE, OPTIONS. Request headers: `Authorization` and `Content-Type`.
- Credentials (cookies) are not allowed, because the API uses a header token.
- CORS is enforced by browsers. It does not stop curl or other programs, which is why authentication is still required.

## 6. CSRF

CSRF protection is switched off. It defends against browsers attaching cookies automatically. This API uses no cookies and no server sessions (`STATELESS`), and the token is sent explicitly in a header by the frontend code, so a malicious website cannot make a browser send it. If cookies are ever introduced for authentication, CSRF protection must be turned back on.

## 7. Error responses

401, 403 and all validation errors use one JSON format (see [API.md](API.md)). They never contain stack traces, SQL, tokens, submitted passwords, or the reason a token failed.

| Situation | Response |
|---|---|
| No token, bad signature, expired, wrong issuer, malformed | `401 UNAUTHORIZED` + `WWW-Authenticate: Bearer` |
| Wrong email or password | `401 AUTHENTICATION_FAILED`, identical for unknown email and wrong password |
| Valid token, wrong role | `403 FORBIDDEN` |
| Invalid input | `400 VALIDATION_ERROR` listing field names and rules |
| Email already registered | `409 EMAIL_ALREADY_REGISTERED` |

## 8. Threats and what is done about them

| Threat | Mitigation |
|---|---|
| Database leak exposes passwords | Only salted BCrypt hashes are stored |
| Forged or edited token | HS256 signature verified on every request. Tests cover a wrong key, a tampered signature, a rewritten payload and `alg: none` |
| Stolen expired token | Expiry enforced with no grace period |
| Token from another system | Issuer check |
| Weak signing key | Application refuses to start with a short or invalid secret |
| Secret committed to GitHub | Only in `.env` (git-ignored). `.env.example` holds an invalid placeholder that fails startup if used unchanged |
| Client claims to be another user | Identity is read from the token only. A test sends other user ids in the query and headers and verifies they are ignored |
| Client makes itself admin | The request type has no role field (a test checks this). Role is always USER at registration |
| Finding out which emails exist through login | Identical error and similar timing for unknown email and wrong password |
| Password truncation by BCrypt | Passwords over 72 bytes are rejected |
| Sensitive data in logs | Failed logins log no email. DTOs and properties mask passwords, tokens and secrets in `toString()` |
| Duplicate accounts through a race | Unique constraint on `users.email` in the database, mapped to `409` |
| Leaking information through error pages | `include-message` and `include-stacktrace` are off. Custom JSON for security errors |

## 8b. File security (Phase 4)

| Threat | Mitigation |
|---|---|
| Reading, downloading or deleting another user's file | Every query includes the owner id from the token and the `ACTIVE` status. Another user's id gives the same `404` as a missing file. Ownership is checked before storage is touched. Tested in `FileServiceTest` and by the smoke test with a second user |
| Path traversal through the file name | The storage key is `userId/random-uuid`, built by the server with nothing from the client. The display name is reduced to its last path segment, control characters and direction overrides are removed, leading dots are stripped (`FilenameSanitizer`) |
| Uploading executables, scripts, HTML or SVG | Extension allowlist (`FileTypePolicy`). HTML and SVG are excluded on purpose, because a browser could run script inside them |
| Disguised files (an exe renamed `.pdf`) | The first bytes must match the extension. Text types must contain no NUL bytes |
| Lying `Content-Type` header | Ignored. The server assigns the content type from the extension |
| Stored cross-site scripting through downloads | Downloads are `Content-Disposition: attachment` with `X-Content-Type-Options: nosniff` |
| Denial of service with huge uploads | Limit 100 MB (`MAX_FILE_SIZE`), enforced by Spring before the controller runs and again in the service. Files above 1 MB are spooled to disk, not held in memory. Storage uploads stream |
| SQL injection and LIKE-wildcard abuse in search | Criteria API with bind parameters. `%` and `_` typed by users are escaped. Sort fields come from a whitelist |
| Unbounded result sets | Page size capped at 100 |
| Leaking infrastructure details in errors | `StorageException` messages are generic, causes are only logged. Unexpected errors become a generic `500` |
| Orphaned or half-written data after a failure | Status protocol and cleanup job (see ARCHITECTURE.md) |
| API documentation exposing internals | Swagger only lists endpoints, no data. Switch it off with `SWAGGER_ENABLED=false` in production |

## 8c. Storage security (Phase 5)

| Concern | Measure |
|---|---|
| Learning that someone else has a file (duplicate detection) | Every hash lookup includes the caller's `owner_id`. Hashes are never compared across users and never returned for other users' files |
| Filling the disk | Per-user quota (default 1 GiB) reserved atomically before any byte is stored; per-request size caps (100 MB form, 1 GB stream) |
| Concurrent uploads to beat the quota | Reservation under a row lock; verified by a parallel-upload test |
| Spoofed `Content-Length` | Bytes are counted while streaming; a mismatch rolls the upload back |
| Streaming content type confusion | Same allowlist and magic-number check as the form upload; always served as an attachment with `nosniff` |
| Admin endpoint | `/api/v1/admin/**` needs the ADMIN role (checked in the security chain, tested for USER, ADMIN and anonymous) |
| Destructive cleanup bugs | Grace period, re-check, cap, circuit breaker and dry-run mode (see ARCHITECTURE.md) |
| Information leaks in errors | Storage errors are generic; causes are only logged |

Remaining risks: no rate limiting, so a user can still hold connections open with slow uploads; quota stays reserved by an upload for as long as it is open; admin role is granted by SQL only.

## 9. Known limitations (not yet addressed)

These are real gaps. They are listed so they are decisions, not surprises.

1. **No brute-force protection.** Login is not rate limited and accounts are not locked, so an attacker can try many passwords. BCrypt slows each try, but a limit per IP and per account is needed. Planned with the error-handling and hardening phase.
2. **No logout or token revocation.** A JWT stays valid until it expires. "Logout" in the frontend can only delete the token on the client. A stolen token works until expiry. The 60-minute lifetime limits the damage. Refresh tokens and a revocation list are possible later steps.
3. **No refresh tokens.** After expiry the user logs in again.
4. **Registration reveals whether an email is registered** (`409`). This is a usability trade-off. Hiding it would require email verification, which is out of scope.
5. **No email verification and no password reset.**
6. **Transport security is not handled by the application.** Tokens and passwords are only protected on the network if the deployment uses HTTPS. Local development uses plain HTTP. A production deployment must put the API behind HTTPS (and add HSTS).
7. **One shared secret (HS256).** Anyone who obtains `JWT_SECRET` can mint tokens for any user, including ADMIN. Rotating the secret invalidates all tokens. Key rotation without logging everyone out is not supported.
8. **Roles are read from the token**, not looked up per request. A demoted admin keeps the role until the token expires.
9. **Where the frontend stores the token** (memory, `sessionStorage`, `localStorage`) decides how exposed it is to cross-site scripting. This is decided in Phase 13.
10. **`/api/v1/health/dependencies` is public** and reports whether the database and storage are UP or DOWN. It never shows hostnames, credentials or error details, but it could be restricted later.
11. **No malware scanning and no per-user quota yet.** The type check is an allowlist plus magic numbers, not an antivirus. Quota arrives in a later phase, until then one user can store unlimited files (each at most 100 MB).
12. **Magic-number checks are shallow.** They stop disguised files, not a malformed but correctly started PDF or ZIP. Downloads are always attachments, which limits what such a file can do.
13. **A delete racing with a download** can make the download fail with `503` instead of `404`.
14. **Upload size limit and connection resets.** For a very large upload the server may close the connection instead of sending `413`, so some clients see a network error rather than the JSON message.

## 10. Verification

| What | How |
|---|---|
| Registration, login, password rules, timing guard | `AuthServiceTest` (unit tests with real BCrypt) |
| Token claims, expiry, wrong key, wrong issuer, secret rules | `TokenServiceTest` |
| Filter chain: 401/403 formats, expired, forged and tampered tokens, `alg: none`, client-supplied ids, admin rule, CORS | `AuthSecurityTest` (the real Spring Security filter chain with real signed tokens, no database) |
| CORS startup validation | `SecurityConfigTest` |
| The running application with the real database | `scripts/auth-smoke-test.ps1` |
| File rules, ownership, failure recovery | `FileServiceTest`, `StaleFileCleanerTest`, `FilenameSanitizerTest`, `FileTypePolicyTest` |
| File HTTP contract and token-only identity | `FileControllerTest` |
| Files against real PostgreSQL and MinIO, with two users | `scripts/files-smoke-test.ps1` |

Run the automated tests with `mvn test` and the smoke test against the running application with `.\scripts\auth-smoke-test.ps1`.
