package com.cloudsync.security;

import org.springframework.http.ResponseCookie;

/**
 * Builds the browser session cookie that carries the JWT, and holds the constants shared by the
 * pieces that read it.
 *
 * <p>Why a cookie? JavaScript can read everything in {@code localStorage}, so one cross-site scripting
 * bug would let an attacker steal a token that works from anywhere. A cookie marked {@code HttpOnly} is
 * invisible to JavaScript: the browser attaches it to requests, but no script can read or copy it.
 *
 * <p>Cookie attributes and what each one prevents:
 * <ul>
 *   <li>{@code HttpOnly}: scripts cannot read it (token theft through XSS).</li>
 *   <li>{@code Secure}: only sent over HTTPS. Off by default so {@code http://localhost} works;
 *       set {@code COOKIE_SECURE=true} for any real deployment.</li>
 *   <li>{@code SameSite=Strict}: the browser does not send it on requests that start from another
 *       site (the main defence against cross-site request forgery).</li>
 *   <li>{@code Path=/api}: only sent to the API, never for page or script requests.</li>
 *   <li>{@code Max-Age}: the same lifetime as the token, so the cookie disappears when the token expires.</li>
 * </ul>
 */
public final class AuthCookies {

    /** Name of the session cookie. */
    public static final String NAME = "cloudsync_session";

    /**
     * Header that the frontend adds to every request. Browsers do not let a page on another site add a
     * custom header without permission (a CORS preflight, which this API refuses), so its presence proves the
     * request came from our own pages. See {@link CookieCsrfFilter}.
     */
    public static final String CSRF_HEADER = "X-Requested-With";
    public static final String CSRF_VALUE = "CloudSync";

    private AuthCookies() {
    }

    public static ResponseCookie issue(String token, long maxAgeSeconds, boolean secure) {
        return base(token, secure).maxAge(maxAgeSeconds).build();
    }

    /** An immediately expired cookie with the same attributes: the browser deletes the stored one. */
    public static ResponseCookie clear(boolean secure) {
        return base("", secure).maxAge(0).build();
    }

    private static ResponseCookie.ResponseCookieBuilder base(String value, boolean secure) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path("/api");
    }
}
