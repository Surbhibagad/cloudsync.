package com.cloudsync.dto;

import com.cloudsync.entity.User;
import java.time.Instant;
import java.util.UUID;

/**
 * Public view of a user. It deliberately has no password or hash field, so a hash can never be
 * returned by accident.
 */
public record UserResponse(UUID id, String name, String email, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getName(), user.getEmail(), user.getCreatedAt());
    }
}
