package com.cloudsync.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthCookiesTest {

    @Test
    void sessionCookieIsHttpOnlySameSiteStrictAndLimitedToTheApi() {
        String header = AuthCookies.issue("the-token", 3600, false).toString();

        assertThat(header).startsWith("cloudsync_session=the-token");
        assertThat(header).contains("HttpOnly").contains("SameSite=Strict").contains("Path=/api").contains("Max-Age=3600");
        assertThat(header).doesNotContain("Secure");
    }

    @Test
    void secureFlagIsAddedWhenConfigured() {
        assertThat(AuthCookies.issue("t", 60, true).toString()).contains("Secure");
        assertThat(AuthCookies.clear(true).toString()).contains("Secure");
    }

    @Test
    void clearingExpiresTheCookieImmediatelyWithTheSameScope() {
        String header = AuthCookies.clear(false).toString();

        assertThat(header).startsWith("cloudsync_session=;");
        assertThat(header).contains("Max-Age=0").contains("Path=/api").contains("HttpOnly").contains("SameSite=Strict");
    }
}
