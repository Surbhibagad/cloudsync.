package com.cloudsync.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Cross-site request forgery (CSRF) guard for cookie authentication.
 *
 * <p>The attack: a browser attaches cookies automatically, so a malicious page could make the victim's
 * browser send {@code POST /api/v1/files} or {@code DELETE ...} with the victim's session cookie. Token-in-header
 * authentication was immune; cookies are not, so a defence is required.
 *
 * <p>Two layers protect the API. First, the cookie is {@code SameSite=Strict}, which already stops
 * browsers from sending it cross-site. Second, this filter: a request that is authenticated only by the
 * cookie and changes data (anything except GET, HEAD, OPTIONS, TRACE) must carry the header
 * {@code X-Requested-With: CloudSync}. A foreign page cannot add that header without a CORS preflight,
 * and the API's CORS rules refuse it. This is the "custom request header" defence recommended by OWASP.
 *
 * <p>Requests that use an {@code Authorization} header (scripts, curl, Swagger) are not affected: the
 * header is not attached by browsers automatically, so there is nothing to forge.
 */
public class CookieCsrfFilter extends OncePerRequestFilter {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private final Clock clock;

    public CookieCsrfFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (isForgeryCandidate(request)) {
            SecurityErrorWriter.write(response, clock, HttpServletResponse.SC_FORBIDDEN,
                    "CSRF_REJECTED", "This request is missing the required " + AuthCookies.CSRF_HEADER + " header");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isForgeryCandidate(HttpServletRequest request) {
        if (SAFE_METHODS.contains(request.getMethod())) {
            return false;
        }
        if (request.getHeader("Authorization") != null) {
            return false;
        }
        if (!hasSessionCookie(request)) {
            return false;
        }
        return !AuthCookies.CSRF_VALUE.equals(request.getHeader(AuthCookies.CSRF_HEADER));
    }

    static boolean hasSessionCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return false;
        }
        for (Cookie cookie : cookies) {
            if (AuthCookies.NAME.equals(cookie.getName())) {
                return true;
            }
        }
        return false;
    }
}
