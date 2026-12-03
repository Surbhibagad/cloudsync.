package com.cloudsync.service;

import com.cloudsync.config.UploadProperties;
import com.cloudsync.dto.DuplicateGroup;
import com.cloudsync.dto.FileResponse;
import com.cloudsync.dto.FileSearchRequest;
import com.cloudsync.dto.PageResponse;
import com.cloudsync.dto.UploadResponse;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.exception.FileTooLargeException;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.exception.ResourceNotFoundException;
import com.cloudsync.exception.StorageException;
import com.cloudsync.exception.StorageObjectMissingException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.FileSpecifications;
import com.cloudsync.storage.DigestingInputStream;
import com.cloudsync.storage.StorageService;
import com.cloudsync.util.FileTypePolicy;
import com.cloudsync.util.FilenameSanitizer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * All file business rules: validation, ownership, and keeping the database and object storage
 * consistent with each other.
 *
 * <p><b>Ownership.</b> Every method takes the caller's id (read from the verified token by the
 * controller) and every query includes it. A file that belongs to someone else is
 * indistinguishable from a file that does not exist: both give {@link ResourceNotFoundException}.
 *
 * <p><b>Why this class is not {@code @Transactional}.</b> The database and MinIO cannot share one
 * transaction. Wrapping a slow upload in a database transaction would also hold a connection from
 * the pool for the whole upload. Instead each repository call is its own short transaction and the
 * steps are ordered so that a failure at any point can be repaired:
 *
 * <pre>
 *  UPLOAD                                              DELETE
 *  1. reserve: lock user, check quota, save row        1. save row   status=DELETING  (commit)  file is now invisible
 *     status=UPLOADING (one transaction, see           2. remove object from storage
 *     UploadReservationService)                        3. remove row
 *  2. stream bytes to storage, hashing on the way      on failure: leave the row, the cleaner finishes it
 *  3. save row   status=ACTIVE, size, hash (commit)
 *  on failure: remove object and row. If that fails too, mark the row DELETING so the quota is
 *  freed at once and the cleaner finishes the job.
 * </pre>
 *
 * Rule that makes recovery possible: <b>an object in storage always has a database row.</b> The row
 * is created before the object and removed after it. So a crash can leave a stale UPLOADING or
 * DELETING row (found and fixed by {@link StaleFileCleaner}), and the reconciliation job
 * ({@link StorageReconciler}) catches the rare object that lost its row anyway.
 *
 * <p><b>Duplicates</b> are advisory and always limited to the caller's own files. Nothing is shared
 * between users: another user's identical file is never compared, counted or revealed.
 */
@Service
public class FileService {

    private static final Logger log = LoggerFactory.getLogger(FileService.class);

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_SEARCH_TEXT = 100;
    private static final String DEFAULT_SORT = "uploadedAt,desc";

    /** Public sort names (as in the JSON response) mapped to entity properties. Anything else is refused. */
    private static final Map<String, String> SORTABLE_FIELDS = Map.of(
            "uploadedAt", "createdAt",
            "originalFilename", "originalFilename",
            "sizeBytes", "fileSize",
            "contentType", "contentType");

    /** Upper limit of duplicate groups returned in one call. */
    private static final int MAX_DUPLICATE_GROUPS = 100;

    private final FileMetadataRepository files;
    private final UploadReservationService reservations;
    private final StorageService storage;
    private final UploadProperties properties;

    public FileService(FileMetadataRepository files, UploadReservationService reservations,
                       StorageService storage, UploadProperties properties) {
        this.files = files;
        this.reservations = reservations;
        this.storage = storage;
        this.properties = properties;
    }

    // ------------------------------------------------------------------ upload

    /** Multipart form upload (limit {@code max-file-size}). */
    public UploadResponse upload(UUID ownerId, MultipartFile upload) {
        if (upload == null || upload.isEmpty()) {
            throw new InvalidRequestException("The file is empty");
        }
        long size = upload.getSize();
        if (size > properties.maxFileSize().toBytes()) {
            throw new FileTooLargeException("The file is larger than the maximum of "
                    + properties.maxFileSize().toMegabytes() + " MB");
        }
        String filename = FilenameSanitizer.sanitize(upload.getOriginalFilename());
        String extension = FileTypePolicy.extensionOf(filename);
        String contentType = FileTypePolicy.contentTypeFor(filename);   // throws 415 if not allowed
        verifyContentMatchesExtension(upload, extension);

        try {
            return ingest(ownerId, filename, contentType, size, upload.getInputStream());
        } catch (IOException e) {
            throw new UncheckedIOException("The uploaded file could not be read", e);
        }
    }

    /**
     * Streaming upload for large files (limit {@code max-stream-size}). The body is passed straight
     * from the request to storage: no temporary file and no buffering of the whole file. The MinIO
     * client splits it into parts and uploads them as an S3 multipart upload.
     *
     * @param size the exact body length, taken from the Content-Length header
     */
    public UploadResponse uploadStream(UUID ownerId, String rawFilename, long size, InputStream body) {
        if (size <= 0) {
            throw new InvalidRequestException("The file is empty");
        }
        if (size > properties.maxStreamSize().toBytes()) {
            throw new FileTooLargeException("The file is larger than the maximum of "
                    + properties.maxStreamSize().toMegabytes() + " MB");
        }
        String filename = FilenameSanitizer.sanitize(rawFilename);
        String extension = FileTypePolicy.extensionOf(filename);
        String contentType = FileTypePolicy.contentTypeFor(filename);

        try {
            // A request body can be read only once, so the first bytes are read for the content check
            // and then put back in front of the rest.
            byte[] header = body.readNBytes(FileTypePolicy.HEADER_BYTES);
            FileTypePolicy.verifyContent(extension, header, header.length);
            InputStream whole = new SequenceInputStream(new ByteArrayInputStream(header), body);
            return ingest(ownerId, filename, contentType, size, whole);
        } catch (IOException e) {
            throw new InvalidRequestException("The upload could not be read");
        }
    }

    /** The upload protocol shared by both endpoints. Takes ownership of (and closes) {@code content}. */
    private UploadResponse ingest(UUID ownerId, String filename, String contentType, long size, InputStream content) {
        // The object key is generated here and contains nothing the client sent.
        String objectKey = ownerId + "/" + UUID.randomUUID();

        // Step 1: quota check and row (UPLOADING) in one atomic transaction. No byte is stored yet.
        FileMetadata pending;
        try {
            pending = reservations.reserve(ownerId, filename, objectKey, contentType, size);
        } catch (RuntimeException e) {
            closeQuietly(content);
            throw e;
        }

        FileMetadata saved;
        try (DigestingInputStream hashing = new DigestingInputStream(content)) {
            // Step 2: stream to storage while the SHA-256 is computed
            storage.store(objectKey, hashing, size, contentType);
            if (hashing.bytesRead() != size) {
                throw new StorageException("The upload was incomplete", null);
            }
            // Step 3: now the file becomes visible
            pending.markActive(size, hashing.sha256Hex());
            saved = files.save(pending);
        } catch (IOException e) {
            abandon(pending);
            throw new StorageException("The upload could not be read", e);
        } catch (RuntimeException e) {
            abandon(pending);
            throw e;
        }

        log.info("File uploaded (id={}, bytes={})", saved.getId(), size);
        // Outside the try block on purpose: a failure of this advisory lookup must never undo an upload.
        return UploadResponse.of(FileResponse.from(saved), findDuplicateOf(ownerId, saved));
    }

    /**
     * Removes everything a failed upload left behind. If that fails too (storage is down), the row is
     * marked DELETING: it is invisible, it no longer counts against the quota, and the cleanup job
     * keeps retrying the removal. Only if even that fails (the database is down as well) does the row
     * stay UPLOADING, to be removed by the cleanup job after the stale-upload timeout.
     */
    private void abandon(FileMetadata pending) {
        try {
            storage.delete(pending.getObjectKey());   // object first, then the row (see class comment)
            files.delete(pending);
        } catch (RuntimeException cleanupFailure) {
            log.warn("Could not clean up failed upload {}; handing it to the cleanup job", pending.getId(), cleanupFailure);
            try {
                pending.markDeleting();
                files.save(pending);
            } catch (RuntimeException markFailure) {
                log.warn("Could not mark failed upload {} for cleanup either; the stale-upload timeout will remove it",
                        pending.getId(), markFailure);
            }
        }
    }

    /** The oldest other active file of the SAME owner with identical content. Never fails the caller. */
    private UUID findDuplicateOf(UUID ownerId, FileMetadata saved) {
        try {
            return files.findFirstByOwnerIdAndSha256HashAndStatusAndIdNotOrderByCreatedAtAsc(
                            ownerId, saved.getSha256Hash(), FileStatus.ACTIVE, saved.getId())
                    .map(FileMetadata::getId)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Duplicate lookup failed for file {}; reporting no duplicate", saved.getId(), e);
            return null;
        }
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // nothing useful can be done
        }
    }

    private static void verifyContentMatchesExtension(MultipartFile upload, String extension) {
        try (InputStream in = upload.getInputStream()) {
            byte[] header = in.readNBytes(FileTypePolicy.HEADER_BYTES);
            FileTypePolicy.verifyContent(extension, header, header.length);
        } catch (IOException e) {
            throw new UncheckedIOException("The uploaded file could not be read", e);
        }
    }

    // ------------------------------------------------------------------ read

    public FileResponse getMetadata(UUID ownerId, UUID fileId) {
        return FileResponse.from(findActiveOwned(ownerId, fileId));
    }

    /** Ownership is checked BEFORE the storage is touched. The caller must close the returned stream. */
    public FileDownload download(UUID ownerId, UUID fileId) {
        FileMetadata file = findActiveOwned(ownerId, fileId);
        InputStream content;
        try {
            content = storage.open(file.getObjectKey());
        } catch (StorageObjectMissingException e) {
            // Either the file was deleted a moment ago (harmless race) or the object was lost
            // (an integrity problem). The log line lets an operator tell the second case apart.
            log.error("Storage has no object for active file {}", file.getId(), e);
            throw new ResourceNotFoundException("File not found");
        }
        return new FileDownload(file.getOriginalFilename(), file.getContentType(), file.getFileSize(), content);
    }

    public PageResponse<FileResponse> list(UUID ownerId, FileSearchRequest request) {
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? DEFAULT_PAGE_SIZE : request.size();
        if (page < 0) {
            throw new InvalidRequestException("page must be 0 or greater");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (request.minSize() != null && request.minSize() < 0) {
            throw new InvalidRequestException("minSize must be 0 or greater");
        }
        if (request.minSize() != null && request.maxSize() != null && request.minSize() > request.maxSize()) {
            throw new InvalidRequestException("minSize must not be greater than maxSize");
        }
        if (request.from() != null && request.to() != null && request.from().isAfter(request.to())) {
            throw new InvalidRequestException("from must not be after to");
        }

        // The owner and status conditions are always present. The rest are added only if supplied.
        Specification<FileMetadata> spec = FileSpecifications.ownedBy(ownerId)
                .and(FileSpecifications.hasStatus(FileStatus.ACTIVE));

        String text = trimToNull(request.q());
        if (text != null) {
            if (text.length() > MAX_SEARCH_TEXT) {
                throw new InvalidRequestException("q must be at most " + MAX_SEARCH_TEXT + " characters");
            }
            spec = spec.and(FileSpecifications.nameContains(text));
        }
        String type = trimToNull(request.contentType());
        if (type != null) {
            spec = spec.and(FileSpecifications.hasContentType(type));
        }
        if (request.minSize() != null) {
            spec = spec.and(FileSpecifications.sizeAtLeast(request.minSize()));
        }
        if (request.maxSize() != null) {
            spec = spec.and(FileSpecifications.sizeAtMost(request.maxSize()));
        }
        if (request.from() != null) {
            spec = spec.and(FileSpecifications.uploadedFrom(request.from()));
        }
        if (request.to() != null) {
            spec = spec.and(FileSpecifications.uploadedTo(request.to()));
        }

        Page<FileMetadata> result = files.findAll(spec, PageRequest.of(page, size, parseSort(request.sort())));
        return PageResponse.from(result, FileResponse::from);
    }

    /**
     * "field,direction" with a whitelist of fields. Sorting by a name taken straight from the client
     * would let it probe or break the query, so unknown fields are rejected. The id is always the last
     * sort key: without a unique final key, rows with equal values could swap places between pages.
     */
    private static Sort parseSort(String sort) {
        String value = trimToNull(sort) == null ? DEFAULT_SORT : sort.trim();
        String[] parts = value.split(",");
        if (parts.length > 2) {
            throw new InvalidRequestException("sort must look like 'field,asc' or 'field,desc'");
        }
        String publicName = parts[0].trim();
        String property = SORTABLE_FIELDS.get(publicName);
        if (property == null) {
            throw new InvalidRequestException("Cannot sort by '" + publicName + "'. Allowed: uploadedAt, originalFilename, sizeBytes, contentType");
        }
        Sort.Direction direction = Sort.Direction.ASC;
        if (parts.length == 2) {
            String directionText = parts[1].trim().toLowerCase(Locale.ROOT);
            if (directionText.equals("desc")) {
                direction = Sort.Direction.DESC;
            } else if (!directionText.equals("asc")) {
                throw new InvalidRequestException("The sort direction must be 'asc' or 'desc'");
            }
        }
        Sort.Order order = new Sort.Order(direction, property);
        if (property.equals("originalFilename")) {
            order = order.ignoreCase();
        }
        return Sort.by(order, Sort.Order.asc("id"));
    }

    // ------------------------------------------------------------------ duplicates

    /**
     * Groups of the caller's OWN files with identical content, most repeated first (at most 100
     * groups). Both queries are restricted to the owner id, so another user's files can never appear.
     */
    public List<DuplicateGroup> listDuplicates(UUID ownerId) {
        List<String> hashes = files.findDuplicateHashes(ownerId, FileStatus.ACTIVE, PageRequest.of(0, MAX_DUPLICATE_GROUPS));
        if (hashes.isEmpty()) {
            return List.of();
        }
        Map<String, List<FileResponse>> byHash = new LinkedHashMap<>();
        hashes.forEach(hash -> byHash.put(hash, new ArrayList<>()));
        for (FileMetadata file : files.findByOwnerIdAndStatusAndSha256HashInOrderByCreatedAtAsc(ownerId, FileStatus.ACTIVE, hashes)) {
            byHash.get(file.getSha256Hash()).add(FileResponse.from(file));
        }
        List<DuplicateGroup> groups = new ArrayList<>();
        byHash.forEach((hash, members) -> {
            if (members.size() > 1) {
                long size = members.get(0).sizeBytes();
                groups.add(new DuplicateGroup(hash, size, members.size(), size * (members.size() - 1), members));
            }
        });
        return groups;
    }

    // ------------------------------------------------------------------ delete

    public void delete(UUID ownerId, UUID fileId) {
        FileMetadata file = findActiveOwned(ownerId, fileId);

        // Step 1: from this commit on the file is invisible, whatever happens next.
        file.markDeleting();
        FileMetadata deleting = files.save(file);

        // Steps 2 and 3. A failure here does not undo the delete from the user's point of view:
        // the row stays DELETING and the cleanup job repeats the steps until they succeed.
        try {
            storage.delete(deleting.getObjectKey());
            files.delete(deleting);
            log.info("File deleted (id={})", deleting.getId());
        } catch (RuntimeException e) {
            log.warn("File {} is marked deleted but removal is incomplete; the cleanup job will retry",
                    deleting.getId(), e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private FileMetadata findActiveOwned(UUID ownerId, UUID fileId) {
        return files.findByIdAndOwnerIdAndStatus(fileId, ownerId, FileStatus.ACTIVE)
                .orElseThrow(() -> new ResourceNotFoundException("File not found"));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
