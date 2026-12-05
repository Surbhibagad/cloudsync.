package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The reconciler compares the real bucket with the real table: orphans go, tracked objects stay. */
class ReconciliationIT extends IntegrationTestBase {

    @Test
    void orphanedObjectsAreRemovedAndTrackedObjectsAreKept() {
        TestUser owner = newUser();
        TestUser admin = newAdmin();
        // Enough tracked objects that the circuit breaker (>50% orphans) cannot trip.
        byte[] kept = textOfSize(900, "kept");
        String keptId = uploadOk(owner, "kept.txt", kept);
        for (int i = 0; i < 10; i++) {
            uploadOk(owner, "filler-" + i + ".txt", textOfSize(300, "filler" + i));
        }
        String orphanKey = owner.id() + "/" + UUID.randomUUID();
        putObjectDirectly(orphanKey, text("nobody owns me"));
        assertThat(objectKeys(owner)).contains(orphanKey);

        ApiClient.Reply report = api.post("/api/v1/admin/reconcile", admin.token());

        assertThat(report.status()).isEqualTo(200);
        assertThat(report.<Boolean>json("$.deletionBlocked")).isFalse();
        assertThat(report.<Integer>json("$.orphansDeleted")).isGreaterThanOrEqualTo(1);
        assertThat(objectKeys(owner)).doesNotContain(orphanKey);
        assertThat(api.get("/api/v1/files/" + keptId + "/download", owner.token()).body()).isEqualTo(kept);
        assertThat(fileRows(owner, "ACTIVE")).isEqualTo(11);
    }

    @Test
    void anActiveRecordWhoseObjectIsMissingIsReportedNotDeleted() {
        TestUser owner = newUser();
        TestUser admin = newAdmin();
        String id = uploadOk(owner, "lost.txt", textOfSize(400, "lost"));
        removeObjectDirectly(objectKeyOf(id));

        ApiClient.Reply report = api.post("/api/v1/admin/reconcile", admin.token());

        assertThat(report.status()).isEqualTo(200);
        assertThat(report.<Integer>json("$.activeRecordsWithoutObject")).isGreaterThanOrEqualTo(1);
        // A human must decide what to do about lost data; the reconciler never deletes the record.
        assertThat(fileRows(owner, "ACTIVE")).isEqualTo(1);
    }
}
