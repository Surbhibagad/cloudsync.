package com.cloudsync.exception;

/** The file is larger than the configured maximum. Becomes HTTP 413. */
public class FileTooLargeException extends RuntimeException {

    public FileTooLargeException(String message) {
        super(message);
    }
}
