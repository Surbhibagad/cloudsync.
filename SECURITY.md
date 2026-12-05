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

1. Public: `POST /auth/register`, `POST /auth/login`, `POST /auth/logout`, the health endpoints, and the static frontend files (the pages contain no data).
2. `/api/v1/admin/**`: role ADMIN only.
3. Everything else: any authenticated user. This includes URLs that do not exist, so the API does not reveal which paths are real.

**The caller's identity comes only from the verified token** (read from the `Authorization` header or, for the browser, from the session cookie). No endpoint accepts a user id from the path, query or body to decide *who* is calling. `CurrentUser.id(...)` reads it from the security context. Later phases follow the same rule for files: every query is scoped by the owner id from the token, and another user's file answers `404`, so its existence is not revealed.

**Roles:** `USER` and `ADMIN`, stored in `users.role`. Registration always creates `USER`. The request DTO has no role field, and there is no API to change a role. An administrator must be created directly in the database. A role is copied into the token at login, so a role change only takes effect when the old token expires.

## 5. CORS

Only the origins in `CORS_ALLOWED_ORIGINS` (default: `http://localhost:5500`, `http://127.0.0.1:5500`, `http://localhost:3000`) may call the API from a browser.
- Exact origins only. A wildcard or empty entry stops the application at startup.
- Methods: GET, POST, PATCH, DELETE, OPTIONS. Request headers: `Authorization` and `Content-Type`.
- Credentials (cookies) are not allowed cross-origin. The browser frontend is served by this application (same origin), so it needs no CORS at all. A page on any other origin can neither send the session cookie nor add the `X-Requested-With` header (see section 6).
- CORS is enforced by browsers. It does not stop curl or other programs, which is why authentication is still required.

## 6. Browser sessions: cookie, CSRF and CSP (Phase 6)

### Why an HttpOnly cookie instead of a token in localStorage
Anything in `localStorage` or `sessionStorage` can be read by JavaScript. One cross-site scripting (XSS) bug, in our code or in a library, would let an attacker copy the token and use it from anywhere until it expires. A cookie marked **HttpOnly** is attached by the browser but is invisible to scripts, so XSS can still make requests *from the victim's open page* but cannot steal the credential. The frontend therefore stores **nothing**: no token, no password, no user data in any web storage. This is verified by the browser test.

### The session cookie
`POST /auth/login` returns the token in the body (for scripts, curl and Swagger, as before) **and** sets the cookie `cloudsync_session`:

| Attribute | Value | What it prevents |
|---|---|---|
| `HttpOnly` | on | Scripts reading the token (XSS theft) |
| `SameSite` | `Strict` | The browser sending the cookie on any request that starts from another site |
| `Path` | `/api` | Sending the cookie for page and script requests |
| `Secure` | `COOKIE_SECURE` (default `false`) | Sending the cookie over plain HTTP. **Set it to `true` in production**; with `false` it only works for `http://localhost` |
| `Max-Age` | same as the token lifetime | A cookie that outlives its token |

The browser frontend ignores the token in the login response body and never touches it.

### CSRF (cross-site request forgery)
Browsers attach cookies automatically, so cookie authentication needs a CSRF defence (this section previously said CSRF protection was off because no cookies existed). Spring's built-in CSRF filter is still disabled, and replaced by two layers:
1. `SameSite=Strict` stops browsers from sending the cookie in cross-site requests at all.
2. `CookieCsrfFilter`: a request that is authenticated **only by the cookie** and changes data (anything except GET, HEAD, OPTIONS, TRACE) must carry `X-Requested-With: CloudSync`, otherwise `403 CSRF_REJECTED`. A foreign page cannot add a custom header without a CORS preflight, and the CORS rules do not allow that header, so it cannot forge the request. (This is the "custom request header" defence from the OWASP CSRF cheat sheet.)

Requests with an `Authorization: Bearer` header need no CSRF header: browsers never add that header by themselves, so there is nothing to forge. If both a header and a cookie are sent, the header wins and the cookie is ignored. Login and register ignore any existing token or cookie, and require `Content-Type: application/json`, which a cross-site HTML form cannot send.

### Logout
`POST /auth/logout` clears the cookie and always succeeds, even with an expired or garbage cookie. A JWT is stateless, so a token that was copied elsewhere stays valid until it expires (limitation 2 below).

### Content-Security-Policy and XSS
Every response (except Swagger UI, which needs inline scripts) carries `default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'`. The pages therefore contain no inline scripts, no inline event handlers and no `style=` attributes (a test enforces this), load nothing from other sites, and cannot be embedded in another site's frame (clickjacking). The JavaScript also never inserts server or user text with `innerHTML`: file names, emails and error messages go through `textContent`. The policy is a second line of defence behind that.

### Other frontend rules
- After login the browser is sent only to a same-site page name (`next` is checked against a strict pattern), so a crafted link cannot redirect to another site.
- Every client-side check (file type, size, password length) is advisory. The server repeats all of them.
- Error messages from the API are shown as plain text.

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

## 8d. Containers and CI (Phase 8)

- The application image contains only a JRE and the jar, runs as uid 10001 with a read-only root file system, no capabilities and `no-new-privileges`. Secrets are passed as environment variables at run time and are never part of an image layer (`.dockerignore` excludes `.env`).
- In the full-stack Compose file PostgreSQL and MinIO publish no ports and sit on an `internal` network without outbound access; only the application is published, on `127.0.0.1`, for a reverse proxy that terminates TLS.
- `scripts/preflight.ps1` refuses placeholder, short, reused or development secrets, `COOKIE_SECURE` other than `true` for production, and an environment file that Git tracks.
- CI fails if an environment or key file is tracked, scans the image and the repository (dependencies, committed secrets, Dockerfile misconfiguration) with Trivy, reviews new dependencies on pull requests, and runs CodeQL. Dependabot opens update pull requests weekly.
- Limits: images are pinned to major versions, not digests; actions to version tags, not SHAs; the application uses the MinIO root key; see DEPLOYMENT.md section 9.

## 9. Known limitations (not yet addressed)

These are real gaps. They are listed so they are decisions, not surprises.

1. **No brute-force protection.** Login is not rate limited and accounts are not locked, so an attacker can try many passwords. BCrypt slows each try, but a limit per IP and per account is needed. Planned with the error-handling and hardening phase.
2. **No token revocation.** Logout clears the browser cookie, but a JWT stays valid until it expires. A token copied before logout (for example from the login response body, or a captured request) works until expiry. The 60-minute lifetime limits the damage. A revocation list or short-lived access tokens with refresh tokens are possible later steps.
3. **No refresh tokens.** After expiry the user logs in again.
4. **Registration reveals whether an email is registered** (`409`). This is a usability trade-off. Hiding it would require email verification, which is out of scope.
5. **No email verification and no password reset.**
6. **Transport security is not handled by the application.** Tokens and passwords are only protected on the network if the deployment uses HTTPS. Local development uses plain HTTP. A production deployment must put the API behind HTTPS (and add HSTS).
7. **One shared secret (HS256).** Anyone who obtains `JWT_SECRET` can mint tokens for any user, including ADMIN. Rotating the secret invalidates all tokens. Key rotation without logging everyone out is not supported.
8. **Roles are read from the token**, not looked up per request. A demoted admin keeps the role until the token expires.
9. **The login response still contains the token in its JSON body** (kept for scripts, curl and Swagger). The browser frontend ignores it, but a script running on the page during login could read it. The HttpOnly cookie protects the stored session, not that one response. A cookie-only mode for browser clients is a possible hardening step.
9b. **A login CSRF is limited, not impossible**: login requires JSON (blocking form posts), but the session fixation of an attacker's account into a victim's browser is not specifically defended.
9c. **Plain HTTP in development.** `Secure` cookies and HSTS require HTTPS, which the application does not terminate. Put it behind a TLS proxy and set `COOKIE_SECURE=true`.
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
| Cookie login/logout, cookie authentication, CSRF header rule, cookie attributes | `CookieAuthenticationTest`, `AuthCookiesTest` |
| Static pages public, CSP header, no inline scripts/styles/handlers | `StaticFrontendTest` |
| Cookie behaviour against the real application | `scripts/frontend-smoke-test.ps1` |
| The whole browser journey, cookie storage rules, accessibility, mobile layout | `frontend-tests/journey_test.py` and `frontend-tests/a11y_scan.py` (run against a mock API, see README) |

Run the automated tests with `mvn test` and the smoke test against the running application with `.\scripts\auth-smoke-test.ps1`.
