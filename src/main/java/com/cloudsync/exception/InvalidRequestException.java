package com.cloudsync.exception;

/** A request is well-formed but breaks a business rule that bean validation cannot express. Becomes HTTP 400. */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
