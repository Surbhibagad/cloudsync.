-- V5: per-user storage quota.
--
-- 1073741824 bytes = 1 GiB. An administrator can change one user's quota with:
--   UPDATE users SET storage_quota_bytes = 5368709120 WHERE email = 'someone@example.com';
ALTER TABLE users ADD COLUMN storage_quota_bytes BIGINT NOT NULL DEFAULT 1073741824;
ALTER TABLE users ADD CONSTRAINT ck_users_quota_not_negative CHECK (storage_quota_bytes >= 0);

-- From this migration on, an UPLOADING row already stores the DECLARED size in file_size.
-- That reserves the space, so several uploads running at the same time cannot together exceed the
-- quota. markActive() later overwrites it with the real size (which is always the same number).

-- Used by the quota check and the usage report: SUM(file_size) per owner and status.
-- INCLUDE (file_size) lets PostgreSQL answer the sum from the index alone, without reading the table.
CREATE INDEX idx_file_metadata_owner_status ON file_metadata (owner_id, status) INCLUDE (file_size);
