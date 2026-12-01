package com.cloudsync.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Typed object-storage settings, bound from the {@code cloudsync.storage.*} properties in
 * application.yml (which read environment variables).
 *
 * <p>{@code @Validated} makes the application refuse to start if a value is blank.
 */
@Validated
@ConfigurationProperties(prefix = "cloudsync.storage")
public record StorageProperties(
        @NotBlank String endpoint,
        @NotBlank String accessKey,
        @NotBlank String secretKey,
        @NotBlank String bucket) {

    /** Masks the credentials so they can never leak into logs by accident. */
    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", bucket=" + bucket
                + ", accessKey=***, secretKey=***]";
    }
}
