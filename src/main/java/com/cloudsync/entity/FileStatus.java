package com.cloudsync.entity;

/**
 * Where a file is in its life. Stored as text in {@code file_metadata.status}.
 *
 * <pre>
 *   UPLOADING --(bytes stored, size and hash known)--> ACTIVE --(user deletes)--> DELETING --> row removed
 * </pre>
 *
 * Only ACTIVE files are visible to users. The other two exist so that a crash between "write to the
 * database" and "write to object storage" never leaves an unexplained leftover: the cleanup job
 * finds old UPLOADING and DELETING rows and finishes the work.
 */
public enum FileStatus {
    UPLOADING,
    ACTIVE,
    DELETING
}
