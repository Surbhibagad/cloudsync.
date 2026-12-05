package com.cloudsync.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Unit test of the error mapping: which failure becomes which HTTP status and error code, and that
 * nothing internal (SQL, host names, exception messages) reaches the client. A tiny controller that
 * throws on demand is wired to the real {@link GlobalExceptionHandler}; no Spring context is started.
 */
class GlobalExceptionHandlerTest {

    @RestController
    static class ThrowingController {
        @GetMapping("/boom/{kind}")
        String boom(@PathVariable String kind) {
            switch (kind) {
                case "db-down" -> throw new DataAccessResourceFailureException("jdbc:postgresql://db-host-7:5432/secretdb refused");
                case "no-tx" -> throw new CannotCreateTransactionException("HikariPool-1 - Connection is not available");
                case "db-timeout" -> throw new QueryTimeoutException("statement timeout on table users");
                case "wrapped-sql" -> throw new org.springframework.orm.jpa.JpaSystemException(
                        new jakarta.persistence.PersistenceException("Unable to acquire JDBC Connection",
                                new java.sql.SQLTransientConnectionException("HikariPool-1 - Connection is not available, request timed out")));
                case "failed-rollback" -> throw new org.springframework.orm.jpa.JpaSystemException(
                        new org.hibernate.TransactionException("Unable to rollback against JDBC Connection",
                                new java.sql.SQLException("Connection is closed")));
                case "constraint" -> throw new DataIntegrityViolationException("insert into users (password_hash) values ('x') violates uq_users_email");
                case "storage" -> throw new StorageException("Storage operation failed", new RuntimeException("minio-host-3:9000 refused"));
                case "missing-object" -> throw new StorageObjectMissingException("Stored object is missing", new RuntimeException("NoSuchKey"));
                case "quota" -> throw new QuotaExceededException("Storage quota exceeded: the file is 10 bytes but only 0 bytes are available");
                case "bug" -> throw new IllegalStateException("internal detail that must not leak: /home/app/secret.properties");
                default -> throw new IllegalArgumentException(kind);
            }
        }
    }

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC);
        mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingController())
                .setControllerAdvice(new GlobalExceptionHandler(clock))
                .build();
    }

    @ParameterizedTest(name = "{0} -> {1} {2}")
    @CsvSource({
            "db-down,503,DATABASE_UNAVAILABLE",
            "no-tx,503,DATABASE_UNAVAILABLE",
            "db-timeout,503,DATABASE_UNAVAILABLE",
            "wrapped-sql,503,DATABASE_UNAVAILABLE",
            "failed-rollback,503,DATABASE_UNAVAILABLE",
            "storage,503,STORAGE_UNAVAILABLE",
            "quota,422,QUOTA_EXCEEDED",
            "constraint,500,INTERNAL_ERROR",
            "bug,500,INTERNAL_ERROR",
    })
    void failuresMapToTheDocumentedStatusAndCode(String kind, int status, String code) throws Exception {
        MvcResult result = mockMvc.perform(get("/boom/" + kind)).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(status);
        assertThat(result.getResponse().getContentAsString())
                .contains("\"code\":\"" + code + "\"")
                .contains("\"success\":false");
    }

    @ParameterizedTest(name = "{0} leaks nothing")
    @CsvSource({"db-down", "no-tx", "db-timeout", "failed-rollback", "constraint", "storage", "bug"})
    void internalDetailsNeverReachTheClient(String kind) throws Exception {
        String body = mockMvc.perform(get("/boom/" + kind)).andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("db-host-7").doesNotContain("secretdb").doesNotContain("Hikari")
                .doesNotContain("password_hash").doesNotContain("uq_users_email").doesNotContain("minio-host-3")
                .doesNotContain("secret.properties").doesNotContain("statement timeout")
                .doesNotContain("Exception").doesNotContain("at com.cloudsync");
    }

    @org.junit.jupiter.api.Test
    void aMissingStoredObjectIsAnOutageNotAClientError() throws Exception {
        // The service layer turns this into a 404 for downloads; if it ever escapes, it must still be a controlled 503.
        MvcResult result = mockMvc.perform(get("/boom/missing-object")).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(result.getResponse().getContentAsString()).contains("STORAGE_UNAVAILABLE");
    }
}
