# CloudSync – Initial Database Design

**Status:** Draft v0.1 (Phase 0). Final schema is created through Flyway migrations in Phase 2.
**Database:** PostgreSQL. Schema changes are made only through versioned migrations (`V1__...sql`, `V2__...sql`).

## 1. Entity relationship overview

```
users 1 ---- * user_roles * ---- 1 roles
users 1 ---- * folders (self-referencing parent_id)
users 1 ---- * files
folders 1 ---- * files
```

## 2. Tables

### users
| Column | Type | Constraints |
|---|---|---|
| id | UUID | PK |
| email | VARCHAR(255) | NOT NULL, UNIQUE (stored lowercase) |
| password_hash | VARCHAR(100) | NOT NULL (BCrypt) |
| enabled | BOOLEAN | NOT NULL, default true |
| storage_quota_bytes | BIGINT | NOT NULL, default 1073741824 |
| created_at | TIMESTAMPTZ | NOT NULL, default now() |
| updated_at | TIMESTAMPTZ | NOT NULL |

### roles
| Column | Type | Constraints |
|---|---|---|
| id | SMALLINT | PK |
| name | VARCHAR(30) | NOT NULL, UNIQUE (`USER`, `ADMIN`) |

### user_roles
| Column | Type | Constraints |
|---|---|---|
| user_id | UUID | FK users(id) ON DELETE CASCADE |
| role_id | SMALLINT | FK roles(id) |
| | | PK (user_id, role_id) |

### folders
| Column | Type | Constraints |
|---|---|---|
| id | UUID | PK |
| owner_id | UUID | NOT NULL, FK users(id) ON DELETE CASCADE |
| parent_id | UUID | NULL (root), FK folders(id) |
| name | VARCHAR(255) | NOT NULL |
| created_at | TIMESTAMPTZ | NOT NULL |
| | | UNIQUE (owner_id, parent_id, name) (root-level uniqueness handled with a partial index) |

### files
| Column | Type | Constraints |
|---|---|---|
| id | UUID | PK |
| owner_id | UUID | NOT NULL, FK users(id) |
| folder_id | UUID | NULL (root), FK folders(id) |
| original_filename | VARCHAR(255) | NOT NULL (display name only, sanitized) |
| object_key | VARCHAR(255) | NOT NULL, UNIQUE (`{ownerId}/{id}`, server generated) |
| content_type | VARCHAR(150) | NOT NULL |
| size_bytes | BIGINT | NOT NULL, CHECK >= 0 |
| sha256 | CHAR(64) | NULL until upload completes |
| status | VARCHAR(20) | NOT NULL: `UPLOADING`, `ACTIVE`, `DELETED` |
| uploaded_at | TIMESTAMPTZ | NOT NULL |
| updated_at | TIMESTAMPTZ | NOT NULL |
| deleted_at | TIMESTAMPTZ | NULL |

## 3. Indexes

| Index | Purpose |
|---|---|
| `users(email)` unique | login lookup |
| `files(owner_id, status, uploaded_at DESC)` | file listing |
| `files(owner_id, sha256)` where status = 'ACTIVE' | duplicate detection |
| `files(owner_id, folder_id)` | folder browsing |
| `files(owner_id, lower(original_filename))` | search (trigram index later if needed) |
| `folders(owner_id, parent_id)` | folder tree |
| `files(status, updated_at)` | cleanup of stale `UPLOADING` rows |

## 4. Design notes

- **UUID primary keys** avoid guessable IDs (prevents enumeration attacks).
- **Quota usage** is computed as `SUM(size_bytes)` over the owner's non-purged files. A cached counter may be added in Phase 9 if needed.
- **Duplicate detection** queries `(owner_id, sha256)`. The hash is not unique, because users may deliberately keep duplicates.
- **Soft delete:** `status = DELETED` plus `deleted_at`. A purge operation removes the MinIO object and the row.
- **Timestamps** use `TIMESTAMPTZ` (stored in UTC).
- **Folder cycles:** moving a folder into its own descendant must be rejected in the service layer.
- **Hibernate `ddl-auto=validate`.** Flyway is the only schema owner.

## 5. Planned migrations

| Version | Content |
|---|---|
| V1 | users, roles, user_roles, seed roles |
| V2 | folders, files, indexes |
| V3+ | later changes (for example, quota or audit fields) |

## 6. Local dependency note
PostgreSQL runs in Docker through Compose for this project, so a separate Windows PostgreSQL installation is not required. Installing one locally can cause a port 5432 conflict.
