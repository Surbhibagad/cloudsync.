package com.cloudsync.security;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;

/**
 * Writes the standard error JSON for failures that happen inside the security filters, where
 * Spring MVC (and therefore GlobalExceptionHandler) is not involved.
 *
 * <p>The JSON is assembled by hand on purpose. Only fixed constants and a timestamp go into it,
 * so nothing from the request can end up in the output, and no JSON library is needed here.
 */
final class SecurityErrorWriter {

    private SecurityErrorWriter() {
    }

    static void write(HttpServletResponse response, Clock clock, int status, String code, String message)
            throws IOException {
        String json = "{\"success\":false,\"error\":{\"code\":\"" + code + "\",\"message\":\"" + message
                + "\",\"details\":[]},\"timestamp\":\"" + Instant.now(clock) + "\"}";

        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(json);
    }
}
