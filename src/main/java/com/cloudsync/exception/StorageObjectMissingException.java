package com.cloudsync.exception;

/**
 * The storage system answered "no such object". That is different from storage being down, so it
 * has its own type. It is a {@link StorageException}, so code that handles all storage failures
 * still catches it.
 */
public class StorageObjectMissingException extends StorageException {

    public StorageObjectMissingException(String message, Throwable cause) {
        super(message, cause);
    }
}
