package com.cloudsync.exception;

/**
 * The requested resource does not exist OR belongs to someone else. The two cases are deliberately
 * indistinguishable, so a client cannot discover other users' file ids. Becomes HTTP 404.
 */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
