package com.cloudsync.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** The real migrated schema: Flyway ran cleanly and the database itself enforces the rules. */
class DatabaseSchemaIT extends IntegrationTestBase {

    private void insertUser(String id, String email, String role, long quota) {
        jdbc.update("INSERT INTO users (id, name, email, password_hash, role, storage_quota_bytes) VALUES (?::uuid, 'n', ?, 'h', ?, ?)",
                id, email, role, quota);
    }

    private void insertFile(String owner, String key, String status, Long size, String hash, String name) {
        jdbc.update("INSERT INTO file_metadata (id, original_filename, object_key, content_type, file_size, sha256_hash, owner_id, status)"
                        + " VALUES (?::uuid, ?, ?, 'text/plain', ?, ?, ?::uuid, ?)",
                UUID.randomUUID().toString(), name, key, size, hash, owner, status);
    }

    private static final String HASH = "a".repeat(64);

    @Test
    void allFiveMigrationsSucceeded() {
        Long ok = jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Long.class);
        Long failed = jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE NOT success", Long.class);

        assertThat(ok).isEqualTo(5L);
        assertThat(failed).isZero();
    }

    @Test
    void newUsersGetTheDefaultQuotaOfOneGibibyte() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO users (id, name, email, password_hash, role) VALUES (?::uuid, 'n', ?, 'h', 'USER')", id, uniqueEmail());

        assertThat(jdbc.queryForObject("SELECT storage_quota_bytes FROM users WHERE id = ?::uuid", Long.class, id))
                .isEqualTo(1_073_741_824L);
    }

    @Test
    void emailsAreUniqueAndMustBeLowercase() {
        String email = uniqueEmail();
        insertUser(UUID.randomUUID().toString(), email, "USER", 10);

        assertThatThrownBy(() -> insertUser(UUID.randomUUID().toString(), email, "USER", 10))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertUser(UUID.randomUUID().toString(), "UPPER@EXAMPLE.COM", "USER", 10))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void invalidRolesAndNegativeQuotasAreRejectedByTheDatabase() {
        assertThatThrownBy(() -> insertUser(UUID.randomUUID().toString(), uniqueEmail(), "SUPERUSER", 10))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertUser(UUID.randomUUID().toString(), uniqueEmail(), "USER", -1))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aFileMustHaveAnExistingOwner() {
        assertThatThrownBy(() -> insertFile(UUID.randomUUID().toString(), "k/" + UUID.randomUUID(), "UPLOADING", null, null, "a.txt"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aUserWhoOwnsFilesCannotBeDeleted() {
        String owner = UUID.randomUUID().toString();
        insertUser(owner, uniqueEmail(), "USER", 10);
        insertFile(owner, owner + "/" + UUID.randomUUID(), "ACTIVE", 5L, HASH, "a.txt");

        assertThatThrownBy(() -> jdbc.update("DELETE FROM users WHERE id = ?::uuid", owner))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void objectKeysAreUnique() {
        String owner = UUID.randomUUID().toString();
        insertUser(owner, uniqueEmail(), "USER", 100);
        String key = owner + "/" + UUID.randomUUID();
        insertFile(owner, key, "UPLOADING", null, null, "a.txt");

        assertThatThrownBy(() -> insertFile(owner, key, "UPLOADING", null, null, "b.txt"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void statusAndCompletenessRulesAreEnforced() {
        String owner = UUID.randomUUID().toString();
        insertUser(owner, uniqueEmail(), "USER", 100);

        assertThatThrownBy(() -> insertFile(owner, "k/" + UUID.randomUUID(), "BROKEN", null, null, "a.txt"))
                .as("unknown status").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFile(owner, "k/" + UUID.randomUUID(), "ACTIVE", null, null, "a.txt"))
                .as("ACTIVE without size and hash").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFile(owner, "k/" + UUID.randomUUID(), "ACTIVE", -5L, HASH, "a.txt"))
                .as("negative size").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFile(owner, "k/" + UUID.randomUUID(), "ACTIVE", 5L, "short", "a.txt"))
                .as("malformed hash").isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFile(owner, "k/" + UUID.randomUUID(), "ACTIVE", 5L, HASH, "  "))
                .as("blank filename").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theOwnerStatusIndexExists() {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM pg_indexes WHERE tablename = 'file_metadata' AND indexname = 'idx_file_metadata_owner_status'",
                Long.class);

        assertThat(count).isEqualTo(1L);
    }
}
