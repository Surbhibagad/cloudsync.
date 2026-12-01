package com.cloudsync.repository;

import com.cloudsync.entity.FileMetadata;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Database access for file metadata.
 *
 * <p>Every query is scoped by owner. This is the foundation for "a user can only see their own
 * files": the service layer always passes the authenticated user's id.
 */
public interface FileMetadataRepository extends JpaRepository<FileMetadata, UUID> {

    List<FileMetadata> findByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    /** Returns empty if the file does not exist OR belongs to someone else. */
    Optional<FileMetadata> findByIdAndOwnerId(UUID id, UUID ownerId);

    List<FileMetadata> findByOwnerIdAndSha256Hash(UUID ownerId, String sha256Hash);
}
