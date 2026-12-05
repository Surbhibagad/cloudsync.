package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Storage quotas, including the race where many uploads arrive at the same moment. */
class QuotaIT extends IntegrationTestBase {

    @Test
    void anUploadThatDoesNotFitIsRefusedAndKeepsNothing() {
        TestUser user = newUser();
        setQuota(user, 1000);
        assertThat(api.upload(user.token(), "first.txt", textOfSize(600, "q1")).status()).isEqualTo(201);

        ApiClient.Reply reply = api.upload(user.token(), "second.txt", textOfSize(600, "q2"));

        assertThat(reply.status()).isEqualTo(422);
        assertThat(reply.errorCode()).isEqualTo("QUOTA_EXCEEDED");
        assertThat(fileRows(user)).isEqualTo(1);
        assertThat(objectKeys(user)).hasSize(1);
    }

    @Test
    void aFileThatFitsExactlyIsAcceptedAndOneMoreByteIsNot() {
        TestUser user = newUser();
        setQuota(user, 500);

        assertThat(api.upload(user.token(), "exact.txt", textOfSize(500, "exact")).status()).isEqualTo(201);
        ApiClient.Reply usage = api.get("/api/v1/usage", user.token());
        assertThat(usage.<Integer>json("$.availableBytes")).isZero();
        assertThat(api.upload(user.token(), "one-more.txt", textOfSize(1, "x")).status()).isEqualTo(422);
    }

    @Test
    void deletingAFileFreesItsQuota() {
        TestUser user = newUser();
        setQuota(user, 1000);
        String id = uploadOk(user, "big.txt", textOfSize(900, "free"));
        assertThat(api.upload(user.token(), "blocked.txt", textOfSize(500, "blocked")).status()).isEqualTo(422);

        api.delete("/api/v1/files/" + id, user.token());

        assertThat(api.upload(user.token(), "now-fits.txt", textOfSize(500, "fits")).status()).isEqualTo(201);
    }

    @Test
    void oneUsersQuotaDoesNotAffectAnother() {
        TestUser small = newUser();
        TestUser normal = newUser();
        setQuota(small, 10);

        assertThat(api.upload(small.token(), "a.txt", textOfSize(100, "s")).status()).isEqualTo(422);
        assertThat(api.upload(normal.token(), "a.txt", textOfSize(100, "n")).status()).isEqualTo(201);
    }

    @Test
    @Timeout(120)
    void eightSimultaneousUploadsCannotOverrunTheQuota() throws Exception {
        TestUser user = newUser();
        setQuota(user, 1_000_000);
        int uploads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(uploads);
        try {
            List<Callable<Integer>> jobs = new ArrayList<>();
            for (int i = 0; i < uploads; i++) {
                String name = "parallel-" + i + ".txt";
                byte[] content = textOfSize(300_000, "race" + i);
                jobs.add(() -> api.upload(user.token(), name, content).status());
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : pool.invokeAll(jobs)) {
                statuses.add(f.get(90, TimeUnit.SECONDS));
            }

            // 3 x 300,000 = 900,000 fits in 1,000,000; a 4th would not.
            assertThat(statuses.stream().filter(s -> s == 201).count()).as("accepted: %s", statuses).isEqualTo(3);
            assertThat(statuses.stream().filter(s -> s == 422).count()).as("refused: %s", statuses).isEqualTo(5);
            assertThat(fileRows(user, "ACTIVE")).isEqualTo(3);
            assertThat(objectKeys(user)).hasSize(3);
            ApiClient.Reply usage = api.get("/api/v1/usage", user.token());
            assertThat(usage.<Integer>json("$.usedBytes")).isEqualTo(900_000);
            assertThat(usage.<Integer>json("$.reservedBytes")).isZero();
        } finally {
            pool.shutdownNow();
        }
    }
}
