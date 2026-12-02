package com.cloudsync.exception;

/** Registration with an email that already has an account. Becomes HTTP 409. */
public class EmailAlreadyRegisteredException extends RuntimeException {

    public EmailAlreadyRegisteredException() {
        super("An account with this email already exists");
    }
}
