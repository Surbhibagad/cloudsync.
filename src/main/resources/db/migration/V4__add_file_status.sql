-- V4: lifecycle status for files, so uploads and deletes that are interrupted can be recovered.
--
-- A file row now exists BEFORE its bytes are fully stored (status UPLOADING) and stays for a moment
-- AFTER a delete has been requested (status DELETING). A background job finishes any of these that
-- were interrupted by a crash. Only ACTIVE rows are ever visible to users.

-- While a file is still uploading, its final size and hash are not known yet.
ALTER TABLE file_metadata ALTER COLUMN file_size   DROP NOT NULL;
ALTER TABLE file_metadata ALTER COLUMN sha256_hash DROP NOT NULL;

-- Existing rows (none in practice before Phase 4) are complete files, so they become ACTIVE.
ALTER TABLE file_metadata ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE';

ALTER TABLE file_metadata
    ADD CONSTRAINT ck_file_metadata_status CHECK (status IN ('UPLOADING', 'ACTIVE', 'DELETING'));

-- The database itself refuses an ACTIVE file that has no size or hash.
ALTER TABLE file_metadata
    ADD CONSTRAINT ck_file_metadata_active_complete
    CHECK (status <> 'ACTIVE' OR (file_size IS NOT NULL AND sha256_hash IS NOT NULL));

-- The cleanup job looks for old UPLOADING / DELETING rows.
CREATE INDEX idx_file_metadata_status_updated ON file_metadata (status, updated_at);

COMMENT ON COLUMN file_metadata.status IS 'UPLOADING = bytes not fully stored yet, ACTIVE = usable, DELETING = delete requested but not finished';
