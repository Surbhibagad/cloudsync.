package com.cloudsync.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * Called by Spring Security when a request needs authentication and has none that is valid:
 * no token, a malformed token, a bad signature, an expired token, or the wrong issuer.
 *
 * <p>Every case gets the same generic 401. Telling the caller exactly why a token failed would help
 * an attacker more than it helps a legitimate client, which only needs to know "log in again".
 */
@Component
public class JsonAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final Clock clock;

    public JsonAuthenticationEntryPoint(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        // Standard header telling clients which authentication scheme to use (RFC 6750).
        response.setHeader("WWW-Authenticate", "Bearer");
        SecurityErrorWriter.write(response, clock, HttpServletResponse.SC_UNAUTHORIZED,
                "UNAUTHORIZED", "Authentication is required or the token is invalid or expired");
    }
}
