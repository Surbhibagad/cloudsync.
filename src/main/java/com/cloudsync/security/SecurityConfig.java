package com.cloudsync.security;

import com.cloudsync.config.CorsProperties;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The security rules of the whole application.
 *
 * <p>Rules, evaluated top to bottom (first match wins):
 * <ol>
 *   <li>register, login, logout, health, the API documentation (Swagger UI) and the static frontend files: public</li>
 *   <li>{@code /api/v1/admin/**}: ADMIN role only</li>
 *   <li>everything else: any authenticated user. Unknown URLs need a valid token too,
 *       so the API never reveals which paths exist.</li>
 * </ol>
 *
 * <p>Authentication works through Spring Security's Bearer-token filter
 * ({@code BearerTokenAuthenticationFilter}): it reads {@code Authorization: Bearer <jwt>}, has the
 * {@code JwtDecoder} verify signature, expiry and issuer, and stores the result in the security context.
 * The same filter also accepts the token from the HttpOnly session cookie (see {@link AuthCookies}).
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties(CorsProperties.class)
public class SecurityConfig {

    private static final String LOGIN_PATH = "/api/v1/auth/login";
    private static final String REGISTER_PATH = "/api/v1/auth/register";
    private static final String LOGOUT_PATH = "/api/v1/auth/logout";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JsonAuthenticationEntryPoint authenticationEntryPoint,
                                                   JsonAccessDeniedHandler accessDeniedHandler,
                                                   CorsConfigurationSource corsConfigurationSource,
                                                   Clock clock) throws Exception {
        http
                // Spring's built-in CSRF filter is replaced by CookieCsrfFilter (added below), which guards
                // only requests authenticated by the browser cookie. Requests with an Authorization header
                // are not forgeable, because browsers never attach that header by themselves.
                .csrf(csrf -> csrf.disable())
                .addFilterBefore(new ContentSecurityPolicyFilter(), BearerTokenAuthenticationFilter.class)
                .addFilterBefore(new CookieCsrfFilter(clock), BearerTokenAuthenticationFilter.class)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .bearerTokenResolver(bearerTokenResolver())
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, REGISTER_PATH, LOGIN_PATH, LOGOUT_PATH).permitAll()
                        // The frontend: static pages, styles and scripts served by this application. They
                        // contain no data (the data comes from the protected API), and an explicit list means
                        // nothing else placed under /static becomes public by accident.
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/login.html", "/register.html",
                                "/upload.html", "/files.html", "/file.html", "/profile.html",
                                "/css/**", "/js/**", "/favicon.svg", "/favicon.ico").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/health", "/api/v1/health/**",
                                "/actuator/health", "/actuator/health/**").permitAll()
                        // API documentation. Only describes the endpoints, it exposes no data. Disabled
                        // entirely with SWAGGER_ENABLED=false (the paths then answer 404 instead).
                        .requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        // Spring forwards unhandled errors to /error. Without this the real error
                        // would be hidden behind a 401.
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated());
        return http.build();
    }

    /**
     * Decides where the token of a request comes from.
     * <ol>
     *   <li>Login, register and logout ignore any token. Otherwise a client that still holds an old,
     *       expired token (header or cookie) would be rejected with 401 before the call even runs.</li>
     *   <li>An {@code Authorization: Bearer} header wins (scripts, curl, Swagger).</li>
     *   <li>If there is any other Authorization header, no cookie is used: the two mechanisms are never mixed.</li>
     *   <li>Otherwise the HttpOnly session cookie set at login is used (the browser frontend).</li>
     * </ol>
     */
    private static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();
        return request -> {
            String path = request.getRequestURI();
            boolean publicAuthCall = "POST".equals(request.getMethod())
                    && (LOGIN_PATH.equals(path) || REGISTER_PATH.equals(path) || LOGOUT_PATH.equals(path));
            if (publicAuthCall) {
                return null;
            }
            String fromHeader = headerResolver.resolve(request);
            if (fromHeader != null || request.getHeader("Authorization") != null) {
                return fromHeader;
            }
            Cookie[] cookies = request.getCookies();
            if (cookies != null) {
                for (Cookie cookie : cookies) {
                    if (AuthCookies.NAME.equals(cookie.getName()) && !cookie.getValue().isEmpty()) {
                        return cookie.getValue();
                    }
                }
            }
            return null;
        };
    }

    /**
     * Converts a verified JWT into a Spring Security authentication:
     * the "sub" claim becomes the principal name (the user id), and each entry of the "roles" claim
     * becomes an authority such as ROLE_USER, which is what {@code hasRole("ADMIN")} checks.
     */
    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    /**
     * CORS: which browser origins may call this API. Explicit allow-list from configuration.
     * A wildcard is refused at startup. Credentials (cookies) are not allowed cross-origin: the browser
     * frontend is served by this application itself (same origin), so it needs no CORS at all, and a page
     * on any other origin can never use the session cookie. Only Authorization and Content-Type are accepted,
     * which is also why a foreign page cannot add the X-Requested-With header (see CookieCsrfFilter).
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        List<String> origins = properties.allowedOrigins().stream().map(String::trim).toList();
        if (origins.stream().anyMatch(origin -> origin.isEmpty() || origin.contains("*"))) {
            throw new IllegalStateException(
                    "CORS_ALLOWED_ORIGINS must list explicit origins such as http://localhost:5500 (no wildcards)");
        }

        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(origins);
        cors.setAllowedMethods(List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        cors.setExposedHeaders(List.of("Content-Disposition"));
        cors.setAllowCredentials(false);
        cors.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }

    /**
     * BCrypt with cost factor 12: each hash takes a fraction of a second, which makes guessing
     * passwords offline slow. BCrypt adds a random salt to every hash by itself.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * Intentionally empty. Passwords are checked by AuthService, and requests are authenticated by
     * tokens, so Spring's username/password machinery is unused. Defining this bean stops Spring Boot
     * from creating a default user with a random password that it prints to the log.
     */
    @Bean
    public UserDetailsService userDetailsService() {
        return new InMemoryUserDetailsManager();
    }
}
