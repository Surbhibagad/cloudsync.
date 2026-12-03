package com.cloudsync.exception;

/**
 * Object storage (MinIO) failed or is unreachable. Becomes HTTP 503.
 *
 * <p>The cause is kept for the server log. The message is generic on purpose, because it is sent to
 * the client and must not reveal hostnames, bucket names or credentials.
 */
public class StorageException extends RuntimeException {

    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
