package com.cloudsync.storage;

import com.cloudsync.exception.StorageException;
import java.io.InputStream;

/**
 * The application's view of "where file bytes live". Business code depends on this interface, never
 * on MinIO. Benefits: tests use a fake instead of a real server, and moving to Amazon S3 or another
 * store would mean writing one new class, with no change to the services or controllers.
 *
 * <p>Object keys are always chosen by the server. Implementations must treat them as opaque names.
 * Every method throws {@link StorageException} when the storage system fails.
 */
public interface StorageService {

    /**
     * Streams {@code content} into storage under {@code objectKey}. The stream is read exactly once
     * and never fully loaded into memory. The caller closes the stream.
     *
     * @param size exact number of bytes in the stream
     */
    void store(String objectKey, InputStream content, long size, String contentType);

    /** Opens the stored bytes for reading. The CALLER MUST CLOSE the returned stream. */
    InputStream open(String objectKey);

    /** Removes the object. Idempotent: deleting an object that does not exist is not an error. */
    void delete(String objectKey);
}
