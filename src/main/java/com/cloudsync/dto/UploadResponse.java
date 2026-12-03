package com.cloudsync.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * The answer to an upload: the normal file fields plus duplicate information. The fields are flat
 * (not nested) so that clients reading {@code id} or {@code sizeBytes} keep working.
 *
 * @param duplicate   true if the same user already has another file with identical content
 * @param duplicateOf id of the oldest such file, or null
 */
public record UploadResponse(
        UUID id,
        String originalFilename,
        String contentType,
        long sizeBytes,
        String sha256,
        Instant uploadedAt,
        boolean duplicate,
        UUID duplicateOf) {

    public static UploadResponse of(FileResponse file, UUID duplicateOf) {
        return new UploadResponse(file.id(), file.originalFilename(), file.contentType(), file.sizeBytes(),
                file.sha256(), file.uploadedAt(), duplicateOf != null, duplicateOf);
    }
}
