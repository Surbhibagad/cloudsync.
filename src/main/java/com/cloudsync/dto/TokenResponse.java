package com.cloudsync.dto;

/**
 * Response of a successful login.
 *
 * @param accessToken      the signed JWT. The client sends it as {@code Authorization: Bearer <token>}.
 * @param tokenType        always "Bearer"
 * @param expiresInSeconds how long the token stays valid, counted from now
 */
public record TokenResponse(String accessToken, String tokenType, long expiresInSeconds) {

    /** Masks the token so it never ends up in logs if this object is printed. */
    @Override
    public String toString() {
        return "TokenResponse[accessToken=***, tokenType=" + tokenType + ", expiresInSeconds=" + expiresInSeconds + "]";
    }
}
