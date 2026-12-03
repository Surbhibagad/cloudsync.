package com.cloudsync.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A registered user. Maps to the {@code users} table (see migration V1).
 *
 * <p>The password is stored only as a BCrypt hash, which is why the field is called
 * {@code passwordHash}.
 */
@Entity
@Table(name = "users")
public class User {

    /** 1 GiB. Must equal the DEFAULT of users.storage_quota_bytes in migration V5. */
    public static final long DEFAULT_QUOTA_BYTES = 1_073_741_824L;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "name", nullable = false, length = 100)
    private String name;

    @Column(name = "email", nullable = false, length = 255, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    /** Stored as text ("USER" or "ADMIN"), so reordering the enum can never change stored data. */
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private Role role;

    /** How many bytes of files this user may store. Changed by an administrator, never by the user. */
    @Column(name = "storage_quota_bytes", nullable = false)
    private long storageQuotaBytes = DEFAULT_QUOTA_BYTES;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Required by JPA. Not for application code. */
    protected User() {
    }

    public User(String name, String email, String passwordHash) {
        this.name = Objects.requireNonNull(name, "name");
        this.email = normalizeEmail(email);
        this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
        // New accounts are always plain users. There is deliberately no way to pick the role here.
        this.role = Role.USER;
    }

    /** The database requires lowercase emails, so we normalize before storing. */
    private static String normalizeEmail(String email) {
        return Objects.requireNonNull(email, "email").trim().toLowerCase(Locale.ROOT);
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = Objects.requireNonNull(name, "name");
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = normalizeEmail(email);
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash");
    }

    public Role getRole() {
        return role;
    }

    public long getStorageQuotaBytes() {
        return storageQuotaBytes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof User that)) {
            return false;
        }
        return id != null && id.equals(that.getId());
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    /** Deliberately excludes the password hash. */
    @Override
    public String toString() {
        return "User[id=" + id + ", email=" + email + "]";
    }
}
