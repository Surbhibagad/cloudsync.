# CloudSync – Planned REST API

**Status:** v0.2. Authentication, health and connectivity endpoints are implemented (Phase 3). File, folder and usage endpoints are still planned.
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
| 409 | `EMAIL_ALREADY_REGISTERED` | Registration with an email that already has an account |

### Status codes
200 OK, 201 Created, 204 No Content, 400 validation error, 401 unauthenticated, 403 forbidden, 404 not found (also for other users' resources), 409 conflict, 413 payload too large, 415 unsupported type, 422 quota exceeded, 500 internal error.

### CORS
Browsers may call the API only from the origins listed in `CORS_ALLOWED_ORIGINS` (exact origins, no wildcards). Allowed methods: GET, POST, PATCH, DELETE, OPTIONS. Allowed request headers: `Authorization`, `Content-Type`. Cookies are not used.

### Pagination
`?page=0&size=20&sort=uploadedAt,desc`. Responses include `content`, `page`, `size`, `totalElements`, `totalPages`.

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

### GET /auth/me
Header: `Authorization: Bearer <accessToken>`. Response `200`: the same user object as registration. `401 UNAUTHORIZED` for a missing, invalid or expired token.

### Roles and URL rules
| URL | Who |
|---|---|
| `POST /auth/register`, `POST /auth/login`, `GET /health`, `GET /health/dependencies`, `GET /actuator/health` | everyone |
| `/admin/**` | role ADMIN only (`403 FORBIDDEN` for a normal user). No admin endpoints exist yet |
| everything else | any authenticated user. Unknown URLs also answer `401` without a token, so the API does not reveal which paths exist |

## 3. Files

| Method | Path | Description |
|---|---|---|
| POST | `/files` | Upload (multipart: `file`, optional `folderId`). Response includes a `duplicate` flag. |
| GET | `/files` | List and search. Query: `q`, `folderId`, `contentType`, `from`, `to`, `status`, plus paging and sort |
| GET | `/files/{id}` | File metadata |
| GET | `/files/{id}/download` | Stream file content (`Content-Disposition: attachment`) |
| PATCH | `/files/{id}` | Rename or move (`originalFilename`, `folderId`) |
| DELETE | `/files/{id}` | Soft delete (move to trash) |
| POST | `/files/{id}/restore` | Restore from trash |
| DELETE | `/files/{id}/permanent` | Permanently delete (removes object from MinIO) |
| GET | `/files/trash` | List deleted files |
| GET | `/files/duplicates` | Groups of the user's files that share a SHA-256 |

## 4. Folders

| Method | Path | Description |
|---|---|---|
| POST | `/folders` | Create (`name`, optional `parentId`) |
| GET | `/folders` | List children (`parentId` query, root if omitted) |
| GET | `/folders/{id}` | Folder details and breadcrumb path |
| PATCH | `/folders/{id}` | Rename or move |
| DELETE | `/folders/{id}` | Delete (rule for non-empty folders to be decided in Phase 6) |

## 5. Usage

| Method | Path | Description |
|---|---|---|
| GET | `/usage` | `usedBytes`, `quotaBytes`, `fileCount`, `percentUsed` |

## 6. Operational

| Method | Path | Auth | Description |
|---|---|---|---|
| GET | `/actuator/health` | No | Liveness and readiness |
| GET | `/swagger-ui.html` | No (dev) | Swagger UI |
| GET | `/v3/api-docs` | No (dev) | OpenAPI JSON |

## 7. Example payloads (planned)

File metadata:
```json
{
  "id": "uuid", "originalFilename": "report.pdf", "contentType": "application/pdf",
  "sizeBytes": 2097152, "sha256": "…", "status": "ACTIVE",
  "folderId": null, "uploadedAt": "2026-12-01T09:00:00Z"
}
```

## 8. Authorization rules
- Every `/files`, `/folders`, and `/usage` call is scoped to the authenticated user's ID taken from the token, never from a request parameter.
- Accessing another user's resource returns 404.

## 9. Open items
Refresh tokens, rate limiting on auth endpoints, admin endpoints (future).
