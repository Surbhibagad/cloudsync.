package com.cloudsync.exception;

/**
 * The caller could not be authenticated (wrong login credentials, or a token whose user no longer
 * exists). Becomes HTTP 401. The message is shown to the client, so it must stay generic.
 */
public class AuthenticationFailedException extends RuntimeException {

    public AuthenticationFailedException(String message) {
        super(message);
    }
}
