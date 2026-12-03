package com.cloudsync.repository;

import com.cloudsync.dto.UsageByType;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    // ------------------------------------------------------------------ quota and usage

    /**
     * Total bytes of one owner's files in the given statuses. For the quota check the statuses are
     * UPLOADING (space reserved by uploads in progress) and ACTIVE. Returns 0 when there are none.
     */
    @Query("select coalesce(sum(f.fileSize), 0L) from FileMetadata f "
            + "where f.owner.id = :ownerId and f.status in :statuses")
    Long sumBytes(@Param("ownerId") UUID ownerId, @Param("statuses") Collection<FileStatus> statuses);

    long countByOwnerIdAndStatus(UUID ownerId, FileStatus status);

    /** Per content type: how many files and how many bytes, biggest first. */
    @Query("select new com.cloudsync.dto.UsageByType(f.contentType, count(f), coalesce(sum(f.fileSize), 0L)) "
            + "from FileMetadata f where f.owner.id = :ownerId and f.status = :status "
            + "group by f.contentType order by sum(f.fileSize) desc, f.contentType")
    List<UsageByType> usageByContentType(@Param("ownerId") UUID ownerId, @Param("status") FileStatus status);

    // ------------------------------------------------------------------ duplicates (always within ONE owner)

    /** The oldest OTHER active file of the same owner with the same content, if any. */
    Optional<FileMetadata> findFirstByOwnerIdAndSha256HashAndStatusAndIdNotOrderByCreatedAtAsc(
            UUID ownerId, String sha256Hash, FileStatus status, UUID excludedId);

    /** Hashes that occur more than once among one owner's files, most repeated first. */
    @Query("select f.sha256Hash from FileMetadata f where f.owner.id = :ownerId and f.status = :status "
            + "group by f.sha256Hash having count(f) > 1 order by count(f) desc, f.sha256Hash")
    List<String> findDuplicateHashes(@Param("ownerId") UUID ownerId, @Param("status") FileStatus status,
                                     Pageable pageable);

    List<FileMetadata> findByOwnerIdAndStatusAndSha256HashInOrderByCreatedAtAsc(
            UUID ownerId, FileStatus status, Collection<String> hashes);

    // ------------------------------------------------------------------ reconciliation

    /** Which of these object keys have a record? One query per batch of keys. */
    List<FileMetadata> findByObjectKeyIn(Collection<String> objectKeys);

    boolean existsByObjectKey(String objectKey);

    long countByStatus(FileStatus status);

    // The three methods below came from Phase 2. They ignore the status, so user-facing code must
    // NOT use them (a half-uploaded or half-deleted file would leak through). Kept for later phases
    // such as duplicate detection, which will add status-aware versions.

    List<FileMetadata> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    Optional<FileMetadata> findByIdAndOwnerId(UUID id, UUID ownerId);

    List<FileMetadata> findByOwnerIdAndSha256Hash(UUID ownerId, String sha256Hash);
}
