package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A REAL database outage: the PostgreSQL container is frozen (docker pause), which is what an
 * unreachable database host looks like to the application: connections hang rather than fail fast.
 * The tests check the application answers with controlled 503s, keeps its liveness endpoint up,
 * reports the outage on the dependency check, and recovers by itself afterwards without data loss.
 */
class DatabaseOutageIT extends IntegrationTestBase {

    @AfterEach
    void alwaysResumeTheDatabase() {
        try {
            Containers.resumeDatabase();
        } catch (RuntimeException alreadyRunning) {
            // not paused: nothing to do
        }
    }

    @Test
    @Timeout(240)
    void theApplicationDegradesGracefullyAndRecovers() throws Exception {
        TestUser user = newUser();
        byte[] content = text("survives the outage " + UUID.randomUUID());
        String id = uploadOk(user, "before.txt", content);

        Containers.pauseDatabase();

        ApiClient.Reply list = api.get("/api/v1/files", user.token());
        assertThat(list.status()).as("list during outage: %s", list.text()).isEqualTo(503);
        assertThat(list.errorCode()).isEqualTo("DATABASE_UNAVAILABLE");

        ApiClient.Reply login = api.postJson("/api/v1/auth/login",
                "{\"email\":\"" + user.email() + "\",\"password\":\"" + PASSWORD + "\"}", null);
        assertThat(login.status()).as("login during outage: %s", login.text()).isEqualTo(503);

        ApiClient.Reply upload = api.upload(user.token(), "during.txt", textOfSize(500, "during"));
        assertThat(upload.status()).as("upload during outage: %s", upload.text()).isEqualTo(503);
        assertThat(objectKeys(user)).as("no object may be stored while the database is down").hasSize(1);

        // Liveness does not depend on the database; the dependency check reports it as down.
        assertThat(api.get("/api/v1/health", null).status()).isEqualTo(200);
        ApiClient.Reply dependencies = api.get("/api/v1/health/dependencies", null);
        assertThat(dependencies.<String>json("$.database")).isEqualTo("DOWN");
        assertThat(dependencies.<String>json("$.storage")).isEqualTo("UP");
        assertThat(dependencies.<String>json("$.status")).isEqualTo("DOWN");

        Containers.resumeDatabase();

        // Recovery: the connection pool replaces its dead connections without a restart.
        ApiClient.Reply recovered = null;
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            recovered = api.get("/api/v1/files/" + id, user.token());
            if (recovered.status() == 200) {
                break;
            }
            Thread.sleep(1000);
        }
        assertThat(recovered).isNotNull();
        assertThat(recovered.status()).as("after recovery: %s", recovered.text()).isEqualTo(200);
        assertThat(api.get("/api/v1/files/" + id + "/download", user.token()).body()).isEqualTo(content);
        assertThat(api.get("/api/v1/health/dependencies", null).<String>json("$.database")).isEqualTo("UP");
        assertThat(fileRows(user, "ACTIVE")).isEqualTo(1);
        assertThat(api.upload(user.token(), "after.txt", textOfSize(500, "after")).status()).isEqualTo(201);
    }
}
