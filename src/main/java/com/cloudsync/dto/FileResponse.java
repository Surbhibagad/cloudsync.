package com.cloudsync.dto;

import com.cloudsync.entity.FileMetadata;
import java.time.Instant;
import java.util.UUID;

/**
 * What the API returns about a file. Entities are never sent to clients: this record exposes only
 * what the client needs. In particular the internal object key and the owner id are not included.
 */
public record FileResponse(
        UUID id,
        String originalFilename,
        String contentType,
        long sizeBytes,
        String sha256,
        Instant uploadedAt) {

    /** Only ACTIVE files are mapped, and those always have a size and a hash. */
    public static FileResponse from(FileMetadata file) {
        return new FileResponse(
                file.getId(),
                file.getOriginalFilename(),
                file.getContentType(),
                file.getFileSize(),
                file.getSha256Hash(),
                file.getCreatedAt());
    }
}
