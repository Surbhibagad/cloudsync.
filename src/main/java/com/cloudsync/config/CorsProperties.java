package com.cloudsync.config;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Origins (scheme + host + port) of the frontend that may call the API from a browser.
 * Bound from {@code cloudsync.cors.allowed-origins}, a comma-separated list in the environment.
 */
@Validated
@ConfigurationProperties(prefix = "cloudsync.cors")
public record CorsProperties(@NotEmpty List<String> allowedOrigins) {
}
