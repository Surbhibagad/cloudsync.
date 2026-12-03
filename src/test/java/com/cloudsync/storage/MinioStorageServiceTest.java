package com.cloudsync.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cloudsync.config.StorageProperties;
import com.cloudsync.exception.StorageException;
import io.minio.GetObjectArgs;
import io.minio.GetObjectResponse;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Checks how the adapter talks to the MinIO SDK and that SDK failures become a generic
 * StorageException. Real MinIO behaviour is verified later with Testcontainers and by the smoke test.
 */
class MinioStorageServiceTest {

    private final MinioClient client = mock(MinioClient.class);
    private final StorageProperties properties = new StorageProperties("http://localhost:9000", "key", "secret", "my-bucket");
    private final MinioStorageService storage = new MinioStorageService(client, properties);

    @Test
    void storeSendsTheBytesToTheConfiguredBucketUnderTheGivenKey() throws Exception {
        InputStream content = new ByteArrayInputStream(new byte[] {1, 2, 3});

        storage.store("user-1/object-1", content, 3, "text/plain");

        ArgumentCaptor<PutObjectArgs> args = ArgumentCaptor.forClass(PutObjectArgs.class);
        verify(client).putObject(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(args.getValue().object()).isEqualTo("user-1/object-1");
        assertThat(args.getValue().contentType().toString()).isEqualTo("text/plain");
    }

    @Test
    void openAsksForTheObjectInTheConfiguredBucketAndReturnsItsStream() throws Exception {
        GetObjectResponse response = mock(GetObjectResponse.class);
        when(client.getObject(any(GetObjectArgs.class))).thenReturn(response);

        InputStream stream = storage.open("user-1/object-1");

        assertThat(stream).isSameAs(response);
        ArgumentCaptor<GetObjectArgs> args = ArgumentCaptor.forClass(GetObjectArgs.class);
        verify(client).getObject(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(args.getValue().object()).isEqualTo("user-1/object-1");
    }

    @Test
    void deleteRemovesTheObjectFromTheConfiguredBucket() throws Exception {
        storage.delete("user-1/object-1");

        ArgumentCaptor<RemoveObjectArgs> args = ArgumentCaptor.forClass(RemoveObjectArgs.class);
        verify(client).removeObject(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(args.getValue().object()).isEqualTo("user-1/object-1");
    }

    @Test
    void sdkFailuresBecomeAGenericStorageExceptionThatLeaksNothing() throws Exception {
        IllegalStateException sdkFailure = new IllegalStateException("connect to storage-host-7:9000 failed, access key AKIA123");
        when(client.putObject(any(PutObjectArgs.class))).thenThrow(sdkFailure);
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(sdkFailure);
        org.mockito.Mockito.doThrow(sdkFailure).when(client).removeObject(any(RemoveObjectArgs.class));

        InputStream content = new ByteArrayInputStream(new byte[3]);
        assertThatThrownBy(() -> storage.store("k", content, 3, "text/plain"))
                .isInstanceOf(StorageException.class)
                .hasCause(sdkFailure)
                .message().doesNotContain("storage-host-7").doesNotContain("AKIA123");
        assertThatThrownBy(() -> storage.open("k"))
                .isInstanceOf(StorageException.class)
                .message().doesNotContain("storage-host-7");
        assertThatThrownBy(() -> storage.delete("k"))
                .isInstanceOf(StorageException.class)
                .message().doesNotContain("storage-host-7");
    }
}
