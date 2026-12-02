package com.cloudsync.dto;

import java.time.Instant;
import java.util.List;

/**
 * The one error format of the whole API:
 * <pre>{"success":false,"error":{"code":"...","message":"...","details":[]},"timestamp":"..."}</pre>
 *
 * <p>{@code code} is stable and meant for programs, {@code message} is for humans. Neither ever
 * contains secrets, stack traces, SQL or submitted passwords.
 */
public record ErrorResponse(boolean success, ErrorBody error, Instant timestamp) {

    public record ErrorBody(String code, String message, List<String> details) {
    }

    public static ErrorResponse of(String code, String message, List<String> details, Instant timestamp) {
        return new ErrorResponse(false, new ErrorBody(code, message, details), timestamp);
    }
}
