package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Two real users, real data: neither can see, read, change or even detect the other's files. The
 * "not yours" answer must be indistinguishable from "does not exist" so ids cannot be probed.
 */
class UserIsolationIT extends IntegrationTestBase {

    @Test
    void anotherUserGetsTheSame404ForSomeoneElsesFileAsForAFileThatDoesNotExist() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        String aliceFile = uploadOk(alice, "alice-private.txt", text("alice only " + UUID.randomUUID()));
        String neverExisted = UUID.randomUUID().toString();

        ApiClient.Reply foreign = api.get("/api/v1/files/" + aliceFile, bob.token());
        ApiClient.Reply missing = api.get("/api/v1/files/" + neverExisted, bob.token());

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(foreign.errorCode()).isEqualTo(missing.errorCode());
        assertThat(foreign.<String>json("$.error.message")).isEqualTo(missing.<String>json("$.error.message"));
        assertThat(foreign.text()).doesNotContain("alice-private");
    }

    @Test
    void anotherUserCannotDownloadSomeoneElsesFile() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        String secret = "TOP-SECRET-" + UUID.randomUUID();
        String aliceFile = uploadOk(alice, "secret.txt", text(secret));

        ApiClient.Reply reply = api.get("/api/v1/files/" + aliceFile + "/download", bob.token());

        assertThat(reply.status()).isEqualTo(404);
        assertThat(reply.text()).doesNotContain(secret);
    }

    @Test
    void anotherUserCannotDeleteSomeoneElsesFile() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        byte[] content = text("must survive " + UUID.randomUUID());
        String aliceFile = uploadOk(alice, "survivor.txt", content);

        ApiClient.Reply reply = api.delete("/api/v1/files/" + aliceFile, bob.token());

        assertThat(reply.status()).isEqualTo(404);
        assertThat(fileRows(alice, "ACTIVE")).isEqualTo(1);
        assertThat(objectKeys(alice)).hasSize(1);
        assertThat(api.get("/api/v1/files/" + aliceFile + "/download", alice.token()).body()).isEqualTo(content);
    }

    @Test
    void listingAndSearchOnlyShowTheCallersOwnFiles() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        String marker = "shared-name-" + UUID.randomUUID().toString().substring(0, 8);
        String aliceFile = uploadOk(alice, marker + ".txt", text("alice " + UUID.randomUUID()));
        String bobFile = uploadOk(bob, marker + ".txt", text("bob " + UUID.randomUUID()));

        List<String> aliceSees = ApiClient.ids(api.get("/api/v1/files?q=" + marker, alice.token()));
        List<String> bobSees = ApiClient.ids(api.get("/api/v1/files?q=" + marker, bob.token()));

        assertThat(aliceSees).containsExactly(aliceFile);
        assertThat(bobSees).containsExactly(bobFile);
        assertThat(ApiClient.ids(api.get("/api/v1/files?size=100", alice.token()))).doesNotContain(bobFile);
    }

    @Test
    void usageIsCountedPerUser() {
        TestUser alice = newUser();
        TestUser bob = newUser();
        uploadOk(alice, "a.txt", textOfSize(3000, "alice"));

        assertThat(api.get("/api/v1/usage", alice.token()).<Integer>json("$.usedBytes")).isEqualTo(3000);
        assertThat(api.get("/api/v1/usage", bob.token()).<Integer>json("$.usedBytes")).isZero();
        assertThat(api.get("/api/v1/usage", bob.token()).<Integer>json("$.fileCount")).isZero();
    }

    @Test
    void theOwnerIsTakenFromTheTokenNeverFromTheRequest() {
        TestUser alice = newUser();
        TestUser bob = newUser();

        // Extra "owner" parameters are ignored: the file belongs to whoever the token says.
        ApiClient.Reply reply = api.stream(bob.token(), "mine.txt&ownerId=" + alice.id(), text("owner test " + UUID.randomUUID()),
                "application/octet-stream");

        assertThat(reply.status()).isEqualTo(201);
        assertThat(fileRows(bob)).isEqualTo(1);
        assertThat(fileRows(alice)).isZero();
    }

    @Test
    void aDeletedUsersTokenIsNotEnoughToReadAnotherUsersData() {
        // A token for a user id that has no row (for example a deleted account) sees an empty world, not someone else's.
        TestUser alice = newUser();
        uploadOk(alice, "a.txt", text("alice " + UUID.randomUUID()));
        String ghost = forgeToken(UUID.randomUUID().toString(), ISSUER,
                java.time.Instant.now().plusSeconds(300), JWT_SECRET_BASE64, List.of("USER"));

        ApiClient.Reply list = api.get("/api/v1/files", ghost);

        assertThat(list.status()).isEqualTo(200);
        assertThat(list.<Integer>json("$.totalElements")).isZero();
    }
}
