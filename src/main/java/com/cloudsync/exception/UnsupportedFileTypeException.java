package com.cloudsync.exception;

/** The file's type is not on the allowlist, or its content does not match its extension. Becomes HTTP 415. */
public class UnsupportedFileTypeException extends RuntimeException {

    public UnsupportedFileTypeException(String message) {
        super(message);
    }
}
