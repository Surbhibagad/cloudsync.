package com.cloudsync.dto;

/**
 * One row of the usage report: how much one content type occupies. The wrapper types
 * ({@code Long}) match what the JPQL {@code count} and {@code sum} functions return.
 */
public record UsageByType(String contentType, Long fileCount, Long bytes) {
}
