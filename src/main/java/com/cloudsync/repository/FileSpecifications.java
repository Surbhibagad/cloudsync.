package com.cloudsync.repository;

import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/**
 * Building blocks for the file search query.
 *
 * <p>A {@link Specification} is one WHERE condition. They are combined with {@code .and(...)}, so the
 * optional filters (name, type, size, dates) are added only when the caller supplied them. Everything
 * is built with the JPA Criteria API, which sends user input to the database as bind parameters,
 * never as part of the SQL text, so search text cannot inject SQL.
 */
public final class FileSpecifications {

    private static final char ESCAPE = '\\';

    private FileSpecifications() {
    }

    public static Specification<FileMetadata> ownedBy(UUID ownerId) {
        return (root, query, cb) -> cb.equal(root.get("owner").get("id"), ownerId);
    }

    public static Specification<FileMetadata> hasStatus(FileStatus status) {
        return (root, query, cb) -> cb.equal(root.get("status"), status);
    }

    /** Case-insensitive "contains" on the file name. Wildcards typed by the user are matched literally. */
    public static Specification<FileMetadata> nameContains(String text) {
        String pattern = "%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> cb.like(cb.lower(root.get("originalFilename")), pattern, ESCAPE);
    }

    /** Exact content type, or a whole family when the value ends with "/*" (for example "image/*"). */
    public static Specification<FileMetadata> hasContentType(String contentType) {
        String value = contentType.toLowerCase(Locale.ROOT);
        if (value.endsWith("/*")) {
            String prefix = escapeLike(value.substring(0, value.length() - 1)) + "%";
            return (root, query, cb) -> cb.like(cb.lower(root.get("contentType")), prefix, ESCAPE);
        }
        return (root, query, cb) -> cb.equal(cb.lower(root.get("contentType")), value);
    }

    public static Specification<FileMetadata> sizeAtLeast(long bytes) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.<Long>get("fileSize"), bytes);
    }

    public static Specification<FileMetadata> sizeAtMost(long bytes) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.<Long>get("fileSize"), bytes);
    }

    public static Specification<FileMetadata> uploadedFrom(Instant from) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), from);
    }

    public static Specification<FileMetadata> uploadedTo(Instant to) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.<Instant>get("createdAt"), to);
    }

    /** In SQL LIKE, % and _ are wildcards. Escaping them makes "50%_off" search for exactly that text. */
    static String escapeLike(String value) {
        return value
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
