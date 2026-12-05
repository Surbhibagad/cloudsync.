package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Duplicates are files of the SAME user with identical content (SHA-256), whatever their names. */
class DuplicateDetectionIT extends IntegrationTestBase {

    @Test
    void secondUploadOfIdenticalContentIsFlaggedButStillStored() {
        TestUser user = newUser();
        byte[] content = text("same bytes " + UUID.randomUUID());
        ApiClient.Reply first = api.upload(user.token(), "first.txt", content);

        ApiClient.Reply second = api.upload(user.token(), "renamed-copy.txt", content);

        assertThat(first.<Boolean>json("$.duplicate")).isFalse();
        assertThat(second.status()).isEqualTo(201);
        assertThat(second.<Boolean>json("$.duplicate")).isTrue();
        assertThat(second.<String>json("$.duplicateOf")).isEqualTo(first.<String>json("$.id"));
        assertThat(fileRows(user, "ACTIVE")).isEqualTo(2);
    }

    @Test
    void differentContentIsNotADuplicate() {
        TestUser user = newUser();
        api.upload(user.token(), "a.txt", text("content A " + UUID.randomUUID()));

        ApiClient.Reply other = api.upload(user.token(), "b.txt", text("content B " + UUID.randomUUID()));

        assertThat(other.<Boolean>json("$.duplicate")).isFalse();
        assertThat(api.get("/api/v1/files/duplicates", user.token()).<java.util.List<Object>>json("$")).isEmpty();
    }

    @Test
    void theDuplicatesEndpointGroupsCopiesAndReportsWastedSpace() {
        TestUser user = newUser();
        byte[] content = textOfSize(1500, "dup");
        uploadOk(user, "one.txt", content);
        uploadOk(user, "two.txt", content);
        uploadOk(user, "three.txt", content);

        ApiClient.Reply reply = api.get("/api/v1/files/duplicates", user.token());

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.<java.util.List<Object>>json("$")).hasSize(1);
        assertThat(reply.<Integer>json("$[0].fileCount")).isEqualTo(3);
        assertThat(reply.<Integer>json("$[0].sizeBytes")).isEqualTo(1500);
        assertThat(reply.<Integer>json("$[0].wastedBytes")).isEqualTo(3000);
        assertThat(reply.<String>json("$[0].sha256")).isEqualTo(FileLifecycleIT.sha256(content));
    }

    @Test
    void duplicatesAreNeverDetectedAcrossUsers() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        byte[] content = text("shared secret document " + UUID.randomUUID());
        uploadOk(alice, "alice.txt", content);

        ApiClient.Reply bobUpload = api.upload(bob.token(), "bob.txt", content);

        // If this were true, Bob could learn that Alice owns a file with this exact content.
        assertThat(bobUpload.<Boolean>json("$.duplicate")).isFalse();
        assertThat(bobUpload.<Object>json("$.duplicateOf")).isNull();
        assertThat(api.get("/api/v1/files/duplicates", alice.token()).<java.util.List<Object>>json("$")).isEmpty();
        assertThat(api.get("/api/v1/files/duplicates", bob.token()).<java.util.List<Object>>json("$")).isEmpty();
    }

    @Test
    void deletingTheCopyRemovesTheGroup() {
        TestUser user = newUser();
        byte[] content = text("to be deduplicated " + UUID.randomUUID());
        uploadOk(user, "keep.txt", content);
        String copy = uploadOk(user, "copy.txt", content);
        assertThat(api.get("/api/v1/files/duplicates", user.token()).<java.util.List<Object>>json("$")).hasSize(1);

        api.delete("/api/v1/files/" + copy, user.token());

        assertThat(api.get("/api/v1/files/duplicates", user.token()).<java.util.List<Object>>json("$")).isEmpty();
    }
}
