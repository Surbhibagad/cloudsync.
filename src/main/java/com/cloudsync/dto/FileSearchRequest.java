package com.cloudsync.dto;

import java.time.Instant;

/**
 * The optional search, filter, paging and sorting parameters of {@code GET /api/v1/files}.
 * Every field may be null (meaning "not specified"). Values are validated by {@code FileService}.
 *
 * @param q           text the file name must contain (case-insensitive)
 * @param contentType exact content type ("application/pdf") or a family ("image/*")
 * @param minSize     smallest size in bytes
 * @param maxSize     largest size in bytes
 * @param from        uploaded at or after this instant (ISO-8601, for example 2026-12-01T00:00:00Z)
 * @param to          uploaded at or before this instant
 * @param page        zero-based page number (default 0)
 * @param size        page size, 1 to 100 (default 20)
 * @param sort        "field,direction" such as "uploadedAt,desc" (default). Fields: uploadedAt,
 *                    originalFilename, sizeBytes, contentType
 */
public record FileSearchRequest(
        String q,
        String contentType,
        Long minSize,
        Long maxSize,
        Instant from,
        Instant to,
        Integer page,
        Integer size,
        String sort) {
}
