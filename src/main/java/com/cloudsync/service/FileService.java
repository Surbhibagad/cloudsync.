package com.cloudsync.service;

import com.cloudsync.config.UploadProperties;
import com.cloudsync.dto.FileResponse;
import com.cloudsync.dto.FileSearchRequest;
import com.cloudsync.dto.PageResponse;
import com.cloudsync.entity.FileMetadata;
import com.cloudsync.entity.FileStatus;
import com.cloudsync.entity.User;
import com.cloudsync.exception.AuthenticationFailedException;
import com.cloudsync.exception.FileTooLargeException;
import com.cloudsync.exception.InvalidRequestException;
import com.cloudsync.exception.ResourceNotFoundException;
import com.cloudsync.exception.StorageException;
import com.cloudsync.repository.FileMetadataRepository;
import com.cloudsync.repository.FileSpecifications;
import com.cloudsync.repository.UserRepository;
import com.cloudsync.storage.DigestingInputStream;
import com.cloudsync.storage.StorageService;
import com.cloudsync.util.FileTypePolicy;
import com.cloudsync.util.FilenameSanitizer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Locale;
import java.util.Map;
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
 *  UPLOAD                                      DELETE
 *  1. save row   status=UPLOADING  (commit)    1. save row   status=DELETING  (commit)  file is now invisible
 *  2. stream bytes to storage                  2. remove object from storage
 *  3. save row   status=ACTIVE     (commit)    3. remove row
 *  on any failure: remove object, remove row   on failure: leave the row, the cleaner finishes it
 * </pre>
 *
 * Rule that makes recovery possible: <b>an object in storage always has a database row.</b> The row
 * is created before the object and removed after it. So a crash can leave a stale UPLOADING or
 * DELETING row (found and fixed by {@link StaleFileCleaner}) but never an object nobody knows about.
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

    private final FileMetadataRepository files;
    private final UserRepository users;
    private final StorageService storage;
    private final UploadProperties properties;

    public FileService(FileMetadataRepository files, UserRepository users,
                       StorageService storage, UploadProperties properties) {
        this.files = files;
        this.users = users;
        this.storage = storage;
        this.properties = properties;
    }

    // ------------------------------------------------------------------ upload

    public FileResponse upload(UUID ownerId, MultipartFile upload) {
        // ---- validate everything that can be validated before touching the database or storage
        if (upload == null || upload.isEmpty()) {
            throw new InvalidRequestException("The file is empty");
        }
        long size = upload.getSize();
        long maxBytes = properties.maxFileSize().toBytes();
        if (size > maxBytes) {
            throw new FileTooLargeException("The file is larger than the maximum of " + properties.maxFileSize().toMegabytes() + " MB");
        }
        String filename = FilenameSanitizer.sanitize(upload.getOriginalFilename());
        String extension = FileTypePolicy.extensionOf(filename);
        String contentType = FileTypePolicy.contentTypeFor(filename);   // throws 415 if not allowed
        verifyContentMatchesExtension(upload, extension);

        User owner = users.findById(ownerId)
                .orElseThrow(() -> new AuthenticationFailedException("Authentication required"));

        // ---- the object key is generated here and contains nothing the client sent
        String objectKey = ownerId + "/" + UUID.randomUUID();

        // ---- step 1: the row exists (UPLOADING) before any byte is stored
        FileMetadata pending = files.save(new FileMetadata(owner, filename, objectKey, contentType));

        try (InputStream raw = upload.getInputStream();
             DigestingInputStream hashing = new DigestingInputStream(raw)) {
            // ---- step 2: stream to storage while the SHA-256 is computed
            storage.store(objectKey, hashing, size, contentType);
            if (hashing.bytesRead() != size) {
                throw new StorageException("The upload was incomplete", null);
            }
            // ---- step 3: now the file becomes visible
            pending.markActive(size, hashing.sha256Hex());
            FileMetadata saved = files.save(pending);
            log.info("File uploaded (id={}, bytes={})", saved.getId(), size);
            return FileResponse.from(saved);
        } catch (IOException e) {
            abandon(pending);
            throw new StorageException("The upload could not be read", e);
        } catch (RuntimeException e) {
            abandon(pending);
            throw e;
        }
    }

    /** Removes everything a failed upload left behind. If even that fails, the cleaner will do it later. */
    private void abandon(FileMetadata pending) {
        try {
            storage.delete(pending.getObjectKey());   // object first, then the row (see class comment)
            files.delete(pending);
        } catch (RuntimeException cleanupFailure) {
            log.warn("Could not clean up failed upload {}; the cleanup job will retry", pending.getId(), cleanupFailure);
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
        InputStream content = storage.open(file.getObjectKey());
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
