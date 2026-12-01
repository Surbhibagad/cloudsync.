package com.cloudsync.dto;

import java.time.Instant;

/**
 * Response body of the application health endpoint.
 *
 * <p>A Java record is an immutable data carrier. The compiler generates the constructor,
 * accessors, equals, hashCode and toString.
 */
public record HealthResponse(String status, String application, Instant timestamp) {
}
