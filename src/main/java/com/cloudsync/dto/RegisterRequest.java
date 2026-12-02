package com.cloudsync.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of {@code POST /api/v1/auth/register}.
 *
 * <p>There is no "role" or "id" field on purpose: a client can never choose either.
 * BCrypt only uses the first 72 bytes of a password, so longer passwords are rejected
 * (the byte limit is checked in AuthService, because UTF-8 characters can take several bytes).
 */
public record RegisterRequest(
        @NotBlank(message = "must not be blank")
        @Size(max = 100, message = "must be at most 100 characters")
        String name,

        @NotBlank(message = "must not be blank")
        @Email(message = "must be a valid email address")
        @Size(max = 255, message = "must be at most 255 characters")
        String email,

        @NotBlank(message = "must not be blank")
        @Size(min = 10, max = 72, message = "must be between 10 and 72 characters")
        String password) {

    /** Masks the password so it can never leak into logs if this object is printed. */
    @Override
    public String toString() {
        return "RegisterRequest[name=" + name + ", email=" + email + ", password=***]";
    }
}
