package com.cloudsync.storage;

import com.cloudsync.config.StorageProperties;
import com.cloudsync.exception.StorageException;
import com.cloudsync.exception.StorageObjectMissingException;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.Result;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.Item;
import java.io.InputStream;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * {@link StorageService} backed by MinIO (or any S3-compatible server) through the MinIO Java SDK.
 *
 * <p>All SDK failures (network, authentication, server errors) are converted to
 * {@link StorageException}. The original exception goes to the log as the cause. The message that
 * can reach the client is generic, so no internal detail leaks.
 */
@Service
public class MinioStorageService implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(MinioStorageService.class);

    /** Tells the SDK to choose the multipart part size itself (it needs the total size to do that). */
    private static final long AUTO_PART_SIZE = -1;

    private final MinioClient client;
    private final String bucket;

    public MinioStorageService(MinioClient client, StorageProperties properties) {
        this.client = client;
        this.bucket = properties.bucket();
    }

    @Override
    public void store(String objectKey, InputStream content, long size, String contentType) {
        try {
            client.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    // Known size: the SDK streams in parts (up to 5 MiB buffered at a time),
                    // so a 100 MB file never needs 100 MB of memory.
                    .stream(content, size, AUTO_PART_SIZE)
                    .contentType(contentType)
                    .build());
        } catch (Exception e) {
            log.error("Storing object failed (key={})", objectKey, e);
            throw new StorageException("File storage is temporarily unavailable", e);
        }
    }

    @Override
    public InputStream open(String objectKey) {
        try {
            return client.getObject(GetObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (ErrorResponseException e) {
            // "No such object" is a different situation from "storage is down", so it gets its own type.
            if (isMissingObject(e)) {
                throw new StorageObjectMissingException("The stored file content is missing", e);
            }
            log.error("Opening object failed (key={})", objectKey, e);
            throw new StorageException("File storage is temporarily unavailable", e);
        } catch (Exception e) {
            log.error("Opening object failed (key={})", objectKey, e);
            throw new StorageException("File storage is temporarily unavailable", e);
        }
    }

    @Override
    public void delete(String objectKey) {
        try {
            // The S3 API treats removing a missing object as success, which gives us idempotency.
            client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(objectKey).build());
        } catch (Exception e) {
            log.error("Removing object failed (key={})", objectKey, e);
            throw new StorageException("File storage is temporarily unavailable", e);
        }
    }

    @Override
    public void forEachObject(Consumer<StoredObject> consumer) {
        Iterable<Result<Item>> results = client.listObjects(
                ListObjectsArgs.builder().bucket(bucket).recursive(true).build());
        try {
            for (Result<Item> result : results) {
                Item item = result.get();
                if (item.isDir() || item.lastModified() == null) {
                    continue;
                }
                consumer.accept(new StoredObject(item.objectName(), item.lastModified().toInstant()));
            }
        } catch (RuntimeException e) {
            throw e;   // problems raised by the consumer must not be mistaken for storage failures
        } catch (Exception e) {
            log.error("Listing objects failed", e);
            throw new StorageException("File storage is temporarily unavailable", e);
        }
    }

    private static boolean isMissingObject(ErrorResponseException e) {
        String code = e.errorResponse().code();
        return "NoSuchKey".equals(code) || "NoSuchObject".equals(code);
    }
}
