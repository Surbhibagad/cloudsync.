package com.cloudsync.security;

import com.cloudsync.exception.AuthenticationFailedException;
import java.util.UUID;
import org.springframework.security.core.Authentication;

/**
 * The single place that turns the authenticated principal into a user id.
 *
 * <p>This is how every protected operation learns WHO is calling: from the verified token, never
 * from a path variable, query parameter or request body. A client cannot claim to be someone else.
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    public static UUID id(Authentication authentication) {
        if (authentication == null || authentication.getName() == null) {
            throw new AuthenticationFailedException("Authentication required");
        }
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException e) {
            throw new AuthenticationFailedException("Authentication required");
        }
    }
}
