package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.cloudsync.exception.StorageException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * Object-storage failures. The real database and the real MinIO are used; a Mockito spy makes chosen
 * storage calls fail ("the network dropped here"), so each failure point of the upload and delete
 * protocols is exercised and the cleanup after it is checked in BOTH places.
 */
class StorageFailureIT extends IntegrationTestBase {

    private StorageException failure(String what) {
        return new StorageException(what, new RuntimeException("internal-host-9000 connection refused"));
    }

    /** Makes rows that the cleanup job considers old enough to retry. */
    private void ageTheRowsOf(TestUser user, String status) {
        jdbc.update("UPDATE file_metadata SET updated_at = now() - interval '10 minutes' WHERE owner_id = ?::uuid AND status = ?",
                user.id(), status);
    }

    @Test
    void whenStorageRefusesTheUploadTheClientGets503AndNothingIsKept() {
        TestUser user = newUser();
        doThrow(failure("store failed")).when(storage).store(anyString(), any(), anyLong(), anyString());

        ApiClient.Reply reply = api.upload(user.token(), "doomed.txt", textOfSize(2000, "doomed"));

        assertThat(reply.status()).isEqualTo(503);
        assertThat(reply.errorCode()).isEqualTo("STORAGE_UNAVAILABLE");
        assertThat(reply.text()).doesNotContain("internal-host").doesNotContain("9000");
        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).isEmpty();
        ApiClient.Reply usage = api.get("/api/v1/usage", user.token());
        assertThat(usage.<Integer>json("$.usedBytes")).isZero();
        assertThat(usage.<Integer>json("$.reservedBytes")).isZero();
    }

    @Test
    void theUserCanUploadAgainAfterTheStorageRecovers() {
        TestUser user = newUser();
        doThrow(failure("store failed")).when(storage).store(anyString(), any(), anyLong(), anyString());
        assertThat(api.upload(user.token(), "retry.txt", textOfSize(500, "retry")).status()).isEqualTo(503);

        Mockito.reset(storage);

        assertThat(api.upload(user.token(), "retry.txt", textOfSize(500, "retry2")).status()).isEqualTo(201);
        assertThat(fileRows(user, "ACTIVE")).isEqualTo(1);
    }

    @Test
    void aFailureAfterTheBytesWereStoredRemovesTheStoredObject() {
        TestUser user = newUser();
        // The real store runs (the object REALLY lands in MinIO), then the call "fails".
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw failure("connection lost after the last byte");
        }).when(storage).store(anyString(), any(), anyLong(), anyString());

        ApiClient.Reply reply = api.upload(user.token(), "late-failure.txt", textOfSize(3000, "late"));

        assertThat(reply.status()).isEqualTo(503);
        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).as("the half-finished object must not be left behind").isEmpty();
    }

    @Test
    void ifCleanupFailsTooTheRowIsHiddenFreesTheQuotaAndTheCleanerFinishesTheJob() {
        TestUser user = newUser();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw failure("connection lost after the last byte");
        }).when(storage).store(anyString(), any(), anyLong(), anyString());
        doThrow(failure("delete failed too")).when(storage).delete(anyString());

        ApiClient.Reply reply = api.upload(user.token(), "stuck.txt", textOfSize(3000, "stuck"));

        assertThat(reply.status()).isEqualTo(503);
        // Visible state: the leftovers are marked for deletion, invisible and not counted
        assertThat(fileRows(user, "DELETING")).isEqualTo(1);
        assertThat(objectKeys(user)).hasSize(1);
        assertThat(api.get("/api/v1/files", user.token()).<Integer>json("$.totalElements")).isZero();
        ApiClient.Reply usage = api.get("/api/v1/usage", user.token());
        assertThat(usage.<Integer>json("$.usedBytes")).isZero();
        assertThat(usage.<Integer>json("$.reservedBytes")).isZero();

        // Storage is back: the cleaner repairs it.
        Mockito.reset(storage);
        ageTheRowsOf(user, "DELETING");
        int repaired = cleaner.runOnce();

        assertThat(repaired).isGreaterThanOrEqualTo(1);
        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).isEmpty();
    }

    @Test
    void aDeleteThatCannotReachStorageStillHidesTheFileAndIsFinishedLater() {
        TestUser user = newUser();
        String id = uploadOk(user, "slow-delete.txt", textOfSize(1200, "slow"));
        doThrow(failure("delete failed")).when(storage).delete(anyString());

        ApiClient.Reply reply = api.delete("/api/v1/files/" + id, user.token());

        assertThat(reply.status()).isEqualTo(204);
        assertThat(api.get("/api/v1/files/" + id, user.token()).status()).isEqualTo(404);
        assertThat(api.get("/api/v1/files/" + id + "/download", user.token()).status()).isEqualTo(404);
        assertThat(fileRows(user, "DELETING")).isEqualTo(1);
        assertThat(objectKeys(user)).hasSize(1);
        assertThat(api.get("/api/v1/usage", user.token()).<Integer>json("$.fileCount")).isZero();

        Mockito.reset(storage);
        ageTheRowsOf(user, "DELETING");
        cleaner.runOnce();

        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).isEmpty();
    }

    @Test
    void aDownloadThatCannotReachStorageIs503AndMetadataStillWorks() {
        TestUser user = newUser();
        byte[] content = textOfSize(800, "dl");
        String id = uploadOk(user, "dl.txt", content);
        doThrow(failure("open failed")).when(storage).open(anyString());

        ApiClient.Reply down = api.get("/api/v1/files/" + id + "/download", user.token());

        assertThat(down.status()).isEqualTo(503);
        assertThat(down.errorCode()).isEqualTo("STORAGE_UNAVAILABLE");
        assertThat(down.text()).doesNotContain("internal-host");
        assertThat(api.get("/api/v1/files/" + id, user.token()).status()).isEqualTo(200);

        Mockito.reset(storage);
        assertThat(api.get("/api/v1/files/" + id + "/download", user.token()).body()).isEqualTo(content);
    }

    @Test
    void anObjectThatVanishedFromStorageGivesA404NotACrash() {
        TestUser user = newUser();
        String id = uploadOk(user, "lost.txt", textOfSize(700, "lost"));
        removeObjectDirectly(objectKeyOf(id));

        ApiClient.Reply reply = api.get("/api/v1/files/" + id + "/download", user.token());

        assertThat(reply.status()).isEqualTo(404);
        assertThat(reply.errorCode()).isEqualTo("NOT_FOUND");
    }

    @Test
    void streamingUploadsCleanUpAfterStorageFailuresToo() {
        TestUser user = newUser();
        doThrow(failure("store failed")).when(storage).store(anyString(), any(), anyLong(), anyString());

        ApiClient.Reply reply = api.stream(user.token(), "s.txt", textOfSize(4000, "stream"), "application/octet-stream");

        assertThat(reply.status()).isEqualTo(503);
        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).isEmpty();
    }
}
