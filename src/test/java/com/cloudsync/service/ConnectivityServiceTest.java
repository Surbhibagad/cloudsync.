package com.cloudsync.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cloudsync.config.StorageProperties;
import com.cloudsync.dto.ConnectivityResponse;
import io.minio.BucketExistsArgs;
import io.minio.MinioClient;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class ConnectivityServiceTest {

    private final DataSource dataSource = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final MinioClient minioClient = mock(MinioClient.class);
    private final StorageProperties properties =
            new StorageProperties("http://localhost:9000", "key", "secret", "test-bucket");

    private final ConnectivityService service = new ConnectivityService(dataSource, minioClient, properties);

    @Test
    void reportsUpWhenDatabaseAndStorageAreReachable() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(anyInt())).thenReturn(true);
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        ConnectivityResponse response = service.check();

        assertThat(response.status()).isEqualTo("UP");
        assertThat(response.database()).isEqualTo("UP");
        assertThat(response.storage()).isEqualTo("UP");
    }

    @Test
    void reportsDownWhenDatabaseIsUnreachable() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("connection refused"));
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);

        ConnectivityResponse response = service.check();

        assertThat(response.status()).isEqualTo("DOWN");
        assertThat(response.database()).isEqualTo("DOWN");
        assertThat(response.storage()).isEqualTo("UP");
    }

    @Test
    void reportsDownWhenStorageIsUnreachable() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(anyInt())).thenReturn(true);
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenThrow(new IllegalStateException("unreachable"));

        ConnectivityResponse response = service.check();

        assertThat(response.status()).isEqualTo("DOWN");
        assertThat(response.database()).isEqualTo("UP");
        assertThat(response.storage()).isEqualTo("DOWN");
    }

    @Test
    void reportsDownWhenBucketDoesNotExist() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(anyInt())).thenReturn(true);
        when(minioClient.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);

        assertThat(service.check().storage()).isEqualTo("DOWN");
    }
}
