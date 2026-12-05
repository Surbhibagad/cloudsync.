package com.cloudsync.integration;

import com.github.dockerjava.api.DockerClient;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * Throw-away PostgreSQL and MinIO containers shared by every integration test class.
 *
 * <p>They start once per test run (the "singleton container" pattern) and are removed by Testcontainers'
 * Ryuk helper when the JVM exits. The containers are brand new and use random credentials generated
 * here, so integration tests can never touch the development database, the development bucket or
 * anything in {@code .env}.
 *
 * <p>Raw {@link GenericContainer} is used on purpose: it needs nothing beyond the core Testcontainers
 * artifact, and only container ids are kept so a test can pause and resume the database.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
final class Containers {

    static final String DB_NAME = "cloudsync_it";
    static final String DB_USER = "it_user";
    static final String DB_PASSWORD = randomSecret();
    static final String MINIO_USER = "itminio" + randomSecret().substring(0, 8);
    static final String MINIO_PASSWORD = randomSecret();
    static final String BUCKET = "cloudsync-it";

    private static GenericContainer postgres;
    private static GenericContainer minio;

    private Containers() {
    }

    /** Used by {@code @EnabledIf}: integration tests are SKIPPED, never silently passed, without Docker. */
    static boolean dockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable e) {
            return false;
        }
    }

    static synchronized void start() {
        if (postgres == null) {
            GenericContainer db = new GenericContainer("postgres:17-alpine")
                    .withEnv("POSTGRES_DB", DB_NAME)
                    .withEnv("POSTGRES_USER", DB_USER)
                    .withEnv("POSTGRES_PASSWORD", DB_PASSWORD)
                    .withExposedPorts(5432)
                    // The official image prints this line twice: once for the temporary init server, once for the real one.
                    .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2));
            db.start();
            postgres = db;
        }
        if (minio == null) {
            String image = firstNonBlank(System.getProperty("cloudsync.it.minio-image"),
                    System.getenv("MINIO_IMAGE"), "cgr.dev/chainguard/minio:latest");
            GenericContainer storage = new GenericContainer(image)
                    .withEnv("MINIO_ROOT_USER", MINIO_USER)
                    .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASSWORD)
                    .withExposedPorts(9000)
                    .withCreateContainerCmdModifier(cmd -> ((com.github.dockerjava.api.command.CreateContainerCmd) cmd)
                            .withUser("0:0"))
                    .withCommand("server", "/data", "--console-address", ":9001")
                    .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
            storage.start();
            minio = storage;
        }
    }

    static String jdbcUrl() {
        // The short timeouts make a database outage show up in seconds instead of minutes.
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/" + DB_NAME
                + "?connectTimeout=3&socketTimeout=10";
    }

    static String minioEndpoint() {
        return "http://" + minio.getHost() + ":" + minio.getMappedPort(9000);
    }

    /** Freezes the database process: connections hang exactly as they do when a database host disappears. */
    static void pauseDatabase() {
        docker().pauseContainerCmd(postgres.getContainerId()).exec();
    }

    static void resumeDatabase() {
        docker().unpauseContainerCmd(postgres.getContainerId()).exec();
    }

    private static DockerClient docker() {
        return DockerClientFactory.instance().client();
    }

    private static String randomSecret() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
