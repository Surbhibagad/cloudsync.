package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Upload, metadata, listing, download and deletion with a real database and a real object store. */
class FileLifecycleIT extends IntegrationTestBase {

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------ upload

    @Test
    void uploadStoresTheObjectAndTheRecordAndReturnsTheHash() {
        TestUser user = newUser();
        byte[] content = text("hello cloudsync " + UUID.randomUUID());

        ApiClient.Reply reply = api.upload(user.token(), "hello.txt", content);

        assertThat(reply.status()).isEqualTo(201);
        String id = reply.json("$.id");
        assertThat(reply.header("Location")).isEqualTo("/api/v1/files/" + id);
        assertThat(reply.<String>json("$.originalFilename")).isEqualTo("hello.txt");
        assertThat(reply.<String>json("$.contentType")).isEqualTo("text/plain");
        assertThat(reply.<Integer>json("$.sizeBytes")).isEqualTo(content.length);
        assertThat(reply.<String>json("$.sha256")).isEqualTo(sha256(content));
        assertThat(reply.<Boolean>json("$.duplicate")).isFalse();
        // Database and storage agree
        assertThat(fileRows(user, "ACTIVE")).isEqualTo(1);
        assertThat(objectKeys(user)).containsExactly(objectKeyOf(id));
        assertThat(objectKeyOf(id)).startsWith(user.id() + "/");
        // The internal object key and the owner id are never sent to clients
        assertThat(reply.text()).doesNotContain(objectKeyOf(id)).doesNotContain("objectKey").doesNotContain("ownerId");
    }

    @Test
    void theServerChoosesTheContentTypeNotTheClient() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.upload(user.token(), "data.json", text("{\"a\":1}"));

        assertThat(reply.status()).isEqualTo(201);
        assertThat(reply.<String>json("$.contentType")).isEqualTo("application/json");
    }

    @Test
    void aRealPdfSignatureIsAccepted() {
        TestUser user = newUser();

        ApiClient.Reply reply = api.upload(user.token(), "doc.pdf", text("%PDF-1.4\n% test " + UUID.randomUUID()));

        assertThat(reply.status()).isEqualTo(201);
        assertThat(reply.<String>json("$.contentType")).isEqualTo("application/pdf");
    }

    @Test
    @Timeout(180)
    void aTwelveMebibyteFileStreamsToStorageAndComesBackByteForByte() {
        TestUser user = newUser();
        byte[] content = textOfSize(12 * 1024 * 1024, "big");

        ApiClient.Reply upload = api.stream(user.token(), "big.txt", content, "application/octet-stream");

        assertThat(upload.status()).isEqualTo(201);
        assertThat(upload.<String>json("$.sha256")).isEqualTo(sha256(content));
        assertThat(upload.<Integer>json("$.sizeBytes")).isEqualTo(content.length);
        ApiClient.Reply download = api.get("/api/v1/files/" + upload.json("$.id") + "/download", user.token());
        assertThat(download.status()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(content);
    }

    // ------------------------------------------------------------ metadata

    @Test
    void metadataIsReturnedForTheOwner() {
        TestUser user = newUser();
        byte[] content = text("metadata " + UUID.randomUUID());
        String id = uploadOk(user, "meta.txt", content);

        ApiClient.Reply reply = api.get("/api/v1/files/" + id, user.token());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.<String>json("$.id")).isEqualTo(id);
        assertThat(reply.<String>json("$.originalFilename")).isEqualTo("meta.txt");
        assertThat(reply.<String>json("$.sha256")).isEqualTo(sha256(content));
        assertThat(reply.<String>json("$.uploadedAt")).isNotBlank();
    }

    @Test
    void anUnknownIdIsA404AndANonUuidIsA400() {
        TestUser user = newUser();

        ApiClient.Reply unknown = api.get("/api/v1/files/" + UUID.randomUUID(), user.token());
        ApiClient.Reply notAUuid = api.get("/api/v1/files/not-a-uuid", user.token());

        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.errorCode()).isEqualTo("NOT_FOUND");
        assertThat(notAUuid.status()).isEqualTo(400);
    }

    // ------------------------------------------------------------ listing

    @Test
    void listingSupportsSearchTypeFilterSortingAndPaging() {
        TestUser user = newUser();
        String token = "zq" + UUID.randomUUID().toString().substring(0, 8);
        uploadOk(user, "a-" + token + ".txt", text("one " + UUID.randomUUID()));
        uploadOk(user, "b-" + token + ".txt", textOfSize(2000, "two"));
        uploadOk(user, "c-" + token + ".txt", textOfSize(500, "three"));
        uploadOk(user, "d-other.json", text("{\"k\":\"" + UUID.randomUUID() + "\"}"));
        uploadOk(user, "e-other.csv", text("a,b\n1," + UUID.randomUUID()));

        ApiClient.Reply all = api.get("/api/v1/files", user.token());
        assertThat(all.<Integer>json("$.totalElements")).isEqualTo(5);

        ApiClient.Reply search = api.get("/api/v1/files?q=" + token, user.token());
        assertThat(search.<Integer>json("$.totalElements")).isEqualTo(3);

        ApiClient.Reply json = api.get("/api/v1/files?contentType=application/json", user.token());
        assertThat(json.<Integer>json("$.totalElements")).isEqualTo(1);
        assertThat(json.<String>json("$.content[0].originalFilename")).isEqualTo("d-other.json");

        ApiClient.Reply bySize = api.get("/api/v1/files?q=" + token + "&sort=sizeBytes,desc", user.token());
        assertThat(bySize.<List<Integer>>json("$.content[*].sizeBytes")).isSortedAccordingTo(java.util.Comparator.reverseOrder());

        ApiClient.Reply byName = api.get("/api/v1/files?q=" + token + "&sort=originalFilename,asc", user.token());
        assertThat(byName.<List<String>>json("$.content[*].originalFilename"))
                .containsExactly("a-" + token + ".txt", "b-" + token + ".txt", "c-" + token + ".txt");

        ApiClient.Reply lastPage = api.get("/api/v1/files?size=2&page=2&sort=originalFilename,asc", user.token());
        assertThat(lastPage.<Integer>json("$.totalPages")).isEqualTo(3);
        assertThat(lastPage.<List<Object>>json("$.content")).hasSize(1);
    }

    @Test
    void invalidListParametersAreRejected() {
        TestUser user = newUser();

        assertThat(api.get("/api/v1/files?sort=password_hash,asc", user.token()).status()).isEqualTo(400);
        assertThat(api.get("/api/v1/files?page=-1", user.token()).status()).isEqualTo(400);
        assertThat(api.get("/api/v1/files?size=100000", user.token()).status()).isEqualTo(400);
        assertThat(api.get("/api/v1/files?minSize=10&maxSize=5", user.token()).status()).isEqualTo(400);
    }

    // ------------------------------------------------------------ download

    @Test
    void downloadReturnsTheExactBytesWithSafeHeaders() {
        TestUser user = newUser();
        byte[] content = textOfSize(50_000, "download");
        String id = uploadOk(user, "résumé final.txt", content);

        ApiClient.Reply reply = api.get("/api/v1/files/" + id + "/download", user.token());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).isEqualTo(content);
        assertThat(reply.header("Content-Length")).isEqualTo(String.valueOf(content.length));
        assertThat(reply.header("Content-Type")).startsWith("text/plain");
        assertThat(reply.header("Content-Disposition")).startsWith("attachment");
        assertThat(reply.header("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void downloadWorksWithTheSessionCookie() {
        TestUser user = newUser();
        byte[] content = text("cookie download " + UUID.randomUUID());
        String id = uploadOk(user, "c.txt", content);

        ApiClient.Reply reply = api.getWithCookie("/api/v1/files/" + id + "/download", user.token());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).isEqualTo(content);
    }

    // ------------------------------------------------------------ deletion

    @Test
    void deleteRemovesTheRecordAndTheStoredObject() {
        TestUser user = newUser();
        String id = uploadOk(user, "gone.txt", text("delete me " + UUID.randomUUID()));
        assertThat(objectKeys(user)).hasSize(1);

        ApiClient.Reply reply = api.delete("/api/v1/files/" + id, user.token());

        assertThat(reply.status()).isEqualTo(204);
        assertThat(api.get("/api/v1/files/" + id, user.token()).status()).isEqualTo(404);
        assertThat(api.get("/api/v1/files/" + id + "/download", user.token()).status()).isEqualTo(404);
        assertThat(fileRows(user)).isZero();
        assertThat(objectKeys(user)).isEmpty();
    }

    @Test
    void deletingTwiceGivesA404TheSecondTime() {
        TestUser user = newUser();
        String id = uploadOk(user, "twice.txt", text("twice " + UUID.randomUUID()));

        assertThat(api.delete("/api/v1/files/" + id, user.token()).status()).isEqualTo(204);
        assertThat(api.delete("/api/v1/files/" + id, user.token()).status()).isEqualTo(404);
    }

    @Test
    void usageFollowsUploadsAndDeletes() {
        TestUser user = newUser();
        byte[] content = textOfSize(4000, "usage");
        String id = uploadOk(user, "usage.txt", content);

        ApiClient.Reply after = api.get("/api/v1/usage", user.token());
        assertThat(after.<Integer>json("$.usedBytes")).isEqualTo(4000);
        assertThat(after.<Integer>json("$.fileCount")).isEqualTo(1);
        assertThat(after.<Integer>json("$.reservedBytes")).isZero();

        api.delete("/api/v1/files/" + id, user.token());

        ApiClient.Reply cleared = api.get("/api/v1/usage", user.token());
        assertThat(cleared.<Integer>json("$.usedBytes")).isZero();
        assertThat(cleared.<Integer>json("$.fileCount")).isZero();
    }
}
