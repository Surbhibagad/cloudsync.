# CloudSync – Planned REST API

**Status:** v0.3. Authentication, health, connectivity (Phase 3) and file management (Phase 4) are implemented. Trash and restore, folders, duplicates and usage are still planned.
**Interactive docs:** Swagger UI at `http://localhost:8080/swagger-ui.html`, OpenAPI JSON at `/v3/api-docs`.
**Base path:** `/api/v1`  **Format:** JSON (except uploads and downloads)
**Auth:** `Authorization: Bearer <JWT>` on everything except register, login, and health. See [SECURITY.md](SECURITY.md) for how it works.

## 1. Conventions

### Success responses
A successful response is the resource itself, with no wrapper. For example `GET /auth/me` returns `{"id": "...", "name": "...", ...}` directly. (An earlier draft wrapped every response in `{success, data}`. Only errors use an envelope now, which keeps the frontend simpler.)

### Error response (implemented)
Every error, whether from validation, business rules or the security filters, has this shape:
```json
{
  "success": false,
  "error": { "code": "VALIDATION_ERROR", "message": "Request validation failed", "details": ["email: must be a valid email address"] },
  "timestamp": "2026-12-02T09:00:00Z"
}
```
`code` is stable and meant for programs. `message` is for humans. `details` lists field problems (field name and rule only, never the submitted value). Errors never contain stack traces, SQL, secrets or submitted passwords.

### Error codes
| HTTP | `error.code` | When |
|---|---|---|
| 400 | `VALIDATION_ERROR` | A field breaks a validation rule (see `details`) |
| 400 | `MALFORMED_REQUEST` | Missing or unparsable JSON body |
| 400 | `INVALID_REQUEST` | A business rule failed, for example a password over 72 bytes |
| 401 | `AUTHENTICATION_FAILED` | Wrong email or password at login |
| 401 | `UNAUTHORIZED` | No token, or the token is invalid, expired, forged or from another issuer. Response header: `WWW-Authenticate: Bearer` |
| 403 | `FORBIDDEN` | Authenticated, but the role does not allow it |
| 403 | `CSRF_REJECTED` | A state-changing request authenticated only by the session cookie is missing the header `X-Requested-With: CloudSync` |
| 404 | `NOT_FOUND` | The file does not exist **or belongs to another user** (same answer on purpose), or the URL does not exist |
| 405 | `METHOD_NOT_ALLOWED` | The URL exists but not for this HTTP method. Response header `Allow` lists the valid ones |
| 409 | `EMAIL_ALREADY_REGISTERED` | Registration with an email that already has an account |
| 413 | `FILE_TOO_LARGE` | The file is larger than the maximum (default 100 MB for the form upload, 1 GB for `/files/stream`) |
| 415 | `UNSUPPORTED_FILE_TYPE` | Extension not on the allowlist, or the content does not match the extension |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Wrong request `Content-Type` (for example JSON sent to the upload endpoint) |
| 422 | `QUOTA_EXCEEDED` | The upload would take the user over their storage quota. Nothing is stored |
| 500 | `INTERNAL_ERROR` | Unexpected server error. Details are only in the server log |
| 503 | `STORAGE_UNAVAILABLE` | Object storage is down. An upload that fails this way leaves nothing behind |
| 503 | `DATABASE_UNAVAILABLE` | The database cannot be reached (connection refused, pool exhausted, timeout). Nothing internal is revealed; retry shortly |

### Status codes
200 OK, 201 Created, 204 No Content, 400 validation error, 401 unauthenticated, 403 forbidden, 404 not found (also for other users' resources), 409 conflict, 413 payload too large, 415 unsupported type, 422 quota exceeded, 500 internal error, 503 storage or database unavailable.

### CORS
Browsers may call the API only from the origins listed in `CORS_ALLOWED_ORIGINS` (exact origins, no wildcards). Allowed methods: GET, POST, PATCH, DELETE, OPTIONS. Allowed request headers: `Authorization`, `Content-Type`. Cookies are not used.

### Pagination
`?page=0&size=20&sort=uploadedAt,desc`. `page` is zero-based, `size` is 1 to 100 (default 20). Responses have the shape `{content, page, size, totalElements, totalPages}`.

## 2. Authentication

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/auth/register` | No | Create an account. Always creates the USER role |
| POST | `/auth/login` | No | Returns a JWT access token and its lifetime |
| GET | `/auth/me` | Yes | The caller's own profile. The user is taken from the token, there is no id parameter |

**Status: implemented in Phase 3.**

### Authentication flow
```
1. POST /auth/register   {name, email, password}      -> 201 {id, name, email, createdAt}
2. POST /auth/login      {email, password}            -> 200 {accessToken, tokenType, expiresInSeconds}
3. GET  /anything-protected
        Authorization: Bearer <accessToken>           -> the resource, or 401 / 403
4. After expiresInSeconds the token is rejected with 401 -> the client logs in again.
```
Do not send an `Authorization` header with `register` and `login`. If one is sent, the server ignores it.

### POST /auth/register
Request:
```json
{ "name": "Ada Lovelace", "email": "ada@example.com", "password": "correct-horse-battery" }
```
| Field | Rules |
|---|---|
| `name` | required, not blank, at most 100 characters |
| `email` | required, valid email format, at most 255 characters. Stored in lowercase, so `ADA@x.com` and `ada@x.com` are the same account |
| `password` | required, 10 to 72 characters and at most 72 bytes in UTF-8 (BCrypt ignores everything beyond 72 bytes) |

Responses: `201` with the new user (no password data), `400 VALIDATION_ERROR` or `INVALID_REQUEST`, `409 EMAIL_ALREADY_REGISTERED`.
There is no `role` field in the request, so a client cannot choose one. New accounts are always `USER`.

```json
{ "id": "6f1c2a9e-0d44-4b52-9f4a-1d6a4e0b7c11", "name": "Ada Lovelace", "email": "ada@example.com", "createdAt": "2026-12-02T09:00:00Z" }
```

### POST /auth/login
Request: `{ "email": "ada@example.com", "password": "correct-horse-battery" }`

Responses: `200` with the token, `400 VALIDATION_ERROR` (missing fields), `401 AUTHENTICATION_FAILED`.
A wrong password and an unknown email give the identical response, so the API cannot be used to find out which emails have accounts.

```json
{ "accessToken": "<jwt>", "tokenType": "Bearer", "expiresInSeconds": 3600 }
```

**Two ways to authenticate afterwards.** The same login response also sets a cookie:
```
Set-Cookie: cloudsync_session=<jwt>; Max-Age=3600; Path=/api; HttpOnly; SameSite=Strict   (+ Secure when COOKIE_SECURE=true)
```
- **Scripts, curl, Swagger:** send `Authorization: Bearer <accessToken>`.
- **The browser frontend:** sends the cookie automatically (same origin) and never reads the token. State-changing requests (POST, PUT, PATCH, DELETE) that use only the cookie must also send `X-Requested-With: CloudSync`, otherwise `403 CSRF_REJECTED`. Requests with an `Authorization` header need no such header. If both are sent, the header wins.

### POST /auth/logout
Public (works even with an expired or invalid cookie). Answers `204` and clears the cookie (`Set-Cookie: cloudsync_session=; Max-Age=0; ...`). The token itself stays valid until it expires (see SECURITY.md).

### GET /auth/me
Header: `Authorization: Bearer <accessToken>`. Response `200`: the same user object as registration. `401 UNAUTHORIZED` for a missing, invalid or expired token.

### Roles and URL rules
| URL | Who |
|---|---|
| `POST /auth/register`, `POST /auth/login`, `POST /auth/logout`, `GET /health`, `GET /health/dependencies`, `GET /actuator/health` | everyone |
| `/admin/**` | role ADMIN only (`403 FORBIDDEN` for a normal user). `POST /admin/reconcile` is the only admin endpoint so far |
| everything else | any authenticated user. Unknown URLs also answer `401` without a token, so the API does not reveal which paths exist |

## 3. Files

**Status: upload, list/search, metadata, download and delete (Phase 4); streaming upload for large files, duplicate detection, quota, usage and reconciliation (Phase 5).** Trash, restore and rename/move are planned.

All endpoints need `Authorization: Bearer <token>`. They only ever see the caller's own files. A file id that belongs to someone else gives the same `404` as one that does not exist.

| Method | Path | Success | Description |
|---|---|---|---|
| POST | `/files` | 201 | Upload (multipart/form-data, part named `file`), up to 100 MB |
| POST | `/files/stream` | 201 | Upload a large file as a raw body, up to 1 GB |
| GET | `/files` | 200 | List, search, filter, page and sort the caller's files |
| GET | `/files/{id}` | 200 | One file's metadata |
| GET | `/files/{id}/download` | 200 | Stream the content as an attachment |
| DELETE | `/files/{id}` | 204 | Delete |
| PATCH | `/files/{id}` | | Planned: rename or move |
| POST | `/files/{id}/restore`, GET `/files/trash`, DELETE `/files/{id}/permanent` | | Planned: trash |
| GET | `/files/duplicates` | 200 | The caller's duplicate groups (same content, same owner) |

### POST /files
```powershell
curl.exe -H "Authorization: Bearer $token" -F "file=@C:\path\to\report.pdf" http://localhost:8080/api/v1/files
```
Response `201` with a `Location: /api/v1/files/{id}` header and the file metadata (see below).

Rules enforced by the server:
- Maximum size `MAX_FILE_SIZE` (default 100 MB): `413 FILE_TOO_LARGE`.
- Empty file, missing `file` part, or an unusable name: `400`.
- **Allowed types (allowlist):** `txt, md, csv, json, pdf, png, jpg, jpeg, gif, webp, zip, docx, xlsx, pptx`. Anything else, including HTML, SVG, scripts and executables: `415 UNSUPPORTED_FILE_TYPE`.
- The first bytes of the file must match the extension (a text file renamed `photo.png` is refused).
- The stored `contentType` comes from the extension. The `Content-Type` sent by the client is ignored.
- The file name is reduced to its last path segment and cleaned (`../../a.txt` is stored as `a.txt`). It is a display name only. The storage key is generated by the server and contains nothing from the client.

### POST /files/stream
For files too large for a form. The body is the raw file, not multipart. The server never holds the file in memory: bytes flow to MinIO while the SHA-256 is computed, and MinIO's client uploads them as S3 multipart parts internally.
```powershell
curl.exe -X POST -H "Authorization: Bearer $token" -H "Content-Type: application/octet-stream" -T C:\path\to\backup.zip "http://localhost:8080/api/v1/files/stream?filename=backup.zip"
```
- `filename` (query, required): display name. Cleaned the same way as in `POST /files`.
- `Content-Length` is **required** (the quota is reserved from it before any byte is stored). A chunked body without it gives `400`. `curl -T` sets it automatically.
- `Content-Type` must be `application/octet-stream`, otherwise `415`.
- Maximum `MAX_STREAM_FILE_SIZE` (default 1 GB): `413`. Empty body: `400`. If the connection delivers fewer bytes than announced, the upload is rolled back and nothing is kept.
- Same type allowlist and magic-number check as `POST /files` (the first 4 KB are read to check them).
- Not resumable: a broken upload starts again from zero. See the limitations in ARCHITECTURE.md.

Upload responses (both endpoints) are the file metadata plus two duplicate fields:
```json
{ "id": "...", "originalFilename": "report.pdf", "contentType": "application/pdf", "sizeBytes": 2097152,
  "sha256": "ba78...15ad", "uploadedAt": "2026-12-03T09:00:00Z",
  "duplicate": true, "duplicateOf": "6f1c2a9e-0d44-4b52-9f4a-1d6a4e0b7c11" }
```
`duplicate` is `true` when **the same user** already has an active file with identical content. `duplicateOf` is the oldest such file. The upload is accepted either way: the flag lets the client offer "you already have this". It never looks at other users' files.

### GET /files/duplicates
Groups of the caller's active files with identical content, most repeated first (at most 100 groups):
```json
[ { "sha256": "ba78...15ad", "sizeBytes": 2097152, "fileCount": 3, "wastedBytes": 4194304,
    "files": [ { "id": "...", "originalFilename": "report.pdf", "...": "..." } ] } ]
```
`wastedBytes` = `sizeBytes x (fileCount - 1)`: what you would free by keeping one copy. Nothing is deleted automatically.

### GET /files
All parameters are optional and combine with AND.

| Parameter | Meaning |
|---|---|
| `q` | File name contains this text, case-insensitive (at most 100 characters). `%` and `_` match literally |
| `contentType` | Exact (`application/pdf`) or a family (`image/*`) |
| `minSize`, `maxSize` | Size in bytes |
| `from`, `to` | Uploaded at or after / before, ISO-8601 in UTC, for example `2026-12-01T00:00:00Z` |
| `page`, `size` | Zero-based page, 1 to 100 per page (default 0 and 20) |
| `sort` | `field,asc` or `field,desc`. Fields: `uploadedAt` (default, `desc`), `originalFilename`, `sizeBytes`, `contentType`. Other fields give `400` |

Example: `GET /files?q=report&contentType=application/pdf&sort=sizeBytes,desc&page=0&size=10`

### GET /files/{id}/download
Headers: `Content-Disposition: attachment; filename*=UTF-8''...`, `Content-Type`, `Content-Length`, `X-Content-Type-Options: nosniff`. A non-UUID id gives `400`. A missing or foreign file gives a JSON `404`.

### DELETE /files/{id}
`204`. The file is invisible immediately. If object storage is briefly unavailable, removal of the stored bytes is finished by a background job, and the user still sees success.

### Failure handling between database and storage
Before anything is stored, the upload reserves its quota and records the file as `UPLOADING` in one short transaction. An upload first records the file as `UPLOADING`, then streams the bytes to MinIO, then marks it `ACTIVE`. If anything fails in between, the object and the record are removed. If even that fails (for example a crash), a background job removes records stuck in `UPLOADING` for more than 1 hour and finishes interrupted deletes (`DELETING`). Users never see non-`ACTIVE` files. Details in [ARCHITECTURE.md](ARCHITECTURE.md).

## 4. Folders

| Method | Path | Description |
|---|---|---|
| POST | `/folders` | Create (`name`, optional `parentId`) |
| GET | `/folders` | List children (`parentId` query, root if omitted) |
| GET | `/folders/{id}` | Folder details and breadcrumb path |
| PATCH | `/folders/{id}` | Rename or move |
| DELETE | `/folders/{id}` | Delete (rule for non-empty folders to be decided in Phase 6) |

## 5. Usage (implemented in Phase 5)

| Method | Path | Description |
|---|---|---|
| GET | `/usage` | Used, reserved and available bytes, quota, file count, percent, breakdown per content type |

```json
{ "usedBytes": 4194304, "reservedBytes": 0, "quotaBytes": 1073741824, "availableBytes": 1069547520,
  "fileCount": 2, "percentUsed": 0.4,
  "byContentType": [ { "contentType": "application/pdf", "fileCount": 2, "bytes": 4194304 } ] }
```
`usedBytes` counts finished files. `reservedBytes` is space held by uploads in progress. `percentUsed` covers both, rounded to one decimal. The default quota is 1 GiB per user (`users.storage_quota_bytes`). There is no endpoint to change it yet: an operator updates the column with SQL.

When a quota would be exceeded, the upload gets `422 QUOTA_EXCEEDED` and the message says how many bytes are still available.

## 6. Operational and admin

The browser frontend is served by the same application: `GET /`, `/login.html`, `/register.html`, `/index.html`, `/files.html`, `/upload.html`, `/file.html?id=...`, `/profile.html`, `/css/**` and `/js/**` are public (they contain no data). Any other unknown path answers `401`.

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/admin/reconcile` | ADMIN | Compare storage with the database now and remove orphaned objects (safeguards in ARCHITECTURE.md section 5b). Returns the report |

Report fields: `objectsScanned`, `orphansWithinGrace` (no record, but too young to delete), `orphansFound` (old enough), `orphansDeleted`, `deletionBlocked` (the circuit breaker stopped deletion), `dryRun`, `activeRecordsWithoutObject` (approximate: records that say ACTIVE but whose object was not seen; these are reported, never deleted).


| Method | Path | Auth | Description |
|---|---|---|---|
| GET | `/actuator/health` | No | Liveness and readiness |
| GET | `/swagger-ui.html` | No | Swagger UI (implemented). Use the Authorize button with the token from login. Hide it in production with `SWAGGER_ENABLED=false` |
| GET | `/v3/api-docs` | No | OpenAPI JSON (implemented) |

## 7. Example payloads

File metadata (implemented). `sha256` is the lowercase hex SHA-256 of the content. The internal storage key and the owner id are never returned:
```json
{
  "id": "6f1c2a9e-0d44-4b52-9f4a-1d6a4e0b7c11", "originalFilename": "report.pdf",
  "contentType": "application/pdf", "sizeBytes": 2097152,
  "sha256": "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
  "uploadedAt": "2026-12-03T09:00:00Z"
}
```

## 8. Authorization rules
- Every `/files`, `/folders`, and `/usage` call is scoped to the authenticated user's ID taken from the token, never from a request parameter.
- Accessing another user's resource returns 404.

## 9. Open items
Refresh tokens, rate limiting on auth and upload endpoints, an admin endpoint to change quotas, resumable uploads.
