package com.cloudsync.dto;

/**
 * Result of the dependency connectivity check. Each value is {@code "UP"} or {@code "DOWN"}.
 * No hostnames, credentials or error details are included on purpose.
 */
public record ConnectivityResponse(String status, String database, String storage) {
}
