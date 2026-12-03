package com.cloudsync.exception;

/** The upload would take the user over their storage quota. Becomes HTTP 422. */
public class QuotaExceededException extends RuntimeException {

    public QuotaExceededException(String message) {
        super(message);
    }
}
