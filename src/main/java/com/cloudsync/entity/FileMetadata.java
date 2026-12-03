package com.cloudsync.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * Metadata of one stored file. Maps to the {@code file_metadata} table (see migration V2).
 *
 * <p>The file content is NOT stored here. It lives in object storage under {@link #getObjectKey()}.
 *
 * <p>A row is created with status UPLOADING (size and hash not known yet), becomes ACTIVE through
 * {@link #markActive(long, String)} once the bytes are safely stored, and becomes DELETING through
 * {@link #markDeleting()} when the owner deletes it. See {@link FileStatus}.
 */
@Entity
@Table(name = "file_metadata")
public class FileMetadata {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;

    @Column(name = "object_key", nullable = false, length = 512, unique = true, updatable = false)
    private String objectKey;

    @Column(name = "content_type", nullable = false, length = 255)
    private String contentType;

    /** While UPLOADING: the declared size (a reservation). After markActive: the real size. */
    @Column(name = "file_size")
    private Long fileSize;

    /** Null until the upload has finished. Lowercase hex SHA-256. */
    @Column(name = "sha256_hash", length = 64)
    private String sha256Hash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private FileStatus status;

    /** Many files belong to one owner. LAZY means the user row is loaded only when accessed. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false, updatable = false)
    private User owner;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. Not for application code. */
    protected FileMetadata() {
    }

    /** Starts a new file in status UPLOADING. Size and hash are filled in by {@link #markActive}. */
    public FileMetadata(User owner, String originalFilename, String objectKey, String contentType) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.originalFilename = Objects.requireNonNull(originalFilename, "originalFilename");
        this.objectKey = Objects.requireNonNull(objectKey, "objectKey");
        this.contentType = Objects.requireNonNull(contentType, "contentType");
        this.status = FileStatus.UPLOADING;
    }

    /**
     * Starts a new file in status UPLOADING and reserves {@code declaredSize} bytes of the owner's quota.
     * The size is provisional until {@link #markActive}.
     */
    public FileMetadata(User owner, String originalFilename, String objectKey, String contentType, long declaredSize) {
        this(owner, originalFilename, objectKey, contentType);
        if (declaredSize < 0) {
            throw new IllegalArgumentException("declaredSize must not be negative");
        }
        this.fileSize = declaredSize;
    }

    /** The bytes are stored: record the final size and hash and make the file visible. */
    public void markActive(long fileSize, String sha256Hash) {
        if (fileSize < 0) {
            throw new IllegalArgumentException("fileSize must not be negative");
        }
        this.fileSize = fileSize;
        this.sha256Hash = Objects.requireNonNull(sha256Hash, "sha256Hash");
        this.status = FileStatus.ACTIVE;
    }

    /** The owner asked to delete this file. It disappears from all queries immediately. */
    public void markDeleting() {
        this.status = FileStatus.DELETING;
    }

    public UUID getId() {
        return id;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public void setOriginalFilename(String originalFilename) {
        this.originalFilename = Objects.requireNonNull(originalFilename, "originalFilename");
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getContentType() {
        return contentType;
    }

    /** While UPLOADING this is the declared size (a reservation). */
    public Long getFileSize() {
        return fileSize;
    }

    public String getSha256Hash() {
        return sha256Hash;
    }

    public FileStatus getStatus() {
        return status;
    }

    public User getOwner() {
        return owner;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof FileMetadata that)) {
            return false;
        }
        return id != null && id.equals(that.getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    @Override
    public String toString() {
        return "FileMetadata[id=" + id + ", name=" + originalFilename + ", status=" + status + ", size=" + fileSize + "]";
    }
}
