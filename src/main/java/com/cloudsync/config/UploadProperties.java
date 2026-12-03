package com.cloudsync.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * Upload limits and cleanup timing, bound from {@code cloudsync.upload.*} in application.yml.
 *
 * <ul>
 *   <li>{@code maxFileSize}: the largest file accepted by the multipart form upload (for example {@code 100MB}).</li>
 *   <li>{@code maxStreamSize}: the largest file accepted by the streaming upload endpoint
 *       (for example {@code 1GB}). It is bigger because nothing is buffered on the server.</li>
 *   <li>{@code staleUploadAfter}: an UPLOADING row older than this is considered abandoned.
 *       It must be longer than the slowest legitimate upload.</li>
 *   <li>{@code staleDeleteAfter}: a DELETING row older than this is retried by the cleanup job.</li>
 *   <li>{@code cleanupInterval}: how often the cleanup job runs. ISO-8601, for example {@code PT10M}.</li>
 * </ul>
 */
@Validated
@ConfigurationProperties(prefix = "cloudsync.upload")
public record UploadProperties(
        @NotNull DataSize maxFileSize,
        @NotNull DataSize maxStreamSize,
        @NotNull Duration staleUploadAfter,
        @NotNull Duration staleDeleteAfter,
        @NotNull Duration cleanupInterval) {

    public UploadProperties {
        if (maxFileSize != null && maxFileSize.toBytes() <= 0) {
            throw new IllegalArgumentException("cloudsync.upload.max-file-size must be greater than zero");
        }
        if (maxStreamSize != null && maxStreamSize.toBytes() <= 0) {
            throw new IllegalArgumentException("cloudsync.upload.max-stream-size must be greater than zero");
        }
    }
}
