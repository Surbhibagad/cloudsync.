package com.cloudsync.service;

import com.cloudsync.config.StorageProperties;
import com.cloudsync.dto.ConnectivityResponse;
import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Checks that the application can really talk to PostgreSQL and to object storage.
 *
 * <p>Failures are logged (message only, never credentials) and reported as DOWN instead of
 * being thrown, so the caller always gets an answer.
 */
@Service
public class ConnectivityService {

    private static final Logger log = LoggerFactory.getLogger(ConnectivityService.class);
    private static final int DATABASE_TIMEOUT_SECONDS = 2;
    private static final String UP = "UP";
    private static final String DOWN = "DOWN";

    private final DataSource dataSource;
    private final MinioClient minioClient;
    private final StorageProperties storageProperties;

    public ConnectivityService(DataSource dataSource, MinioClient minioClient,
                               StorageProperties storageProperties) {
        this.dataSource = dataSource;
        this.minioClient = minioClient;
        this.storageProperties = storageProperties;
    }

    public ConnectivityResponse check() {
        boolean databaseUp = isDatabaseUp();
        boolean storageUp = isStorageUp();
        String overall = databaseUp && storageUp ? UP : DOWN;
        return new ConnectivityResponse(overall, label(databaseUp), label(storageUp));
    }

    private boolean isDatabaseUp() {
        // try-with-resources returns the connection to the pool even if something fails
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(DATABASE_TIMEOUT_SECONDS);
        } catch (SQLException e) {
            log.warn("Database connectivity check failed: {}", e.getMessage());
            return false;
        }
    }

    private boolean isStorageUp() {
        try {
            return minioClient.bucketExists(
                    BucketExistsArgs.builder().bucket(storageProperties.bucket()).build());
        } catch (Exception e) {
            log.warn("Object storage connectivity check failed: {}", e.getMessage());
            return false;
        }
    }

    private static String label(boolean up) {
        return up ? UP : DOWN;
    }
}
