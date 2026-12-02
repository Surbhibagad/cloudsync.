package com.cloudsync.entity;

/**
 * Authorization role of a user. Stored as text in {@code users.role}.
 *
 * <p>Spring Security expects authority names such as {@code ROLE_USER}. The prefix is added when
 * the JWT is converted into an authentication (see SecurityConfig).
 */
public enum Role {
    USER,
    ADMIN
}
