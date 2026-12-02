package com.cloudsync.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * JWT settings, bound from {@code cloudsync.security.jwt.*} (which reads environment variables).
 *
 * @param secret            Base64-encoded signing key, at least 32 bytes (256 bits). Never in source code.
 * @param expirationMinutes how long an access token stays valid
 * @param issuer            value of the "iss" claim. Tokens from other issuers are rejected.
 */
@Validated
@ConfigurationProperties(prefix = "cloudsync.security.jwt")
public record JwtProperties(
        @NotBlank String secret,
        @Min(1) @Max(1440) long expirationMinutes,
        @NotBlank String issuer) {

    /** Masks the secret so it can never leak into logs by accident. */
    @Override
    public String toString() {
        return "JwtProperties[secret=***, expirationMinutes=" + expirationMinutes + ", issuer=" + issuer + "]";
    }
}
