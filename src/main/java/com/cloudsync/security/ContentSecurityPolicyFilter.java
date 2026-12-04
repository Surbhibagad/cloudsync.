package com.cloudsync.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Adds a Content-Security-Policy (CSP) header: the browser's second line of defence against cross-site
 * scripting. Even if an attacker managed to inject markup into a page, the browser would refuse to run
 * any script that does not come from our own origin, and would refuse inline scripts and styles.
 *
 * <ul>
 *   <li>{@code default-src 'self'}: everything (scripts, styles, fetches, images) only from this origin.</li>
 *   <li>{@code img-src 'self' data:}: images from this origin (image previews use the download URL).</li>
 *   <li>{@code object-src 'none'}, {@code base-uri 'self'}, {@code form-action 'self'}: no plugins,
 *       no {@code <base>} tricks, forms can only post back here.</li>
 *   <li>{@code frame-ancestors 'none'}: no other site may embed our pages (clickjacking).</li>
 * </ul>
 *
 * <p>Swagger UI loads inline scripts and styles, so its paths are skipped.
 */
public class ContentSecurityPolicyFilter extends OncePerRequestFilter {

    static final String POLICY = "default-src 'self'; img-src 'self' data:; object-src 'none'; "
            + "base-uri 'self'; form-action 'self'; frame-ancestors 'none'";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/swagger-ui") && !path.startsWith("/v3/")) {
            response.setHeader("Content-Security-Policy", POLICY);
        }
        chain.doFilter(request, response);
    }
}
