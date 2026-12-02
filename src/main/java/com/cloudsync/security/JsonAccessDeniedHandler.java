package com.cloudsync.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/**
 * Called when the caller IS authenticated but is not allowed to do this (for example a normal user
 * calling an admin endpoint). 401 means "who are you?", 403 means "I know you, but no".
 */
@Component
public class JsonAccessDeniedHandler implements AccessDeniedHandler {

    private final Clock clock;

    public JsonAccessDeniedHandler(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        SecurityErrorWriter.write(response, clock, HttpServletResponse.SC_FORBIDDEN,
                "FORBIDDEN", "You do not have permission to perform this action");
    }
}
