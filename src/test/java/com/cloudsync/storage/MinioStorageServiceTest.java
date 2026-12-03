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
import io.minio.ListObjectsArgs;
import io.minio.PutObjectArgs;
import io.minio.Result;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import io.minio.messages.ErrorResponse;
import io.minio.messages.Item;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import com.cloudsync.exception.StorageObjectMissingException;
import java.io.ByteArrayInputStream;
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
        // contentType() returns the SDK's media-type object, so compare its text form.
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
        // A runtime exception: Mockito only allows checked exceptions that the mocked method declares,
        // and the adapter catches every Exception anyway.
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

    // ------------------------------------------------------------------ missing object

    private static ErrorResponseException errorWithCode(String code) {
        ErrorResponse response = mock(ErrorResponse.class);
        when(response.code()).thenReturn(code);
        ErrorResponseException e = mock(ErrorResponseException.class);
        when(e.errorResponse()).thenReturn(response);
        return e;
    }

    @Test
    void openMapsNoSuchKeyToStorageObjectMissingException() throws Exception {
        ErrorResponseException failure = errorWithCode("NoSuchKey");
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(failure);

        assertThatThrownBy(() -> storage.open("k")).isInstanceOf(StorageObjectMissingException.class);
    }

    @Test
    void openKeepsOtherServerErrorsAsPlainStorageException() throws Exception {
        ErrorResponseException failure = errorWithCode("InternalError");
        when(client.getObject(any(GetObjectArgs.class))).thenThrow(failure);

        assertThatThrownBy(() -> storage.open("k"))
                .isInstanceOf(StorageException.class)
                .isNotInstanceOf(StorageObjectMissingException.class);
    }

    // ------------------------------------------------------------------ listing

    private static Result<Item> resultOf(String name, boolean dir, ZonedDateTime modified) throws Exception {
        Item item = mock(Item.class);
        when(item.objectName()).thenReturn(name);
        when(item.isDir()).thenReturn(dir);
        when(item.lastModified()).thenReturn(modified);
        Result<Item> result = mock(Result.class);
        when(result.get()).thenReturn(item);
        return result;
    }

    @Test
    void forEachObjectReportsEveryObjectAndSkipsDirectories() throws Exception {
        ZonedDateTime t = ZonedDateTime.parse("2026-01-02T03:04:05Z");
        List<Result<Item>> listing = List.of(
                resultOf("u1/a", false, t), resultOf("u1/", true, null), resultOf("u1/b", false, t));
        when(client.listObjects(any(ListObjectsArgs.class))).thenReturn(listing);

        List<StoredObject> seen = new ArrayList<>();
        storage.forEachObject(seen::add);

        assertThat(seen).extracting(StoredObject::key).containsExactly("u1/a", "u1/b");
        assertThat(seen.get(0).lastModified()).isEqualTo(t.toInstant());
        ArgumentCaptor<ListObjectsArgs> args = ArgumentCaptor.forClass(ListObjectsArgs.class);
        verify(client).listObjects(args.capture());
        assertThat(args.getValue().bucket()).isEqualTo("my-bucket");
        assertThat(args.getValue().recursive()).isTrue();
    }

    @Test
    void forEachObjectWrapsListingFailuresInStorageException() throws Exception {
        Result<Item> broken = mock(Result.class);
        // An Answer may throw any checked exception; thenThrow only allows the ones the method declares.
        when(broken.get()).thenAnswer(inv -> { throw new java.io.IOException("connection reset by host-9"); });
        when(client.listObjects(any(ListObjectsArgs.class))).thenReturn(List.of(broken));

        assertThatThrownBy(() -> storage.forEachObject(o -> { }))
                .isInstanceOf(StorageException.class)
                .message().doesNotContain("host-9");
    }

    @Test
    void forEachObjectDoesNotDisguiseConsumerProblemsAsStorageFailures() throws Exception {
        List<Result<Item>> listing = List.of(resultOf("u1/a", false, ZonedDateTime.now()));
        when(client.listObjects(any(ListObjectsArgs.class))).thenReturn(listing);

        assertThatThrownBy(() -> storage.forEachObject(o -> { throw new IllegalArgumentException("bug"); }))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
