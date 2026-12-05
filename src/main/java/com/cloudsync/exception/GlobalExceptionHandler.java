package com.cloudsync.exception;

import com.cloudsync.dto.ErrorResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * Turns exceptions thrown by controllers and services into the standard {@link ErrorResponse}, so
 * every failure has the same JSON shape and never leaks internals.
 *
 * <p>Spring picks the most specific handler for an exception. The last handler, for plain
 * {@link Exception}, is the safety net: anything unexpected becomes a generic 500 and the details
 * go only to the server log.
 *
 * <p>Errors that happen inside the security filters (missing, invalid or expired token, forbidden
 * access) never reach this class. They are handled by JsonAuthenticationEntryPoint and
 * JsonAccessDeniedHandler in the security package, which produce the same format.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 413 written as a number: the enum constant for it was renamed between Spring versions. */
    private static final HttpStatusCode PAYLOAD_TOO_LARGE = HttpStatusCode.valueOf(413);
    /** 422 as a number for the same reason. */
    private static final HttpStatusCode UNPROCESSABLE = HttpStatusCode.valueOf(422);

    private final Clock clock;

    public GlobalExceptionHandler(Clock clock) {
        this.clock = clock;
    }

    // ---------------------------------------------------------------- bad input (400)

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        // Only field names and our own messages. The rejected value is never included,
        // because it could be a password.
        List<String> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .sorted()
                .toList();
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request validation failed", details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
        // The parser's own message is not forwarded: it can echo parts of the request body.
        return build(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Malformed or missing JSON request body", List.of());
    }

    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ErrorResponse> handleInvalidRequest(InvalidRequestException ex) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", ex.getMessage(), List.of());
    }

    /** For example a file id in the URL that is not a UUID, or a date that cannot be parsed. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "Invalid value for parameter '" + ex.getName() + "'", List.of());
    }

    /** A multipart endpoint was called without the required part, for example no "file" field. */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(MissingServletRequestPartException ex) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                "Required part '" + ex.getRequestPartName() + "' is missing", List.of());
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ErrorResponse> handleMultipart(MultipartException ex) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The request must be multipart/form-data", List.of());
    }

    // ---------------------------------------------------------------- authentication (401)

    @ExceptionHandler(AuthenticationFailedException.class)
    public ResponseEntity<ErrorResponse> handleAuthenticationFailed(AuthenticationFailedException ex) {
        return build(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", ex.getMessage(), List.of());
    }

    // ---------------------------------------------------------------- files

    /** 404 for a file that does not exist AND for a file owned by someone else (same answer on purpose). */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(ResourceNotFoundException ex) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage(), List.of());
    }

    @ExceptionHandler(UnsupportedFileTypeException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedType(UnsupportedFileTypeException ex) {
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE", ex.getMessage(), List.of());
    }

    @ExceptionHandler(FileTooLargeException.class)
    public ResponseEntity<ErrorResponse> handleFileTooLarge(FileTooLargeException ex) {
        return build(PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE", ex.getMessage(), List.of());
    }

    /** The user's quota is full. Message lists the file size and the bytes still available (the user's own numbers). */
    @ExceptionHandler(QuotaExceededException.class)
    public ResponseEntity<ErrorResponse> handleQuota(QuotaExceededException ex) {
        return build(UNPROCESSABLE, "QUOTA_EXCEEDED", ex.getMessage(), List.of());
    }

    /** Raised by Spring itself, before our code runs, when the multipart size limit in application.yml is exceeded. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleUploadLimit(MaxUploadSizeExceededException ex) {
        return build(PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                "The upload is larger than the maximum allowed size", List.of());
    }

    /** Storage is down or failing. The StorageException message is generic by design (the cause is only in the log). */
    @ExceptionHandler(StorageException.class)
    public ResponseEntity<ErrorResponse> handleStorage(StorageException ex) {
        return build(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", ex.getMessage(), List.of());
    }

    /**
     * The database cannot be reached or timed out (it is down, restarting, or the connection pool is exhausted).
     * This is an outage, not a bug, so the answer is 503 "try again later" rather than 500. The cause is
     * only in the log. Found by the Phase 7 failure tests: before this handler such failures answered 500.
     */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class,
            TransientDataAccessException.class})
    public ResponseEntity<ErrorResponse> handleDatabaseUnavailable(Exception ex) {
        log.error("Database unavailable", ex);
        return build(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_UNAVAILABLE",
                "The service is temporarily unavailable. Try again shortly.", List.of());
    }

    // ---------------------------------------------------------------- accounts

    @ExceptionHandler(EmailAlreadyRegisteredException.class)
    public ResponseEntity<ErrorResponse> handleEmailTaken(EmailAlreadyRegisteredException ex) {
        return build(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", ex.getMessage(), List.of());
    }

    // ---------------------------------------------------------------- safety net

    /**
     * Everything not handled above.
     *
     * <ul>
     *   <li>Spring's own web exceptions (wrong HTTP method, unsupported media type, unknown URL,
     *       missing parameter) carry their own status code. They are converted to our format.</li>
     *   <li>Security exceptions are re-thrown so Spring Security's own handlers answer 401/403.</li>
     *   <li>Anything else is a bug or an outage: log it with the stack trace, tell the client nothing.</li>
     * </ul>
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) throws Exception {
        if (ex instanceof AccessDeniedException || ex instanceof AuthenticationException) {
            throw ex;
        }
        // A database that hangs or refuses connections can surface as many wrapper types (Hibernate,
        // JPA, Spring). Look at the whole cause chain instead of guessing the outermost type.
        if (isDatabaseConnectivityProblem(ex)) {
            return handleDatabaseUnavailable(ex);
        }
        if (ex instanceof org.springframework.web.ErrorResponse springError) {
            HttpStatusCode status = springError.getStatusCode();
            if (status.is5xxServerError()) {
                log.error("Request failed", ex);
            }
            return ResponseEntity.status(status)
                    .headers(springError.getHeaders())   // for example "Allow" on a 405
                    .body(ErrorResponse.of(codeFor(status), messageFor(status), List.of(), Instant.now(clock)));
        }
        log.error("Unexpected error", ex);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred", List.of());
    }

    private static String codeFor(HttpStatusCode status) {
        return switch (status.value()) {
            case 400 -> "INVALID_REQUEST";
            case 404 -> "NOT_FOUND";
            case 405 -> "METHOD_NOT_ALLOWED";
            case 406 -> "NOT_ACCEPTABLE";
            case 415 -> "UNSUPPORTED_MEDIA_TYPE";
            default -> status.is5xxServerError() ? "INTERNAL_ERROR" : "REQUEST_REJECTED";
        };
    }

    private static String messageFor(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.getReasonPhrase() : "Request could not be processed";
    }

    private ResponseEntity<ErrorResponse> build(HttpStatusCode status, String code, String message, List<String> details) {
        return ResponseEntity.status(status)
                .body(ErrorResponse.of(code, message, details, Instant.now(clock)));
    }

    /** True if this exception, or anything it wraps, says "cannot talk to the database". */
    static boolean isDatabaseConnectivityProblem(Throwable ex) {
        int depth = 0;
        for (Throwable t = ex; t != null && depth < 15; t = t.getCause(), depth++) {
            if (t instanceof DataAccessResourceFailureException || t instanceof CannotCreateTransactionException
                    || t instanceof TransientDataAccessException
                    || t instanceof java.sql.SQLTransientConnectionException
                    || t instanceof java.sql.SQLNonTransientConnectionException
                    || t instanceof java.sql.SQLTimeoutException) {
                return true;
            }
            if (t instanceof java.sql.SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("08")) {
                return true;
            }
            // When a connection dies mid-transaction, the ROLLBACK fails too, and that second failure
            // replaces the original one ("Unable to rollback", "Connection is closed"). Both only
            // happen when the connection is gone, so they mean the same thing: the database is unreachable.
            String message = t.getMessage();
            if (t instanceof java.sql.SQLException && message != null && message.toLowerCase(java.util.Locale.ROOT).contains("connection is closed")) {
                return true;
            }
            String name = t.getClass().getName();
            if (name.equals("org.hibernate.TransactionException") && message != null
                    && (message.startsWith("Unable to rollback") || message.startsWith("Unable to commit"))) {
                return true;
            }
            if (name.equals("org.hibernate.exception.JDBCConnectionException")
                    || name.equals("org.hibernate.exception.GenericJDBCException") && t.getMessage() != null
                    && t.getMessage().contains("Unable to acquire JDBC Connection")) {
                return true;
            }
        }
        return false;
    }
}
