package com.cloudsync.integration;

import com.cloudsync.service.StaleFileCleaner;
import com.cloudsync.service.UploadReservationService;
import com.cloudsync.storage.StorageService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.Result;
import io.minio.messages.Item;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Base class of all integration tests: the REAL application on a random port, a REAL PostgreSQL 17 and
 * a REAL MinIO, both in throw-away containers (see {@link Containers}).
 *
 * <p>Every test registers its own users with random emails, so tests never depend on each other or on
 * the order they run in, and nothing is shared with the development database.
 *
 * <p>The two spies are declared HERE, not in subclasses, on purpose: Spring caches an application
 * context per distinct set of overrides, and every extra set would start the whole application again.
 * A spy without a stub calls the real method, so tests that do not stub anything run against the real
 * services.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIf("com.cloudsync.integration.Containers#dockerAvailable")
abstract class IntegrationTestBase {

    static final String PASSWORD = "correct-horse-battery-1";
    /** Must equal the secret and issuer set in {@link #properties}. */
    static final String JWT_SECRET_BASE64 = Base64.getEncoder()
            .encodeToString("integration-test-secret-0123456789ab".getBytes(StandardCharsets.UTF_8));
    static final String ISSUER = "cloudsync-it";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        Containers.start();
        registry.add("spring.datasource.url", Containers::jdbcUrl);
        registry.add("spring.datasource.username", () -> Containers.DB_USER);
        registry.add("spring.datasource.password", () -> Containers.DB_PASSWORD);
        registry.add("spring.datasource.hikari.connection-timeout", () -> "2000");
        registry.add("cloudsync.storage.endpoint", Containers::minioEndpoint);
        registry.add("cloudsync.storage.access-key", () -> Containers.MINIO_USER);
        registry.add("cloudsync.storage.secret-key", () -> Containers.MINIO_PASSWORD);
        registry.add("cloudsync.storage.bucket", () -> Containers.BUCKET);
        registry.add("cloudsync.security.jwt.secret", () -> JWT_SECRET_BASE64);
        registry.add("cloudsync.security.jwt.issuer", () -> ISSUER);
        registry.add("cloudsync.security.jwt.expiration-minutes", () -> "60");
        // Background jobs are triggered by the tests themselves, so they never race with an assertion.
        registry.add("cloudsync.reconcile.enabled", () -> "false");
        registry.add("cloudsync.reconcile.orphan-grace", () -> "PT0S");
        registry.add("cloudsync.upload.cleanup-interval", () -> "PT24H");
    }

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    MinioClient minio;
    @Autowired
    StaleFileCleaner cleaner;

    @MockitoSpyBean
    StorageService storage;
    @MockitoSpyBean
    UploadReservationService reservations;

    ApiClient api;

    @BeforeEach
    void createClient() {
        api = new ApiClient(port);
    }

    @AfterEach
    void removeStubs() {
        org.mockito.Mockito.reset(storage, reservations);
    }

    // ---------------------------------------------------------------- users

    /** A registered, logged-in user. */
    record TestUser(String id, String email, String token) {
    }

    static String uniqueEmail() {
        return "it-" + UUID.randomUUID().toString().substring(0, 12) + "@example.com";
    }

    TestUser newUser() {
        String email = uniqueEmail();
        ApiClient.Reply registered = api.postJson("/api/v1/auth/register",
                "{\"name\":\"Test User\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}", null);
        if (registered.status() != 201) {
            throw new AssertionError("registration failed: " + registered.status() + " " + registered.text());
        }
        return new TestUser(registered.json("$.id"), email, login(email, PASSWORD));
    }

    String login(String email, String password) {
        ApiClient.Reply reply = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}", null);
        if (reply.status() != 200) {
            throw new AssertionError("login failed: " + reply.status() + " " + reply.text());
        }
        return reply.json("$.accessToken");
    }

    /** Roles cannot be chosen through the API on purpose, so tests promote a user directly in the database. */
    TestUser newAdmin() {
        TestUser user = newUser();
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?::uuid", user.id());
        return new TestUser(user.id(), user.email(), login(user.email(), PASSWORD));
    }

    void setQuota(TestUser user, long bytes) {
        jdbc.update("UPDATE users SET storage_quota_bytes = ? WHERE id = ?::uuid", bytes, user.id());
    }

    // ---------------------------------------------------------------- files and state

    static byte[] text(String content) {
        return content.getBytes(StandardCharsets.UTF_8);
    }

    /** A text file of exactly {@code size} bytes whose content is unique. */
    static byte[] textOfSize(int size, String seed) {
        StringBuilder sb = new StringBuilder(size);
        String unit = seed + "-" + UUID.randomUUID() + "\n";
        while (sb.length() < size) {
            sb.append(unit);
        }
        sb.setLength(size);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    String uploadOk(TestUser user, String filename, byte[] content) {
        ApiClient.Reply reply = api.upload(user.token(), filename, content);
        if (reply.status() != 201) {
            throw new AssertionError("upload failed: " + reply.status() + " " + reply.text());
        }
        return reply.json("$.id");
    }

    long fileRows(TestUser owner) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM file_metadata WHERE owner_id = ?::uuid", Long.class, owner.id());
        return count == null ? 0 : count;
    }

    long fileRows(TestUser owner, String status) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM file_metadata WHERE owner_id = ?::uuid AND status = ?", Long.class, owner.id(), status);
        return count == null ? 0 : count;
    }

    String objectKeyOf(String fileId) {
        return jdbc.queryForObject("SELECT object_key FROM file_metadata WHERE id = ?::uuid", String.class, fileId);
    }

    /** All object keys in the test bucket that belong to this user (keys start with the owner id). */
    List<String> objectKeys(TestUser owner) {
        List<String> keys = new ArrayList<>();
        try {
            for (Result<Item> result : minio.listObjects(ListObjectsArgs.builder()
                    .bucket(Containers.BUCKET).prefix(owner.id() + "/").recursive(true).build())) {
                keys.add(result.get().objectName());
            }
        } catch (Exception e) {
            throw new IllegalStateException("could not list the test bucket", e);
        }
        return keys;
    }

    void putObjectDirectly(String key, byte[] content) {
        try {
            minio.putObject(io.minio.PutObjectArgs.builder().bucket(Containers.BUCKET).object(key)
                    .stream(new java.io.ByteArrayInputStream(content), (long) content.length, -1L).build());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    void removeObjectDirectly(String key) {
        try {
            minio.removeObject(io.minio.RemoveObjectArgs.builder().bucket(Containers.BUCKET).object(key).build());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- forged tokens

    /** A token signed with the application's real secret: the control that proves the forging code itself works. */
    String forgeToken(String subject, String issuer, Instant expiresAt, String base64Secret, List<String> roles) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(subject).issuer(issuer)
                    .issueTime(Date.from(Instant.now().minusSeconds(30)))
                    .expirationTime(Date.from(expiresAt))
                    .claim("roles", roles).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(Base64.getDecoder().decode(base64Secret)));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
