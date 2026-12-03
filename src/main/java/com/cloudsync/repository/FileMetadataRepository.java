package com.cloudsync.repository;

import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

/**
 * Database access for file metadata.
 *
 * <p>Every query that serves a user is scoped by owner and status. This is the foundation for
 * "a user can only see their own files": the service layer always passes the authenticated user's id.
 *
 * <p>{@link JpaSpecificationExecutor} adds {@code findAll(Specification, Pageable)}, which is how the
 * optional search filters are combined (see {@link FileSpecifications}).
 */
public interface FileMetadataRepository
        extends JpaRepository<FileMetadata, UUID>, JpaSpecificationExecutor<FileMetadata> {

    /**
     * The only lookup used for user-facing operations. Returns empty if the file does not exist,
     * belongs to someone else, or is not in the requested status. The caller cannot tell these
     * cases apart, so another user's file ids reveal nothing.
     */
    Optional<FileMetadata> findByIdAndOwnerIdAndStatus(UUID id, UUID ownerId, FileStatus status);

    /** For the cleanup job: the oldest rows stuck in a status since before {@code cutoff}, 100 at a time. */
    List<FileMetadata> findTop100ByStatusAndUpdatedAtBeforeOrderByUpdatedAtAsc(FileStatus status, Instant cutoff);

    // The three methods below came from Phase 2. They ignore the status, so user-facing code must
    // NOT use them (a half-uploaded or half-deleted file would leak through). Kept for later phases
    // such as duplicate detection, which will add status-aware versions.

    List<FileMetadata> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    Optional<FileMetadata> findByIdAndOwnerId(UUID id, UUID ownerId);

    List<FileMetadata> findByOwnerIdAndSha256Hash(UUID ownerId, String sha256Hash);
}
