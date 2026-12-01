# CloudSync – Planned REST API

**Status:** Draft v0.1 (Phase 0). Endpoints will be finalized and verified phase by phase.
**Base path:** `/api/v1`  **Format:** JSON (except uploads and downloads)
**Auth:** `Authorization: Bearer <JWT>` on everything except register, login, and health.

## 1. Conventions

### Success response (planned envelope)
```json
{ "success": true, "data": { }, "timestamp": "2026-12-01T09:00:00Z" }
```

### Error response
```json
{
  "success": false,
  "error": { "code": "FILE_NOT_FOUND", "message": "File not found", "details": [] },
  "timestamp": "2026-12-01T09:00:00Z",
  "path": "/api/v1/files/123"
}
```

### Status codes
200 OK, 201 Created, 204 No Content, 400 validation error, 401 unauthenticated, 403 forbidden, 404 not found (also for other users' resources), 409 conflict, 413 payload too large, 415 unsupported type, 422 quota exceeded, 500 internal error.

### Pagination
`?page=0&size=20&sort=uploadedAt,desc`. Responses include `content`, `page`, `size`, `totalElements`, `totalPages`.

## 2. Authentication

| Method | Path | Auth | Description |
|---|---|---|---|
| POST | `/auth/register` | No | Create account (email, password) |
| POST | `/auth/login` | No | Returns JWT and expiry |
| GET | `/auth/me` | Yes | Current user profile |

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

Register request:
```json
{ "email": "user@example.com", "password": "S3cure!Passw0rd" }
```
Login response:
```json
{ "success": true, "data": { "accessToken": "<jwt>", "tokenType": "Bearer", "expiresInSeconds": 3600 } }
```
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
