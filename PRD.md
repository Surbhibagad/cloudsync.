# CloudSync – Product Requirements Document (PRD)

**Project:** CloudSync – Distributed Cloud File Storage Platform
**Purpose:** Portfolio project for Amazon SDE-I 2027 application (Job ID 10590145)
**Status:** Draft v0.1 (Phase 0)

## 1. Problem statement

People need a private, secure place to store files and reach them from any browser. CloudSync is a self-hosted cloud storage platform where each user manages their own files, with file contents in object storage and metadata in a relational database.

## 2. Goals and non-goals

### Goals
- Secure multi-user file storage with strict per-user isolation.
- Clean, maintainable layered backend that demonstrates sound engineering.
- Efficient handling of large files via streaming (never loading whole files into memory).
- Duplicate content detection through SHA-256 hashing.
- A functional web frontend.
- Reproducible local setup with Docker Compose and automated CI.

### Non-goals (to avoid overengineering)
- Microservices or Kubernetes.
- File sharing between users, public links, and real-time collaboration (listed as future work).
- Native mobile apps.
- Virus scanning and end-to-end client-side encryption (future work).

## 3. Assumptions (defaults used until you change them)

| Decision | Default |
|---|---|
| Base package | `com.cloudsync` |
| Login identifier | Email |
| Organization | Folders (hierarchical, single parent reference) |
| Delete behavior | Soft delete (status `DELETED`), then purge removes the MinIO object |
| Per-user quota | 1 GB |
| Max single file size | 100 MB |
| File type policy | Allowlist (images, PDF, text, Office docs, zip) |

## 4. Users and roles

- **USER:** manages only their own files and folders.
- **ADMIN:** reserved role for future administration. No special file access in v1.

## 5. Functional requirements

| ID | Requirement | Priority |
|---|---|---|
| FR-1 | Register with email and password | Must |
| FR-2 | Log in and receive a JWT | Must |
| FR-3 | Upload a file (optionally into a folder) | Must |
| FR-4 | Download own files | Must |
| FR-5 | Delete own files (soft delete, restore) | Must |
| FR-6 | List own files with pagination and sorting | Must |
| FR-7 | Search by name, type, folder, date range | Must |
| FR-8 | Create, rename, move, delete folders | Must |
| FR-9 | Rename and move files, edit metadata | Must |
| FR-10 | Detect duplicate content by SHA-256 | Must |
| FR-11 | Show storage usage and quota | Must |
| FR-12 | Enforce file size, type, and quota limits | Must |
| FR-13 | Large file upload with progress indication | Should |
| FR-14 | Interactive API documentation (Swagger) | Must |

## 6. Non-functional requirements

- **Security:** BCrypt password hashing, JWT auth, authorization on every file operation, validated input, server-generated object keys, no secrets in source control.
- **Performance:** Streamed upload and download with constant memory use regardless of file size.
- **Reliability:** Consistent state between PostgreSQL and MinIO (status-based upload protocol, cleanup of orphaned objects).
- **Maintainability:** Layered architecture, SOLID, consistent API responses, tests.
- **Portability:** One command (`docker compose up`) starts dependencies. Windows-first instructions.
- **Observability:** Structured logs without secrets, health endpoint.

## 7. Duplicate detection policy

A SHA-256 digest is computed while the upload is streamed. If the same user already has an ACTIVE file with the same hash, the upload is flagged as a duplicate. Policy for v1: the response reports the duplicate and the user decides (keep both or discard the new copy). Duplicates are scoped per user, so one user can never learn that another user has the same file.

## 8. Success criteria

- A new user can register, log in, upload, search, download, and delete a file end to end.
- User A can never read, list, modify, or delete user B's files (verified by automated tests).
- `mvn verify` passes locally and in GitHub Actions.
- A stranger can clone the repo and run the project by following the README.

## 9. Risks

| Risk | Mitigation |
|---|---|
| DB and object store drift apart | Status field, upload ordering, cleanup job |
| Large uploads exhaust memory | Streaming, multipart limits |
| Malicious filenames or types | Server-generated keys, allowlist, content-type checks |
| Secrets leaked to GitHub | `.gitignore`, `.env.example`, secret scanning |

## 10. Future work
File sharing, share links with expiry, versioning, resumable uploads, virus scanning, rate limiting, audit log.
